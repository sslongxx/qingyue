package com.QingYue.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.Scroller;

/**
 * 「连续缩放 + 惯性滚动」基类。
 *
 * 这里集中了 PDF 阅读器上已验证过的手势逻辑（含两个已修 bug：
 * 惯性速度取反、缩放不做档位吸附），docx 视图直接复用，避免两份实现漂移。
 *
 * 子类只需：
 *   · 给出 zoom=1 时的内容尺寸（contentHeightZ1 / contentWidthZ1）
 *   · 用 zoom=1 坐标实现 onDrawContent()
 */
public abstract class ZoomScrollView extends View {

    /** 缩放稳定后的回调（倍率滑块要跟着手势缩放同步）。 */
    public interface ZoomListener {
        void onZoomSettled(float zoom);
    }

    public interface Listener {
        /** 0..1，用于显示阅读进度。 */
        void onScrollProgress(float fraction);

        void onTap();
    }

    /** v2.6.4：下限放到 16%，配合"只保留适应宽度"后统一成 16%~400%。 */
    protected static final float MIN_ZOOM = 0.16f;
    protected static final float MAX_ZOOM = 4f;
    protected static final float DOUBLE_TAP_ZOOM = 2.5f;

    protected float zoom = 1f;
    protected float scrollX;
    protected float scrollY;
    protected int viewW;
    protected int viewH;
    protected boolean night;
    /** v2.12.0：纸张护眼主题（仅在日间模式下生效）。 */
    protected boolean paper;

    // ---- 快速滚动条（v2.3）：右侧细轨道 + 可拖动滑块 + 拖动时的进度气泡
    /** 空闲时的不透明度：完全不画的话用户根本发现不了这条轨道。 */
    private static final float FAST_IDLE_ALPHA = 0.55f;
    private static final int FAST_FADE_DELAY_MS = 900;
    private static final float FAST_TOUCH_DP = 30f;   // 右边缘多宽算「抓住滚动条」
    private static final float FAST_MIN_THUMB_DP = 44f;

    private boolean fastBarEnabled = true;
    private boolean fastBarDragging;
    private float fastBarAlpha = FAST_IDLE_ALPHA;
    private int fastBarInset;                        // 顶栏高度：滚动条从它下面开始
    private final FastScrollPainter fastBarPainter = new FastScrollPainter();

    private final Scroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaleDetector;
    private Listener listener;
    private ZoomListener zoomListener;
    /** 锁定倍率：手势（捏合、双击）不再改变缩放；滑块等显式操作照常生效。 */
    private boolean zoomLocked;

    public ZoomScrollView(Context c) {
        this(c, null);
    }

    public ZoomScrollView(Context c, AttributeSet a) {
        super(c, a);
        scroller = new Scroller(c);
        gestures = new GestureDetector(c, new GestureListener());
        scaleDetector = new ScaleGestureDetector(c, new ScaleListener());
        setFocusable(true);
    }

    // ------------------------------------------------------------ 子类接口

    /** zoom=1 时的内容高度（px）。 */
    protected abstract float contentHeightZ1();

    /** zoom=1 时的内容宽度（px），默认等于视图宽度（不横向滚动）。 */
    protected float contentWidthZ1() {
        return viewW;
    }

    protected boolean contentReady() {
        return true;
    }

    /** 用 zoom=1 坐标绘制内容；画布已被平移与缩放。 */
    protected abstract void onDrawContent(Canvas canvas);

    /** 缩放变化后的回调（一般不需要处理，因为画布会整体缩放）。 */
    protected void onScaleChanged() {
    }

    /**
     * 滚动位置变化后的回调（手指拖动、惯性、跳页、缩放都会触发）。
     *
     * v1.9 之前 PdfPageView 只在"打开/跳页/尺寸变化"时更新当前页，
     * 手指一路滑下去页码一直停在第 1 页；这个钩子就是补这条线的。
     */
    protected void onScrollChanged() {
    }

    /**
     * 缩放"稳定下来"的回调：捏合松手、或双击缩放结束时各调一次。
     *
     * 与 {@link #onScaleChanged()} 分开是有意的：捏合过程中每帧都会缩放，
     * 此时不该做重活（PDF 视图靠它把"按新分辨率重渲染"推迟到松手后，避免捏合时闪烁）。
     */
    protected void onZoomSettled() {
    }

    /** 夜间模式变化后的回调。 */
    protected void onNightChanged() {
    }

    /** 纸张护眼主题变化后的回调。 */
    protected void onPaperChanged() {
    }

    /**
     * 内容坐标（zoom=1 单位）上的单击。
     *
     * @return true 表示已消费该次点击（例如命中了一个可编辑段落），不再切换顶栏
     */
    protected boolean onContentTap(float contentX, float contentY) {
        return false;
    }

    /** 内容坐标上的长按。 */
    protected void onContentLongPress(float contentX, float contentY) {
    }

    protected int backgroundColor() {
        if (night) return 0xFF0F1216;
        if (paper) return ReaderPaper.BG;
        return themeColor(R.attr.pageBg, 0xFFF2F6FC);
    }

    /** 取当前主题里的颜色（实现见 {@link ThemeColors}）。 */
    protected int themeColor(int attr, int fallback) {
        return ThemeColors.resolve(getContext(), attr, fallback);
    }

    // ------------------------------------------------------------ 对外 API

    public void setListener(Listener l) {
        listener = l;
    }

    public void setZoomListener(ZoomListener l) {
        zoomListener = l;
    }

    /**
     * 锁定 / 解锁倍率。
     *
     * 锁定只拦「手势」引起的缩放，滑块这种明确操作不拦——用户点滑块就是想要改倍率，
     * 再拦一次反而莫名其妙。
     */
    public void setZoomLocked(boolean locked) {
        zoomLocked = locked;
    }

    public boolean isZoomLocked() {
        return zoomLocked;
    }

    /** 直接设定倍率（保持视口中心不动），参数是**显示倍率**，供倍率滑块使用。 */
    public void setZoomLevel(float z) {
        setZoom(zoomToInternal(z), viewW / 2f, viewH / 2f);
    }

    public void setNight(boolean n) {
        if (night == n) return;
        night = n;
        onNightChanged();
        invalidate();
    }

    public boolean isNight() {
        return night;
    }

    /** 设置纸张护眼主题（与夜间互斥：夜间时由各视图自己忽略 paper）。 */
    public void setPaper(boolean p) {
        if (paper == p) return;
        paper = p;
        onPaperChanged();
        invalidate();
    }

    public boolean isPaper() {
        return paper;
    }

    public float currentZoom() {
        return displayZoom();
    }

    /**
     * 对外显示的倍率（v2.6.3）。
     *
     * 内部 zoom 是"相对基准宽度的倍数"，而基准宽度在两种适应模式下不一样
     * （适应宽度 = 屏宽，适应整页 = 按页高算出来的更窄宽度）。
     * 直接把内部 zoom 显示成百分比，就会出现"两个 100% 大小完全不同"。
     * 子类把内部值换算成"相对适应宽度"的百分比再给外面看，数字才有可比性。
     */
    protected float displayZoom() {
        return zoom * zoomDisplayFactor();
    }

    /** 内部 zoom → 显示倍率的换算系数（1 表示两者一致）。 */
    protected float zoomDisplayFactor() {
        return 1f;
    }

    /** 把"显示倍率"换算回内部 zoom。 */
    protected float zoomToInternal(float display) {
        float f = zoomDisplayFactor();
        return f > 0.01f ? display / f : display;
    }

    /** 通知外部"倍率变了"（显示口径）。 */
    protected void notifyZoomSettled() {
        onZoomSettled();
        if (zoomListener != null) zoomListener.onZoomSettled(displayZoom());
    }

    /** 当前缩放下的内容总高度（px）：供外部显示进度或判断是否到底。 */
    public float totalContentHeight() {
        return contentHeightZ1() * zoom;
    }

    public void scrollToY(float y) {
        scrollY = clamp(y, 0f, maxScrollY());
        onScrollChanged();
        notifyProgress();
        invalidate();
    }

    // ------------------------------------------------------------ 几何

    protected float maxScrollY() {
        return Math.max(0f, contentHeightZ1() * zoom - viewH);
    }

    protected float maxScrollX() {
        return Math.max(0f, contentWidthZ1() * zoom - viewW);
    }

    protected static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private void clampScroll() {
        scrollY = clamp(scrollY, 0f, maxScrollY());
        scrollX = clamp(scrollX, 0f, maxScrollX());
    }

    private void notifyProgress() {
        showFastBar();
        if (listener == null) return;
        float max = maxScrollY();
        listener.onScrollProgress(max <= 0 ? 1f : clamp(scrollY / max, 0f, 1f));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        viewW = w;
        viewH = h;
        clampScroll();
        invalidate();
    }

    /** 直接设定缩放，保持 (focusX, focusY) 处内容不动。 */
    protected void setZoom(float newZoom, float focusX, float focusY) {
        float oldZoom = zoom;
        newZoom = clamp(newZoom, MIN_ZOOM, MAX_ZOOM);
        if (newZoom == oldZoom) return;
        float cY = contentYAt(focusY);
        float cX = contentXAt(focusX);
        zoom = newZoom;
        scrollY = cY * zoom - focusY;
        scrollX = ZoomGeometry.scrollXKeepingFocus(cX, zoom, focusX);
        clampScroll();
        onScaleChanged();
        onScrollChanged();
        notifyZoomSettled();
        notifyProgress();
        invalidate();
    }

    // ------------------------------------------------------------ 快速滚动条

    /** 关掉右侧滚动条（默认开）。 */
    public void setFastBarEnabled(boolean on) {
        if (fastBarEnabled == on) return;
        fastBarEnabled = on;
        invalidateFastBar();
    }

    /**
     * 顶栏高度（px）。滚动条从顶栏下沿开始，否则进度 0 时滑块顶端正好被顶栏盖住，
     * 那段区域的手势也被顶栏吃掉，拖不到最上面。
     */
    public void setFastBarInset(int px) {
        fastBarInset = Math.max(0, px);
        invalidateFastBar();
    }

    public boolean isFastBarEnabled() {
        return fastBarEnabled;
    }

    /**
     * 拖动气泡里显示的文字。默认 null = 用百分比；PDF 覆盖成「12 / 373」这样的页码。
     *
     * @param progress 0..1
     */
    protected String fastBarLabel(float progress) {
        return null;
    }

    private float dp(float v) {
        return v * density();
    }

    /** 1dp = 多少 px（探针里也能用同一个换算）。 */
    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    private boolean fastBarVisible() {
        return fastBarEnabled && viewW > 0 && viewH > 0 && maxScrollY() > 0.5f;
    }

    private float fastBarTrackTop() {
        return Math.max(dp(8f), fastBarInset + dp(6f));
    }

    private float fastBarTrackH() {
        return Math.max(0f, viewH - fastBarTrackTop() - dp(8f));
    }

    private float fastBarThumbH() {
        return FastScrollGeometry.thumbHeight(
                viewH, contentHeightZ1() * zoom, fastBarTrackH(), dp(FAST_MIN_THUMB_DP));
    }

    /** 当前进度（0..1）。 */
    private float fastBarProgress() {
        float max = maxScrollY();
        return max <= 0f ? 0f : FastScrollGeometry.clamp01(scrollY / max);
    }

    /** 只重绘右侧那一条，避免整页重绘（PDF 一页重绘是几十毫秒的事）。 */
    private void invalidateFastBar() {
        if (viewW <= 0) {
            invalidate();
            return;
        }
        invalidate((int) (viewW - dp(120)), 0, viewW, viewH);
    }

    /** 滚动时把滚动条点亮，静置一会儿再淡回「低调可见」。 */
    private void showFastBar() {
        if (!fastBarVisible()) return;
        if (fastBarDragging) {
            fastBarAlpha = 1f;
            invalidateFastBar();
            return;
        }
        removeCallbacks(fastBarFade);
        if (fastBarAlpha < 1f) {
            fastBarAlpha = 1f;
            invalidateFastBar();
        }
        postDelayed(fastBarFade, FAST_FADE_DELAY_MS);
    }

    private final Runnable fastBarFade = new Runnable() {
        @Override
        public void run() {
            if (fastBarDragging) return;
            if (fastBarAlpha <= FAST_IDLE_ALPHA + 0.01f) return;
            fastBarAlpha = Math.max(FAST_IDLE_ALPHA, fastBarAlpha - 0.15f);
            invalidateFastBar();
            if (fastBarAlpha > FAST_IDLE_ALPHA + 0.01f) {
                postDelayed(this, 45);
            }
        }
    };

    private void drawFastBar(Canvas canvas) {
        if (!fastBarVisible()) return;

        float trackTop = fastBarTrackTop();
        float trackH = fastBarTrackH();
        float thumbH = fastBarThumbH();
        float progress = fastBarProgress();
        float thumbTop = FastScrollGeometry.thumbTop(progress, trackTop, trackH, thumbH);
        String label = fastBarDragging
                ? FastScrollPainter.labelFor(fastBarLabel(progress), progress)
                : null;

        fastBarPainter.draw(canvas, viewW, viewH, trackTop, trackH, thumbTop, thumbH,
                density(), fastBarDragging, night, fastBarAlpha, label);
    }

    /** 手指 y → 直接跳到对应进度（滑块中心跟手）。 */
    private void dragFastBar(float y) {
        float thumbH = fastBarThumbH();
        float p = FastScrollGeometry.progressAt(y, fastBarTrackTop(), fastBarTrackH(), thumbH);
        scrollToY(maxScrollY() * p);
        invalidateFastBar();
    }

    // ------------------------------------------------------------ 绘制

    /** 屏幕坐标 → 内容坐标（与 onDraw 的 translate/scale 共用 ZoomGeometry）。 */
    private float contentXAt(float viewX) {
        return ZoomGeometry.contentX(viewX, viewW, contentWidthZ1(), zoom, scrollX);
    }

    private float contentYAt(float viewY) {
        return ZoomGeometry.contentY(viewY, zoom, scrollY);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(backgroundColor());
        if (viewW <= 0 || viewH <= 0) return;
        if (!contentReady()) {
            onDrawContent(canvas);
            return;
        }
        float z = zoom;
        float originX = ZoomGeometry.originX(viewW, contentWidthZ1(), z, scrollX);
        canvas.save();
        canvas.translate(originX, -scrollY);
        canvas.scale(z, z);
        onDrawContent(canvas);
        canvas.restore();
        drawFastBar(canvas);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX = clamp(scroller.getCurrX(), 0f, maxScrollX());
            scrollY = clamp(scroller.getCurrY(), 0f, maxScrollY());
            onScrollChanged();
            notifyProgress();
            invalidate();
        }
    }

    private void scrollByInternal(float dx, float dy) {
        scrollX = clamp(scrollX + dx, 0f, maxScrollX());
        scrollY = clamp(scrollY + dy, 0f, maxScrollY());
        onScrollChanged();
        notifyProgress();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // 右侧滚动条优先：从边缘按下即进入拖动，不再交给缩放手势
        if (fastBarVisible()) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN
                    && event.getX() >= viewW - dp(FAST_TOUCH_DP)) {
                fastBarDragging = true;
                scroller.forceFinished(true);
                removeCallbacks(fastBarFade);
                dragFastBar(event.getY());
                return true;
            }
            if (fastBarDragging) {
                if (action == MotionEvent.ACTION_MOVE) {
                    dragFastBar(event.getY());
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    fastBarDragging = false;
                    showFastBar();
                    invalidateFastBar();
                    return true;
                }
                return true;
            }
        }
        scaleDetector.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent e) {
            scroller.forceFinished(true);
            return true;
        }

        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            scrollByInternal(dx, dy);
            return true;
        }

        @Override
        public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            // GestureDetector 给的是「手指速度」（上滑为负），Scroller 用的是「滚动位移速度」
            // （向下滚动为正），符号相反，必须取反。这是 v1.0 回弹 bug 的根因。
            scroller.fling((int) scrollX, (int) scrollY, (int) -vx, (int) -vy,
                    0, (int) maxScrollX(), 0, (int) maxScrollY());
            invalidate();
            return true;
        }

        @Override
        public boolean onDoubleTap(MotionEvent e) {
            if (zoomLocked) return true;
            setZoom(zoom > 1.2f ? 1f : DOUBLE_TAP_ZOOM, e.getX(), e.getY());
            return true;
        }

        @Override
        public boolean onSingleTapUp(MotionEvent e) {
            float cx = contentXAt(e.getX());
            float cy = contentYAt(e.getY());
            if (onContentTap(cx, cy)) return true;
            if (listener != null) listener.onTap();
            return true;
        }

        @Override
        public void onLongPress(MotionEvent e) {
            float cx = contentXAt(e.getX());
            float cy = contentYAt(e.getY());
            onContentLongPress(cx, cy);
        }
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(ScaleGestureDetector d) {
            return true;
        }

        @Override
        public boolean onScale(ScaleGestureDetector d) {
            if (zoomLocked) return true;
            float oldZoom = zoom;
            float newZoom = clamp(oldZoom * d.getScaleFactor(), MIN_ZOOM, MAX_ZOOM);
            if (newZoom != oldZoom) {
                float focusX = d.getFocusX();
                float focusY = d.getFocusY();
                float cY = contentYAt(focusY);
                float cX = contentXAt(focusX);
                zoom = newZoom;
                scrollY = cY * zoom - focusY;
                scrollX = ZoomGeometry.scrollXKeepingFocus(cX, zoom, focusX);
                clampScroll();
                onScaleChanged();
                notifyProgress();
                invalidate();
            }
            return true;
        }

        @Override
        public void onScaleEnd(ScaleGestureDetector d) {
            // 不做档位吸附：松手后保持当前缩放
            onScaleChanged();
            notifyZoomSettled();
            notifyProgress();
            invalidate();
        }
    }
}
