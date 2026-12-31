package com.QingYue.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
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
    /** v2.6.4 起只有「适应宽度」一种排版：页面宽度恒等于「屏宽 - 左右留白」。 */
    public static final int FIT_WIDTH = 0;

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
    private volatile boolean closed;
    /** 总览面板打开时暂停正文渲染（省得为看不见的页排队）。 */
    private volatile boolean paused;

    // ---- 内部链接（v2.9）
    /** 页面上的链接矩形与目标页；解析不出来就是 null，点击退化成「切换工具栏」。 */
    private volatile PdfLinks linkDoc;
    /** 解析链接用的源文件（与渲染用的 fd 相互独立，互不影响）。 */
    private File linkSource;

    // ---- 缩略图任务的作废机制（v2.6.6）
    // 缩略图和正文共用一条单线程队列：从总览点页跳过去时，队列里还压着十几个缩略图任务，
    // 目标页的渲染会排在它们后面（v2.3.1 修进度条时踩过同一类问题）。
    // 这里用"代次 + 关心窗口"让那些任务在开跑前就知道自己没用了，几微秒就跳过。
    private volatile int thumbGen;
    private volatile int thumbFrom = -1;
    private volatile int thumbTo = -1;
    /** 页尺寸后台探测的代次：换文档 / 关闭时 +1，旧探测线程看到就退出。 */
    private volatile int probeGen;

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
    private volatile int renderStep = 4;      // 4 == 1.0f（worker 线程要读，见 RenderWindow）

    // ---------- 模式 ----------
    private int nightMode = NIGHT_OFF;
    private int currentPage = -1;

    // v2.3.1：当前视口覆盖的页范围（UI 线程写、worker 线程读）。
    // 渲染任务排到时用它判断「这一页是不是早就被滑过去了」，被滑过去就直接丢弃。
    private volatile int wantFrom = -1;
    private volatile int wantTo = -1;

    private final Paint pagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pageBgPaint = new Paint();
    private final Paint borderPaint = new Paint();
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint paperPaint = new Paint();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Path cardClip = new Path();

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
        pageBgPaint.setColor(themeColor(R.attr.cardBg, 0xFFFFFFFF));
        dimPaint.setColor(0x66000000);
        paperPaint.setColor(ReaderPaper.PDF_TINT);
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

    /** 文档是否已经解析完成、可以取页和加书签。 */
    public boolean isReady() {
        return ready;
    }

    public int nightModeValue() {
        return nightMode;
    }

    /**
     * 整本统一用的页面「高/宽」。
     *
     * 页面总览的网格要求所有格子一样大才整齐，所以不逐页取各自的 aspect，
     * 用首页的比例（整本通常是同一版式）。
     */
    public float pageAspect() {
        if (aspect == null || aspect.length == 0) return 841f / 595f;
        float a = aspect[0];
        return a > 0.05f ? a : 841f / 595f;
    }

    /**
     * 作废队列里所有还没开跑的缩略图任务。
     *
     * 总览关闭（尤其"点了某一页跳过去"）时必须调一次，否则正文渲染要等十几张缩略图跑完，
     * 表现就是"跳过去之后那一页等半天才出来"。
     */
    public void cancelThumbnails() {
        thumbGen++;
        thumbFrom = -1;
        thumbTo = -1;
    }

    /** 告诉正文：现在只关心这几页的缩略图，超出范围的任务排到就跳过。 */
    public void setThumbWindow(int from, int to) {
        thumbFrom = from;
        thumbTo = to;
    }

    /** 缩略图回调（主线程）。bmp 为 null 表示这一页取不出来。 */
    public interface ThumbListener {
        void onThumbnail(int index, Bitmap bmp);
    }

    /**
     * 生成第 index 页的缩略图（宽 targetW）。
     *
     * 走和正文渲染同一条单线程 + 同一把 {@link #lock}，因为 PdfRenderer 不是线程安全的；
     * 好处是缩略图和正文不会同时压 PDFium。已经渲染过的页直接从现有位图缩一张，
     * 省掉一次解码（扫过的页再打开总览是瞬时的）。
     */
    public void requestThumbnail(final int index, final int targetW, final ThumbListener cb) {
        if (cb == null) return;
        if (!ready || index < 0 || index >= pageCount || targetW < 16) {
            cb.onThumbnail(index, null);
            return;
        }
        final int genAtRequest = thumbGen;
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (genAtRequest != thumbGen || !thumbStillWanted(index)) {
                    // 面板已关 / 已经滑走了：立刻放弃，把队列让给正文渲染。
                    // 回一个 null，面板那边会清掉 loading 标记（关掉了也无所谓）。
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onThumbnail(index, null);
                        }
                    });
                    return;
                }
                Bitmap out = null;
                try {
                    Bitmap cached = bitmaps != null ? bitmaps[index] : null;
                    if (cached != null && !cached.isRecycled()) {
                        int w = Math.min(targetW, cached.getWidth());
                        int h = Math.max(1, Math.round((float) w * cached.getHeight() / cached.getWidth()));
                        out = Bitmap.createScaledBitmap(cached, w, h, true);
                    } else {
                        synchronized (lock) {
                            if (renderer != null && !closed) {
                                PdfRenderer.Page p = renderer.openPage(index);
                                try {
                                    int pw = Math.max(1, p.getWidth());
                                    int ph = Math.max(1, p.getHeight());
                                    int h = Math.max(1, Math.round((float) targetW * ph / pw));
                                    out = Bitmap.createBitmap(targetW, h, Bitmap.Config.ARGB_8888);
                                    out.eraseColor(Color.WHITE);
                                    p.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                } finally {
                                    try {
                                        p.close();
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (nightMode == NIGHT_INVERT) {
                                    NightFilter.smartInvert(out);
                                } else if (nightMode == NIGHT_DIM) {
                                    // 暗色档不反色，正文那边是叠一层蒙版；缩略图也压暗，观感才一致
                                    Canvas dimCanvas = new Canvas(out);
                                    Paint dimPaint = new Paint();
                                    dimPaint.setColor(0x66000000);
                                    dimCanvas.drawRect(0, 0, out.getWidth(), out.getHeight(), dimPaint);
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (out != null) {
                        try {
                            out.recycle();
                        } catch (Throwable ignored) {
                        }
                        out = null;
                    }
                }
                final Bitmap result = out;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onThumbnail(index, result);
                    }
                });
            }
        });
    }

    /** 排到这一页时，总览还关不关心它（没设窗口 = 不限制）。 */
    private boolean thumbStillWanted(int index) {
        int from = thumbFrom;
        int to = thumbTo;
        if (from < 0 || to < from) return true;
        return index >= from && index <= to;
    }

    /**
     * 暂停正文渲染：总览面板盖在最上面时用，免得后台还在为看不见的页排队。
     */
    public void setPaused(boolean p) {
        paused = p;
        if (!p) invalidate();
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
        updatePageBg();
        releaseAllBitmaps();
        invalidate();
    }

    @Override
    public void setNight(boolean n) {
        setNightMode(n ? NIGHT_INVERT : NIGHT_OFF);
    }

    /** 顶栏高度：让首页顶部不被悬浮胶囊遮住。 */
    public void setTopInset(int px) {
        if (px == topInset) return;
        topInset = px;
        topPad = baseTopPad + topInset;
        computeLayout();
        scrollToY(scrollY);
    }

    /** 位图内存预算：按系统给的单进程堆取一半，夹在 16–96 MB（低配机自动降级）。 */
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
        linkSource = file;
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

    /**
     * 右侧滚动条气泡里显示「当前页 / 总页数」。
     *
     * 用 pageAt(viewH * 0.35f) 而不是 currentPage 字段，是因为拖动的过程中
     * onScrollChanged → updateCurrentPage 会刷新字段，两者本来一致；这里直接按
     * 当前位置算，拖动时不会出现"气泡比画面慢一帧"的错位。
     */
    @Override
    protected String fastBarLabel(float progress) {
        if (!ready || pageTopZ1 == null || pageCount <= 0) return null;
        return (pageAt(viewH * 0.35f) + 1) + " / " + pageCount;
    }

    @Override
    protected int backgroundColor() {
        if (night) return 0xFF0F1216;
        if (paper) return ReaderPaper.BG;
        return themeColor(R.attr.pageBg, 0xFFF2F6FC);
    }

    private void updatePageBg() {
        if (night) pageBgPaint.setColor(0xFF303030);
        else if (paper) pageBgPaint.setColor(ReaderPaper.SHEET);
        else pageBgPaint.setColor(themeColor(R.attr.cardBg, 0xFFFFFFFF));
    }

    @Override
    protected void onNightChanged() {
        // 基类的 setNight 会走这里；PDF 的三档模式由 setNightMode 处理，这里只兜底。
        releaseAllBitmaps();
    }

    @Override
    protected void onPaperChanged() {
        updatePageBg();
        invalidate();
    }

    @Override
    protected void onScrollChanged() {
        // 页码跟着滚动位置走（惯性/拖动都经过这里）
        updateCurrentPage();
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
        probeGen++;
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
        wantFrom = -1;
        wantTo = -1;
        scrollX = 0;
        scrollY = 0;
        zoom = 1f;
        renderStep = 4;
        linkDoc = null;
        linkSource = null;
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

                    // 启动时只探测前几页，拿一个可用的页宽高比当整本默认值。
                    // 旧实现把每一页都 openPage 一遍：500 MB / 几千页的 PDF 光这一步就要好几秒，
                    // Android 9 上的旧 PDFium 更慢（FPDF_LoadPage 还会解析页面内容）。
                    float refAspect = 842f / 595f;      // A4 兜底
                    boolean[] broken = new boolean[n];
                    boolean[] missing = new boolean[n];
                    int refPage = -1;
                    int probeFirst = Math.min(n, 32);
                    for (int i = 0; i < probeFirst && refPage < 0; i++) {
                        PdfRenderer.Page p = null;
                        try {
                            p = r.openPage(i);
                            int w = p.getWidth();
                            int h = p.getHeight();
                            if (w > 0 && h > 0) {
                                refAspect = (float) h / (float) w;
                                refPage = i;
                            } else {
                                broken[i] = true;
                                missing[i] = true;
                            }
                        } catch (Throwable t) {
                            broken[i] = true;
                            missing[i] = true;
                        } finally {
                            closePage(p);
                        }
                    }
                    if (refPage < 0) {
                        r.close();
                        // 文档能解析，但前面的页全都取不出来
                        postError(text(R.string.pdf_no_usable_page));
                        return;
                    }

                    float[] asp = new float[n];
                    for (int i = 0; i < n; i++) asp[i] = refAspect;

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
                    final int gen = probeGen;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            computeLayout();
                            updateCurrentPage();
                            if (pdfListener != null) pdfListener.onReady(n);
                            invalidate();
                        }
                    });
                    // 其余页的真实尺寸在后台分块补齐（用户开始滚动就停，避免重排跳动）
                    probePageSizes(opened, n, aspFinal, brokenFinal, missingFinal, gen);
                    // 内部链接慢慢解析：比页尺寸更不急，失败了也只是点不动，不影响阅读
                    if (linkSource != null) loadLinksAsync(linkSource, gen);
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

    /**
     * 后台解析内部链接。
     *
     * <p>为什么要等一会儿：解析要重新打开文件、走一遍 xref 和页树，对几百页的文档是
     * 几十到几百毫秒的重活。首页渲染优先级更高，先让它把画面出来。</p>
     *
     * <p>失败了就保持 {@code linkDoc == null}，点击行为退回「切换工具栏」——
     * 用户完全感觉不到链接功能缺失，但也不会因此打不开文档。</p>
     */
    private void loadLinksAsync(final File f, final int gen) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(700);
                } catch (InterruptedException e) {
                    return;
                }
                if (gen != probeGen || closed) return;
                final PdfLinks parsed = PdfLinks.load(f);
                if (parsed == null) return;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != probeGen || closed || !ready) return;
                        linkDoc = parsed;
                    }
                });
            }
        }, "pdf-links");
        t.setDaemon(true);
        t.start();
    }

    /** 有没有解析出链接（探针与调试用）。 */
    public boolean hasLinks() {
        return linkDoc != null;
    }

    /**
     * 点击进页面：先看是不是点在某个链接矩形上。
     *
     * <p>坐标换算全用比例：{@code pdf-links} 里存的是 0..1（左上原点），这里把
     * 手指位置换算成同一个比例再问 {@link PdfLinks#targetAt}。这样不用关心 DPI、
     * 缩放、页面尺寸，也不会因为「渲染分辨率变了」而错位。</p>
     *
     * @return true 表示已经跳页（这次点击不再切换工具栏）
     */
    @Override
    protected boolean onContentTap(float contentX, float contentY) {
        PdfLinks links = linkDoc;
        if (links == null || !ready || pageTopZ1 == null || baseWidth <= 0) return false;
        int page = pageAtContentY(contentY);
        if (page < 0 || page >= pageCount || aspect == null) return false;
        float h = baseWidth * aspect[page];
        if (h <= 0) return false;
        float nx = (contentX - pad) / baseWidth;
        float ny = (contentY - pageTopZ1[page]) / h;
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return false;
        int target = links.targetAt(page, nx, ny);
        if (target < 0 || target >= pageCount) return false;
        jumpToPage(target);
        return true;
    }

    /** 按 zoom=1 内容坐标找页；超过正文范围返回 -1（点在页间距或上下留白上）。 */
    private int pageAtContentY(float cy) {
        if (pageTopZ1 == null || aspect == null) return -1;
        for (int i = 0; i < pageCount; i++) {
            float top = pageTopZ1[i];
            float bottom = top + baseWidth * aspect[i];
            if (cy >= top && cy < bottom) return i;
        }
        return -1;
    }

    /**
     * 后台分块探测每页真实宽高比（每 24 页提交一次）。
     *
     * 只有在用户还没滚动（scrollY 约等于 0）时才允许重排：一旦滚动到别处，
     * 重排会让当前阅读位置突然跳走，宁可保留"整本按首页尺寸"的近似。
     * 坏页（页对象缺失）不参与重排，只标记出来走占位。
     */
    private void probePageSizes(final PdfRenderer r, final int n, final float[] asp,
                                final boolean[] broken, final boolean[] missing, final int gen) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(400);          // 先把首页让给用户，别抢 CPU
                } catch (InterruptedException e) {
                    return;
                }
                final int chunk = 24;
                for (int base = 0; base < n; base += chunk) {
                    if (gen != probeGen || closed) return;
                    final int from = base;
                    final int to = Math.min(n, base + chunk);
                    final float[] chunkAsp = new float[to - from];
                    final boolean[] chunkBad = new boolean[to - from];
                    for (int i = from; i < to; i++) {
                        // 总览打开时让路（v2.6.6）：缩略图也要用这把锁，探测一直占着就是干等
                        if (gen != probeGen || closed || paused) return;
                        PdfRenderer.Page p = null;
                        try {
                            synchronized (lock) {
                                if (renderer != r) return;
                                p = r.openPage(i);
                                int w = p.getWidth();
                                int h = p.getHeight();
                                if (w > 0 && h > 0) chunkAsp[i - from] = (float) h / (float) w;
                                else chunkBad[i - from] = true;
                            }
                        } catch (Throwable e) {
                            chunkBad[i - from] = true;
                        } finally {
                            closePage(p);
                        }
                        try {
                            // 每页之间让一下：探测是后台活，不该把渲染锁占满
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != probeGen || closed || !ready) return;
                            if (scrollY > 1f) {
                                probeGen++;         // 用户已经在读别的位置，放弃重排
                                return;
                            }
                            boolean relayout = false;
                            synchronized (lock) {
                                for (int k = 0; k < chunkAsp.length; k++) {
                                    int i = from + k;
                                    if (i >= pageCount) break;
                                    if (chunkBad[k]) {
                                        if (pageBroken != null) pageBroken[i] = true;
                                        if (pageMissing != null) pageMissing[i] = true;
                                    } else if (chunkAsp[k] > 0 && aspect != null) {
                                        // 绝大多数 PDF 每页尺寸一致，差得很小就不重排，省得反复重绘
                                        if (Math.abs(chunkAsp[k] - aspect[i]) > 0.002f) {
                                            aspect[i] = chunkAsp[k];
                                            relayout = true;
                                        }
                                    }
                                }
                            }
                            if (relayout) {
                                computeLayout();
                                invalidate();
                            }
                        }
                    });
                }
            }
        }, "pdf-page-probe");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** 探针用：打开/关闭一页，用于测"逐页探测"的代价。 */
    public void openPageAndCloseForTiming(int index) {
        synchronized (lock) {
            if (renderer == null) return;
            PdfRenderer.Page p = null;
            try {
                p = renderer.openPage(index);
                p.getWidth();
            } catch (Throwable ignored) {
            } finally {
                closePage(p);
            }
        }
    }

    private static void closePage(PdfRenderer.Page p) {
        if (p != null) {
            try {
                p.close();
            } catch (Throwable ignored) {
            }
        }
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
        // 只有「适应宽度」：页面宽度就是可用宽度
        baseWidth = Math.max(1f, viewW - 2 * pad);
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

    /**
     * 缩放刻度变了：按新分辨率重渲染，但**不清空旧位图**。
     *
     * <p>以前这里调 {@code releaseAllBitmaps()}，跨越刻度阈值（滑块每格、捏合松手）时
     * 屏幕上的页面会瞬间变成空白占位，重渲染完成前一直白屏，看起来就是「闪一下」，
     * 夜间模式下尤其刺眼（v2.9.9）。现在旧位图先按新倍率拉伸/缩小顶着，
     * 新分辨率的位图到了再无缝替换。</p>
     */
    private void updateRenderStep() {
        int step = Math.max(1, Math.round(zoom / RENDER_STEP));
        if (step != renderStep) {
            renderStep = step;
            invalidate();
        }
    }

    // ------------------------------------------------------------ 绘制

    @Override
    protected void onDrawContent(Canvas canvas) {
        if (!ready) {
            // 基类在 contentReady()==false 时用屏幕坐标调用本方法
            prepareTextPaint(night ? 0xFFBDBDBD : (paper ? ReaderPaper.SUB : 0xFF666666));
            drawCenteredMultiline(canvas,
                    errorMessage != null ? errorMessage : text(R.string.loading),
                    viewW / 2f, viewH / 2f);
            return;
        }
        if (pageTopZ1 == null) return;

        int first = firstVisiblePage();
        if (first < 0) return;
        // 先记下「这一帧真正要画哪些页」：worker 线程排到旧任务时据此判断还要不要渲染。
        // 拖动滚动条时视口每帧都在跳，这一步就是 v2.3.1 修积压的依据。
        wantFrom = first;
        wantTo = first;
        for (int i = first; i < pageCount; i++) {
            float topZ1 = pageTopZ1[i];
            float hZ1 = baseWidth * aspect[i];
            float screenTop = topZ1 * zoom - scrollY;
            if (screenTop > viewH) break;
            if (screenTop + hZ1 * zoom < 0) continue;
            wantTo = i;
            drawPage(canvas, i, pad, topZ1, baseWidth, hZ1);
        }
    }

    /** 以 zoom=1 坐标绘制一页（画布已被基类平移与缩放）。 */
    /** 页面圆角（v2.6：让每一页像一张纸，而不是贴满屏幕的方块）。 */
    private float cardRadius() {
        return 14f * getResources().getDisplayMetrics().density;
    }

    private void drawPage(Canvas canvas, int index, float left, float top, float w, float h) {
        dstRect.set(left, top, left + w, top + h);
        float r = cardRadius();
        if (isBroken(index)) {
            // 这一页在文件里没有可用的页对象，或者渲染失败过：画占位，不再反复重试
            canvas.drawRoundRect(dstRect, r, r, pageBgPaint);
            canvas.drawRoundRect(dstRect, r, r, borderPaint);
            prepareTextPaint(night ? 0xFF9E9E9E : (paper ? ReaderPaper.SUB : 0xFF888888));
            canvas.drawText(text(isMissing(index)
                            ? R.string.pdf_page_missing : R.string.pdf_page_failed,
                            index + 1),
                    left + w / 2f, top + h / 2f, textPaint);
            return;
        }
        Bitmap bmp = bitmaps != null ? bitmaps[index] : null;
        boolean stale = bmp != null && bitmapStep[index] != renderStep;
        if (bmp != null && !bmp.isRecycled()) {
            // 旧刻度的位图也先画出来顶着（缩放后临时糊一点），不要让页面变空白。
            // 同时排一个新刻度的渲染任务，结果回来会替换掉它。
            srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
            // 位图本身是方角，裁成圆角再画
            cardClip.reset();
            cardClip.addRoundRect(dstRect, r, r, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(cardClip);
            canvas.drawBitmap(bmp, srcRect, dstRect, pagePaint);
            if (nightMode == NIGHT_DIM) {
                // 暗色模式：不反色（照片、图表保持本色），只把整体压暗
                canvas.drawRect(dstRect, dimPaint);
            } else if (paper && nightMode == NIGHT_OFF) {
                // 纸张护眼：在页面上叠一层很淡的暖色，保持图表/图片可读
                canvas.drawRect(dstRect, paperPaint);
            }
            canvas.restore();
            if (stale) requestRender(index);
        } else {
            canvas.drawRoundRect(dstRect, r, r, pageBgPaint);
            canvas.drawRoundRect(dstRect, r, r, borderPaint);
            prepareTextPaint(night ? 0xFF9E9E9E : (paper ? ReaderPaper.SUB : 0xFF888888));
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
        if (paused) return;                       // 总览盖在上面时不为看不见的页排队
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
                // v2.3.1：排到时先看视口还在不在这一页附近。
                // 拖动滚动条从第 1 页滑到第 115 页，队列里会积压几十页，
                // 每页 ~300 ms（实测扫描件 213+46），落点页排在最后要等十几秒。
                // 丢弃已经不在这附近的页，代价只有几微秒。
                if (!stillWanted(index, stepAtRequest)) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (rendering != null && index < rendering.length) {
                                rendering[index] = false;   // 允许以后再排
                            }
                            // 万一这期间用户又滑回来了，清标志后需要重绘一次才会重新排队
                            if (RenderWindow.accepts(index, wantFrom, wantTo, RenderWindow.AHEAD)) {
                                invalidate();
                            }
                        }
                    });
                    return;
                }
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
                                // 同样不 recycle：缩略图线程可能正在读旧图
                                cacheBytes -= old.getByteCount();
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

    /**
     * 排到这一页时，视口还关不关心它。
     *
     * 三个放行条件：文档没关、缩放刻度没变（旧分辨率的图没用）、页号还在可见范围附近。
     * 判定本身在 {@link RenderWindow} 里，纯算术，可 headless 验证。
     */
    private boolean stillWanted(int index, int stepAtRequest) {
        if (closed) return false;
        if (stepAtRequest != renderStep) return false;
        return RenderWindow.accepts(index, wantFrom, wantTo, RenderWindow.AHEAD);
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
            // 不调 recycle()：缩略图线程可能正拿着这个位图做缩放，提前回收会抛
            // "trying to use a recycled bitmap"，随后被吞掉变成永久空白。
            // 丢掉引用交给 GC 就够了（与 PageOverviewView.recycleThumbs 同理）。
            cacheBytes -= bitmaps[victim].getByteCount();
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

    /**
     * 丢掉所有缓存的正文位图（夜间切换 / 转屏 / 换文档 / 关闭时调用）。
     *
     * <p>这里只置空引用、不调 {@code recycle()}：缩略图线程会直接读 {@code bitmaps[index]}
     * 做缩放，UI 线程把它回收掉之后 {@code createScaledBitmap} 会抛异常，
     * 被外层 catch 吞掉后返回 null，总览把这一格当作坏页永远留白（v2.9.9）。
     * 缓存预算已经按引用丢弃，内存交给 GC 回收即可。</p>
     */
    private void recycleBitmaps() {
        if (bitmaps != null) {
            for (int i = 0; i < bitmaps.length; i++) {
                bitmaps[i] = null;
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
