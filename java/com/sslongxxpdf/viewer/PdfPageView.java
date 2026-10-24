package com.sslongxxpdf.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.AttributeSet;
import android.util.DisplayMetrics;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PDF 页面视图。
 *
 * 只负责 PDF 特有的三件事：
 *   1. 用系统 {@link PdfRenderer} 逐页渲染成位图，并做缓存与淘汰；
 *   2. 页面排版（各页在 zoom=1 坐标系里的位置与高度）；
 *   3. 把自己画出来 —— 连续滚动、缩放、惯性的手势与滚动状态都在 {@link ZoomScrollView} 里。
 *
 * 线程模型：渲染只在单线程 worker 上做（PdfRenderer 非线程安全），结果 post 回主线程；
 * 回调时会校验"请求时的缩放刻度与夜间模式"是否仍然有效，避免把过期的位图当成当前的。
 */
public class PdfPageView extends ZoomScrollView {

    /** PDF 阅读回调（与基类的 {@link Listener} 不是一回事：那个管通用滚动与点击）。 */
    public interface PdfListener {
        void onReady(int pageCount);

        void onPageChanged(int page0, int pageCount);

        void onError(String message);
    }

    /** 适应方式 */
    public static final int FIT_WIDTH = 0;
    public static final int FIT_PAGE = 1;

    /** 夜间模式：日间 / 智能反色 / 暗色（不反色，只压暗） */
    public static final int NIGHT_OFF = 0;
    public static final int NIGHT_INVERT = 1;
    public static final int NIGHT_DIM = 2;

    /** 单页位图最大渲染宽度：内存与清晰度的折中。 */
    private static final int MAX_RENDER_WIDTH = 2000;
    /**
     * 单页位图的最大像素数（约 24 MB ARGB）。
     *
     * 超过它就先缩分辨率再渲染：某些 PDF 的页面尺寸大得离谱（长图、海报、
     * 或者文件损坏后拿到的异常值），按 2000 宽直接算出来会是几万像素高，
     * Bitmap.createBitmap 直接 OOM，而渲染异常以前是被吞掉的 —— 表现就是
     * 整页永远停在「渲染中」。宁可糊一点，也不能打不开。
     */
    private static final long MAX_RENDER_PIXELS = 6L * 1000 * 1000;
    /** 位图缓存预算默认值，实际会被 {@link #setMemoryClass} 覆盖。 */
    private static final long CACHE_BUDGET_BYTES = 48L * 1024 * 1024;
    /** 位图分辨率量化步长：缩放变化不足一格不重渲染。 */
    private static final float RENDER_STEP = 0.25f;

    // ---------- 文档 ----------
    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    private final Object lock = new Object();
    private int pageCount;
    private float[] aspect;          // 每页 高/宽
    /** 页对象在文件里缺失/取不到尺寸的页：仍然占位，但不渲染、不报整份失败。 */
    private boolean[] pageBroken;
    /** 其中「文件里根本没有这一页」的那些（区别于「有页面但渲染失败」）。 */
    private boolean[] pageMissing;
    private boolean ready;
    private String errorMessage;
    private PdfListener pdfListener;
    private boolean closed;

    // ---------- 排版（zoom=1 坐标） ----------
    private int pad;
    private int gap;
    private int topPad;
    private int botPad;
    private int baseTopPad;          // 不含顶栏预留的原始上边距
    private int topInset;            // 顶栏高度，让首页顶部不被遮住
    private float baseWidth;         // zoom=1 时的页面宽度
    private float[] pageTopZ1;       // zoom=1 时每页顶部
    private float contentZ1;         // zoom=1 时内容总高

    // ---------- 位图缓存 ----------
    private Bitmap[] bitmaps;
    private int[] bitmapStep;
    private boolean[] rendering;
    private long cacheBytes;
    private long cacheBudget = CACHE_BUDGET_BYTES;
    private int renderStep = 4;      // 4 == 1.0f

    // ---------- 模式 ----------
    private int nightMode = NIGHT_OFF;
    private int fitMode = FIT_WIDTH;
    private int currentPage = -1;

    private final Paint pagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pageBgPaint = new Paint();
    private final Paint borderPaint = new Paint();
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    public PdfPageView(Context c) {
        this(c, null);
    }

    public PdfPageView(Context c, AttributeSet a) {
        super(c, a);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float d = dm.density;
        pad = (int) (8 * d);
        gap = (int) (10 * d);
        topPad = (int) (10 * d);
        baseTopPad = topPad;
        botPad = (int) (16 * d);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1f, d * 0.5f));
        borderPaint.setColor(0x33000000);
        textPaint.setTextSize(14 * d);
        textPaint.setTextAlign(Paint.Align.CENTER);
        pageBgPaint.setColor(0xFFFFFFFF);
        dimPaint.setColor(0x66000000);
    }

    // ------------------------------------------------------------ 对外 API

    public void setPdfListener(PdfListener l) {
        pdfListener = l;
    }

    public int pageCount() {
        return pageCount;
    }

    public int currentPage() {
        return Math.max(0, currentPage);
    }

    public int nightModeValue() {
        return nightMode;
    }

    public int fitModeValue() {
        return fitMode;
    }

    /**
     * 夜间模式：日间 / 智能反色 / 暗色。
     *
     * 这里**不用 ColorMatrix 做整页反色**：那会把彩色内容变成负片（用户实测反馈过）。
     * 反色改成渲染时按像素色度处理（见 {@link NightFilter}），所以切换模式必须丢弃旧位图。
     */
    public void setNightMode(int mode) {
        if (nightMode == mode) return;
        nightMode = mode;
        night = mode != NIGHT_OFF;
        pageBgPaint.setColor(night ? 0xFF303030 : 0xFFFFFFFF);
        releaseAllBitmaps();
        invalidate();
    }

    @Override
    public void setNight(boolean n) {
        setNightMode(n ? NIGHT_INVERT : NIGHT_OFF);
    }

    /** 适应宽度 / 适应整页。 */
    public void setFitMode(int mode) {
        if (mode == fitMode) return;
        fitMode = mode;
        computeLayout();
        releaseAllBitmaps();
        scrollToY(scrollY);
        updateCurrentPage();
    }

    /** 顶栏高度：内容从顶栏下方开始，首页顶部不再被遮住。 */
    public void setTopInset(int px) {
        if (px == topInset) return;
        topInset = px;
        topPad = baseTopPad + topInset;
        computeLayout();
        scrollToY(scrollY);
    }

    /** 按设备堆内存自适配位图预算（低配老机型自动降级，降低 OOM 风险）。 */
    public void setMemoryClass(int mb) {
        cacheBudget = Math.max(16L, Math.min(96L, mb / 2L)) * 1024 * 1024;
        trimCache(Math.max(0, currentPage));
        invalidate();
    }

    public void openFile(File file) {
        resetDocument();
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (Exception e) {
            postError(text(R.string.pdf_failed, String.valueOf(e.getMessage())));
            return;
        }
        initRendererAsync();
    }

    /** 接管 pfd 的所有权（关闭本视图时会一并关闭）。 */
    public void openDescriptor(ParcelFileDescriptor p) {
        resetDocument();
        pfd = p;
        initRendererAsync();
    }

    public void close() {
        closed = true;
        recycleBitmaps();
        synchronized (lock) {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (Throwable ignored) {
                }
                renderer = null;
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
                pfd = null;
            }
        }
        ready = false;
        worker.shutdown();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        close();
    }

    /** 跳到第 page0 页（0 起）。 */
    public void jumpToPage(int page0) {
        if (!ready || pageTopZ1 == null) return;
        int i = Math.max(0, Math.min(pageCount - 1, page0));
        scrollToY(clamp(pageTopZ1[i] * zoom - topPad * zoom, 0f, maxScrollY()));
        scrollX = 0f;
        updateCurrentPage();
    }

    /**
     * 提示文字用的字体。
     *
     * 生产环境就是框架默认字体。做成可覆盖的方法是因为 headless 探针
     * （tools/probe/PdfViewProbe）跑在 app_process 里，那里框架没有初始化字体表，
     * 用默认字体画字会触发 Skia 断言直接 abort；探针子类会覆盖成 Typeface.createFromFile。
     */
    protected Typeface baseTypeface() {
        return Typeface.DEFAULT;
    }

    // ------------------------------------------------------------ 基类钩子

    @Override
    protected float contentHeightZ1() {
        return contentZ1;
    }

    @Override
    protected float contentWidthZ1() {
        return baseWidth + 2 * pad;
    }

    @Override
    protected boolean contentReady() {
        return ready;
    }

    @Override
    protected int backgroundColor() {
        return night ? 0xFF1A1A1A : 0xFFE4E4E4;
    }

    @Override
    protected void onNightChanged() {
        // 基类的 setNight 会走这里；PDF 的三档模式由 setNightMode 处理，这里只兜底。
        releaseAllBitmaps();
    }

    @Override
    protected void onZoomSettled() {
        // 缩放停下来了，这时才值得按新分辨率重渲染（捏合过程中不动，避免闪烁）
        updateRenderStep();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeLayout();
        if (ready && (oldw != w || oldh != h)) {
            releaseAllBitmaps();
        }
        scrollToY(scrollY);
        updateCurrentPage();
    }

    // ------------------------------------------------------------ 打开文档

    private void resetDocument() {
        recycleBitmaps();
        ready = false;
        errorMessage = null;
        pageCount = 0;
        aspect = null;
        pageBroken = null;
        pageMissing = null;
        pageTopZ1 = null;
        bitmaps = null;
        bitmapStep = null;
        rendering = null;
        cacheBytes = 0;
        currentPage = -1;
        scrollX = 0;
        scrollY = 0;
        zoom = 1f;
        renderStep = 4;
        synchronized (lock) {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (Throwable ignored) {
                }
                renderer = null;
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
                pfd = null;
            }
        }
    }

    private void initRendererAsync() {
        invalidate();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                PdfRenderer r = null;
                try {
                    r = new PdfRenderer(pfd);
                    final int n = r.getPageCount();
                    if (n <= 0) {
                        r.close();
                        postError(text(R.string.pdf_empty));
                        return;
                    }
                    // 逐页取尺寸：排版需要每页的宽高比。
                    //
                    // 这里必须**逐页容错**：有些 PDF 的页树引用了文件里已经不存在的页对象
                    // （下载/转存/“压缩”过的文件常见），新系统上 openPage 返回 0x0 的占位页，
                    // 旧系统（如 Android 9 的 PDFium）直接抛 "cannot load page"。
                    // 以前这里一抛就让整份文档 postError —— 一页坏了，全书打不开。
                    float[] asp = new float[n];
                    boolean[] broken = new boolean[n];
                    boolean[] missing = new boolean[n];
                    int usable = 0;
                    float fallbackAspect = 842f / 595f;   // A4，找不到任何有效页时用
                    for (int i = 0; i < n; i++) {
                        PdfRenderer.Page p = null;
                        try {
                            p = r.openPage(i);
                            int w = p.getWidth();
                            int h = p.getHeight();
                            if (w <= 0 || h <= 0) {
                                throw new IllegalStateException("page size " + w + "x" + h);
                            }
                            asp[i] = (float) h / (float) w;
                            fallbackAspect = asp[i];
                            usable++;
                        } catch (Throwable t) {
                            broken[i] = true;
                            missing[i] = true;
                            asp[i] = fallbackAspect;
                        } finally {
                            if (p != null) {
                                try {
                                    p.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                    if (usable == 0) {
                        r.close();
                        // 文档能解析，但一页都取不出来：给个准确的说法，别说"没有页面"
                        postError(text(R.string.pdf_no_usable_page));
                        return;
                    }
                    final PdfRenderer opened = r;
                    final float[] aspFinal = asp;
                    final boolean[] brokenFinal = broken;
                    final boolean[] missingFinal = missing;
                    synchronized (lock) {
                        renderer = opened;
                        pageCount = n;
                        aspect = aspFinal;
                        pageBroken = brokenFinal;
                        pageMissing = missingFinal;
                        bitmaps = new Bitmap[n];
                        bitmapStep = new int[n];
                        rendering = new boolean[n];
                        for (int i = 0; i < n; i++) bitmapStep[i] = -1;
                        ready = true;
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            computeLayout();
                            updateCurrentPage();
                            if (pdfListener != null) pdfListener.onReady(n);
                            invalidate();
                        }
                    });
                } catch (SecurityException se) {
                    postError(text(R.string.pdf_encrypted));
                } catch (Throwable t) {
                    if (r != null) {
                        try {
                            r.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    String detail = t.getMessage();
                    if (detail == null || detail.length() == 0) detail = t.getClass().getSimpleName();
                    postError(text(R.string.pdf_failed, detail));
                }
            }
        });
    }

    private void postError(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                errorMessage = msg;
                ready = false;
                invalidate();
                if (pdfListener != null) pdfListener.onError(msg);
            }
        });
    }

    // ------------------------------------------------------------ 排版

    private void computeLayout() {
        if (viewW <= 0) return;
        float avail = Math.max(1f, viewW - 2 * pad);
        if (fitMode == FIT_PAGE && ready && aspect != null && aspect.length > 0) {
            // 适应整页：按首页高宽比把整页塞进视口高度（各页保持同一宽度）
            float byHeight = (viewH - topPad - botPad) / Math.max(0.1f, aspect[0]);
            baseWidth = Math.max(1f, Math.min(avail, byHeight));
        } else {
            baseWidth = avail;
        }
        if (!ready || aspect == null) {
            contentZ1 = viewH;
            return;
        }
        pageTopZ1 = new float[pageCount];
        float y = topPad;
        for (int i = 0; i < pageCount; i++) {
            pageTopZ1[i] = y;
            y += baseWidth * aspect[i] + gap;
        }
        contentZ1 = y - gap + botPad;
    }

    /** 缩放刻度变了就丢弃旧位图：它们的分辨率已经不够了。 */
    private void updateRenderStep() {
        int step = Math.max(1, Math.round(zoom / RENDER_STEP));
        if (step != renderStep) {
            renderStep = step;
            releaseAllBitmaps();
        }
    }

    // ------------------------------------------------------------ 绘制

    @Override
    protected void onDrawContent(Canvas canvas) {
        if (!ready) {
            // 基类在 contentReady()==false 时用屏幕坐标调用本方法
            prepareTextPaint(night ? 0xFFBDBDBD : 0xFF666666);
            drawCenteredMultiline(canvas,
                    errorMessage != null ? errorMessage : text(R.string.loading),
                    viewW / 2f, viewH / 2f);
            return;
        }
        if (pageTopZ1 == null) return;

        int first = firstVisiblePage();
        if (first < 0) return;
        for (int i = first; i < pageCount; i++) {
            float topZ1 = pageTopZ1[i];
            float hZ1 = baseWidth * aspect[i];
            float screenTop = topZ1 * zoom - scrollY;
            if (screenTop > viewH) break;
            if (screenTop + hZ1 * zoom < 0) continue;
            drawPage(canvas, i, pad, topZ1, baseWidth, hZ1);
        }
    }

    /** 以 zoom=1 坐标绘制一页（画布已被基类平移与缩放）。 */
    private void drawPage(Canvas canvas, int index, float left, float top, float w, float h) {
        dstRect.set(left, top, left + w, top + h);
        if (isBroken(index)) {
            // 这一页在文件里没有可用的页对象，或者渲染失败过：画占位，不再反复重试
            canvas.drawRect(dstRect, pageBgPaint);
            canvas.drawRect(dstRect, borderPaint);
            prepareTextPaint(night ? 0xFF9E9E9E : 0xFF888888);
            canvas.drawText(text(isMissing(index)
                            ? R.string.pdf_page_missing : R.string.pdf_page_failed,
                            index + 1),
                    left + w / 2f, top + h / 2f, textPaint);
            return;
        }
        Bitmap bmp = bitmaps != null ? bitmaps[index] : null;
        if (bmp != null && bitmapStep[index] == renderStep && !bmp.isRecycled()) {
            srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
            canvas.drawBitmap(bmp, srcRect, dstRect, pagePaint);
            if (nightMode == NIGHT_DIM) {
                // 暗色模式：不反色（照片、图表保持本色），只把整体压暗
                canvas.drawRect(dstRect, dimPaint);
            }
        } else {
            canvas.drawRect(dstRect, pageBgPaint);
            canvas.drawRect(dstRect, borderPaint);
            prepareTextPaint(night ? 0xFF9E9E9E : 0xFF888888);
            canvas.drawText(text(R.string.rendering, index + 1),
                    left + w / 2f, top + h / 2f, textPaint);
            requestRender(index);
        }
    }

    private boolean isBroken(int index) {
        return pageBroken != null && index >= 0 && index < pageBroken.length && pageBroken[index];
    }

    private boolean isMissing(int index) {
        return pageMissing != null && index >= 0 && index < pageMissing.length && pageMissing[index];
    }

    /** 渲染失败时把该页标记为坏页（并记下原因），避免「每帧重试 → 永远渲染中」。 */
    private void markBroken(final int index) {
        if (pageBroken == null || index < 0 || index >= pageBroken.length) return;
        pageBroken[index] = true;
    }

    private void drawCenteredMultiline(Canvas canvas, String msg, float cx, float cy) {
        String[] lines = msg.split("\n");
        float lh = textPaint.getTextSize() * 1.6f;
        float y = cy - (lines.length - 1) * lh / 2f;
        for (String line : lines) {
            canvas.drawText(line, cx, y, textPaint);
            y += lh;
        }
    }

    /** 视口内第一页（返回 -1 表示已经滚过最后一页）。 */
    private int firstVisiblePage() {
        for (int i = 0; i < pageCount; i++) {
            float bottomZ1 = pageTopZ1[i] + baseWidth * aspect[i];
            if (bottomZ1 * zoom - scrollY > 0) return i;
        }
        return -1;
    }

    /** 屏幕 y 处是哪一页（落在页间空隙时取最近的一页）。 */
    private int pageAt(float viewY) {
        if (pageTopZ1 == null || aspect == null || viewH <= 0) return 0;
        float cy = viewY + scrollY;
        for (int i = 0; i < pageCount; i++) {
            float top = pageTopZ1[i] * zoom;
            float bottom = top + baseWidth * aspect[i] * zoom;
            if (cy >= top && cy < bottom) return i;
        }
        int best = 0;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < pageCount; i++) {
            float center = pageTopZ1[i] * zoom + baseWidth * aspect[i] * zoom / 2f;
            float dd = Math.abs(center - cy);
            if (dd < bestD) {
                bestD = dd;
                best = i;
            }
        }
        return best;
    }

    private void updateCurrentPage() {
        if (!ready || pageTopZ1 == null || viewH <= 0) return;
        int p = pageAt(viewH * 0.35f);
        if (p != currentPage) {
            currentPage = p;
            if (pdfListener != null) pdfListener.onPageChanged(p, pageCount);
        }
    }

    // ------------------------------------------------------------ 渲染与缓存

    private void requestRender(final int index) {
        if (!ready || bitmaps == null || rendering == null) return;
        if (index < 0 || index >= pageCount) return;
        if (isBroken(index)) return;
        if (bitmaps[index] != null && bitmapStep[index] == renderStep) return;
        if (rendering[index]) return;
        if (baseWidth <= 1) return;

        rendering[index] = true;
        final int stepAtRequest = renderStep;
        final int modeAtRequest = nightMode;
        final float aspectAtRequest = aspect[index];
        final float widthAtRequest = baseWidth;
        final float z = stepAtRequest * RENDER_STEP;
        int bw = (int) Math.min(MAX_RENDER_WIDTH, Math.max(64f, widthAtRequest * z));
        int bh = Math.max(1, (int) (bw * aspectAtRequest));
        if ((long) bw * (long) bh > MAX_RENDER_PIXELS) {
            // 页面又长又大：先降分辨率，别让 Bitmap 分配直接 OOM
            double scale = Math.sqrt((double) MAX_RENDER_PIXELS / ((double) bw * (double) bh));
            bw = Math.max(64, (int) (bw * scale));
            bh = Math.max(1, (int) (bw * aspectAtRequest));
        }
        final int targetW = bw;
        final int targetH = bh;

        worker.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = null;
                Throwable failure = null;
                try {
                    bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    synchronized (lock) {
                        if (renderer == null || closed) {
                            bmp.recycle();
                            bmp = null;
                        } else {
                            PdfRenderer.Page p = renderer.openPage(index);
                            try {
                                p.render(bmp, null, null,
                                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            } finally {
                                try {
                                    p.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                    if (bmp != null && modeAtRequest == NIGHT_INVERT) {
                        NightFilter.smartInvert(bmp);
                    }
                } catch (Throwable t) {
                    failure = t;
                    if (bmp != null) {
                        try {
                            bmp.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                    bmp = null;
                }
                final Bitmap result = bmp;
                final boolean failed = failure != null;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (rendering != null && index < rendering.length) rendering[index] = false;
                        if (closed) {
                            if (result != null) result.recycle();
                            return;
                        }
                        // 校验"请求时的刻度与模式"仍然有效，否则丢弃重来
                        if (result != null && stepAtRequest == renderStep
                                && modeAtRequest == nightMode && bitmaps != null) {
                            Bitmap old = bitmaps[index];
                            bitmaps[index] = result;
                            bitmapStep[index] = stepAtRequest;
                            cacheBytes += result.getByteCount();
                            if (old != null && old != result) {
                                cacheBytes -= old.getByteCount();
                                old.recycle();
                            }
                            trimCache(index);
                        } else if (result != null) {
                            result.recycle();
                        }
                        if (failed && !closed) {
                            markBroken(index);
                        }
                        invalidate();
                    }
                });
            }
        });
    }

    /** 超预算时优先丢掉离当前页最远的缓存。 */
    private void trimCache(int anchor) {
        while (cacheBytes > cacheBudget && bitmaps != null) {
            int victim = -1;
            int worst = -1;
            for (int i = 0; i < pageCount; i++) {
                if (bitmaps[i] == null) continue;
                int dist = Math.abs(i - anchor);
                if (dist > worst && dist > 0) {
                    worst = dist;
                    victim = i;
                }
            }
            if (victim < 0) return;
            cacheBytes -= bitmaps[victim].getByteCount();
            bitmaps[victim].recycle();
            bitmaps[victim] = null;
            bitmapStep[victim] = -1;
        }
    }

    private void releaseAllBitmaps() {
        recycleBitmaps();
        if (bitmaps != null) {
            for (int i = 0; i < bitmaps.length; i++) bitmapStep[i] = -1;
        }
        invalidate();
    }

    private void recycleBitmaps() {
        if (bitmaps != null) {
            for (int i = 0; i < bitmaps.length; i++) {
                if (bitmaps[i] != null) {
                    bitmaps[i].recycle();
                    bitmaps[i] = null;
                }
            }
        }
        cacheBytes = 0;
    }

    // ------------------------------------------------------------ 文字

    /**
     * 取本应用的字符串。
     *
     * headless 探针用的是系统 Context，取不到本应用资源，直接 getString 会抛
     * Resources.NotFoundException；而 posted runnable 里的未捕获异常会让 runtime
     * 直接把进程 SIGKILL 掉（连堆栈都看不到）。这里兜底，真机上万一缺资源也不会崩。
     */
    private String text(int resId, Object... args) {
        try {
            return (args == null || args.length == 0)
                    ? getContext().getString(resId)
                    : getContext().getString(resId, args);
        } catch (Throwable t) {
            return "…";
        }
    }

    private void prepareTextPaint(int color) {
        textPaint.setColor(color);
        textPaint.setTypeface(baseTypeface());
    }
}
