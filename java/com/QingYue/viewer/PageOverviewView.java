package com.QingYue.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Scroller;

/**
 * 「页面总览」：一屏缩略图网格，点一下就跳过去（v2.4）。
 *
 * 只做 PDF —— docx / TXT / EPUB 没有稳定的「页」概念，套上反而别扭。
 *
 * 分工：
 *   · {@link PageOverviewGeometry} 纯算术（列数、格子、命中、可见范围），可 headless 验
 *   · {@link PageOverviewPainter} 纯绘制（只看 Canvas），可以出 PNG 看样式
 *   · 这个类只管三件事：手势/惯性、缩略图请求与缓存、把两边接起来
 *
 * 缩略图从 {@link PdfPageView} 那边排队生成（复用同一个单线程与 PdfRenderer 锁），
 * 所以拖网格不会和正文渲染抢线程；关掉面板后回来的响应会被「代号」作废，避免白干活。
 */
public class PageOverviewView extends View {

    public interface Listener {
        /** 用户点了第 page0 页。 */
        void onPickPage(int page0);

        /** 用户点了「关闭」或空白处要求退出。 */
        void onCloseRequested();
    }

    /**
     * 缓存上限的**兜底值**。
     *
     * v2.6.5 的教训：以前写死 20，可一屏能放下 20+ 张（5 列 × 4 行 = 24），
     * 于是每渲染好一张就把"页码最小"的那张删掉 —— 正好是最上面一排，
     * 表现就是「上排一直空白、下排有图」，看起来像加载失败。
     * 现在上限按可见数量动态算，且按"离视口中心的距离"淘汰。
     */
    private static final int MIN_CACHE = 24;
    private static final int MAX_CACHE = 48;

    private PdfPageView source;
    private Listener listener;
    private boolean night;
    private boolean opened;

    private int generation;
    private int pageCount;
    private int currentPage;
    private float aspect = 841f / 595f;
    private float scrollY;
    /** 刚打开时要把当前页滚到中间；等真正量出尺寸后（onDraw）再做。 */
    private boolean pendingScrollToCurrent;

    private final Scroller scroller;
    private final GestureDetector gestures;
    private final PageOverviewPainter painter = new PageOverviewPainter();
    private final ThumbCache thumbs = new ThumbCache();
    private PageOverviewGeometry geometry;

    public PageOverviewView(Context c) {
        this(c, null);
    }

    public PageOverviewView(Context c, AttributeSet a) {
        super(c, a);
        scroller = new Scroller(c);
        gestures = new GestureDetector(c, new Gestures());
        setFocusable(true);
        setClickable(true);
    }

    // ------------------------------------------------------------ 对外 API

    public void setListener(Listener l) {
        listener = l;
    }

    public boolean isOpen() {
        return opened;
    }

    /** 打开面板：读一遍文档状态，滚到当前页附近。 */
    public void open(PdfPageView pv, boolean nightMode) {
        source = pv;
        opened = true;
        generation++;
        recycleThumbs();
        geometry = null;
        night = nightMode;
        pageCount = pv != null ? pv.pageCount() : 0;
        aspect = pv != null ? pv.pageAspect() : 1.414f;
        currentPage = pv != null ? pv.currentPage() : 0;
        scrollY = 0f;
        pendingScrollToCurrent = true;
        setVisibility(VISIBLE);
        invalidate();
    }

    public void close() {
        opened = false;
        generation++;
        // 队列里还没跑的缩略图任务立刻作废，否则"点缩略图跳页"要等它们跑完
        if (source != null) source.cancelThumbnails();
        recycleThumbs();
        setVisibility(GONE);
    }

    /** 夜间切换后重来一遍缩略图（反色规则变了）。 */
    public void setNight(boolean n) {
        if (night == n) return;
        night = n;
        generation++;
        recycleThumbs();
        invalidate();
    }

    // ------------------------------------------------------------ 几何

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    /** 状态栏高度：Android 15+ 强制 edge-to-edge 时标题栏要往下让这么多。 */
    private int topInset;

    /**
     * 设置顶部系统栏高度。总览是整屏铺满的，标题栏和关闭按钮都画在自己的坐标系里，
     * edge-to-edge 之后不加这一截就会压在状态栏下面（按钮点不到）。
     */
    public void setTopInset(int px) {
        if (px == topInset) return;
        topInset = px;
        geometry = null;      // 标题栏变了，网格要重新算
        invalidate();
    }

    private PageOverviewGeometry geometry() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return null;
        if (geometry == null || geometry.width != w || geometry.height != h) {
            float d = density();
            geometry = new PageOverviewGeometry(w, h,
                    56 * d + topInset,   // 标题栏（+ 状态栏）
                    16 * d,   // 左右留白
                    12 * d,   // 网格上留白
                    24 * d,   // 网格下留白
                    12 * d,   // 列间距
                    16 * d,   // 行间距（含页码之间）
                    22 * d,   // 页码那一行
                    aspect,
                    100 * d); // 一格最小宽度 → 决定列数（太大放不下几张，太小看不清）
        }
        return geometry;
    }

    // ------------------------------------------------------------ 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        PageOverviewGeometry g = geometry();
        if (g == null) return;
        // 打开瞬间还没有尺寸，等这一帧量出来了再定位到当前页
        if (pendingScrollToCurrent) {
            pendingScrollToCurrent = false;
            scrollY = g.scrollForIndex(currentPage, pageCount);
        }
        requestThumbs(g);
        painter.draw(canvas, g, scrollY, pageCount, currentPage, night, density(),
                new PageOverviewPainter.Thumbs() {
                    @Override
                    public Bitmap thumb(int index) {
                        return thumbs.get(index);
                    }
                },
                text(R.string.overview, "页面总览"), text(R.string.close, "关闭"));
    }

    private String text(int resId, String fallback) {
        try {
            return getContext().getString(resId);
        } catch (Throwable t) {
            return fallback;
        }
    }

    // ------------------------------------------------------------ 缩略图

    private void requestThumbs(PageOverviewGeometry g) {
        if (source == null || pageCount <= 0) return;
        int first = g.firstVisibleIndex(scrollY, pageCount);
        int last = g.lastVisibleIndex(scrollY, pageCount);
        if (first < 0 || last < first) return;

        int from = Math.max(0, first - g.columns);
        int to = Math.min(pageCount - 1, last + g.columns);
        int w = Math.max(32, (int) g.cellW);
        // 告诉正文只关心这一片：滑走之后队列里的旧任务会自动跳过
        source.setThumbWindow(from, to);

        // 渲染顺序很关键（v2.6.6）：每张约 200 ms，先排没用的就是白等。
        // ① 当前页（打开面板第一眼要看到"我在第几页"），但只有它就在附近时才值得先排
        if (currentPage >= from && currentPage <= to) requestThumb(currentPage, w);
        // ② 屏幕上真正看得见的那几行
        for (int i = first; i <= last; i++) requestThumb(i, w);
        // ③ 上下各一圈预备（滚一点就有图，不用等）
        for (int i = from; i < first; i++) requestThumb(i, w);
        for (int i = last + 1; i <= to; i++) requestThumb(i, w);

        int keepFrom = Math.max(0, first - 2 * g.columns);
        int keepTo = Math.min(pageCount - 1, last + 2 * g.columns);
        thumbs.evict(keepFrom, keepTo, ThumbCache.limitFor(first, last, g.columns));
    }

    private void requestThumb(final int index, final int targetW) {
        if (source == null || !thumbs.needsRequest(index)) return;
        thumbs.markLoading(index);
        final int gen = generation;
        source.requestThumbnail(index, targetW, new PdfPageView.ThumbListener() {
            @Override
            public void onThumbnail(int idx, Bitmap bmp) {
                thumbs.clearLoading(idx);
                if (gen != generation) return;    // 面板已关或已换文档：结果直接丢掉
                if (bmp == null) return;          // 坏页：保持占位，不反复重试
                thumbs.put(idx, bmp);
                invalidate();
            }
        });
    }

    /**
     * 只保留窗口附近的缩略图，别的丢掉。
     *
     * 这里**不调 recycle()**：这些位图可能还被上一帧记录下来的显示列表引用着，
     * 提前 recycle 会在渲染线程那边抛 "trying to use a recycled bitmap"（真机上就是闪退）。
     * ARGB_8888 位图的像素在 Java 堆上，丢掉引用交给 GC 就够了。
     */
    private void recycleThumbs() {
        thumbs.clear();
    }

    // ------------------------------------------------------------ 手势

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        gestures.onTouchEvent(event);
        return true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            PageOverviewGeometry g = geometry();
            if (g != null) scrollY = g.clampScroll(scroller.getCurrY(), pageCount);
            invalidate();
        }
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {

        @Override
        public boolean onDown(MotionEvent e) {
            scroller.forceFinished(true);
            return true;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            PageOverviewGeometry g = geometry();
            if (g == null) return true;
            scrollY = g.clampScroll(scrollY + dy, pageCount);
            invalidate();
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            PageOverviewGeometry g = geometry();
            if (g == null || pageCount <= 0) return true;
            // 和 ZoomScrollView 同一个坑：onFling 的 vy 与 Scroller 的符号约定相反
            scroller.fling(0, (int) scrollY, 0, (int) -vy,
                    0, 0, 0, (int) g.maxScroll(pageCount));
            invalidate();
            return true;
        }

        @Override
        public boolean onSingleTapUp(MotionEvent e) {
            PageOverviewGeometry g = geometry();
            if (g == null) return true;
            float x = e.getX();
            float y = e.getY();
            if (y < g.headerH && x > getWidth() - density() * 88f) {
                if (listener != null) listener.onCloseRequested();
                return true;
            }
            int idx = g.indexAt(x, y, scrollY, pageCount);
            if (idx >= 0 && listener != null) listener.onPickPage(idx);
            return true;
        }
    }
}
