package com.sslongxxpdf.viewer;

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

    protected static final float MIN_ZOOM = 0.5f;
    protected static final float MAX_ZOOM = 4f;
    protected static final float DOUBLE_TAP_ZOOM = 2.5f;

    protected float zoom = 1f;
    protected float scrollX;
    protected float scrollY;
    protected int viewW;
    protected int viewH;
    protected boolean night;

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
        return night ? 0xFF121212 : 0xFFFFFFFF;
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

    /** 直接设定倍率（保持视口中心不动），供倍率滑块使用。 */
    public void setZoomLevel(float z) {
        setZoom(z, viewW / 2f, viewH / 2f);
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

    public float currentZoom() {
        return zoom;
    }

    /** 当前缩放下的内容总高度（px）：供外部显示进度或判断是否到底。 */
    public float totalContentHeight() {
        return contentHeightZ1() * zoom;
    }

    public void scrollToY(float y) {
        scrollY = clamp(y, 0f, maxScrollY());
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
        float cY = (scrollY + focusY) / oldZoom;
        float cX = (scrollX + focusX) / oldZoom;
        zoom = newZoom;
        scrollY = cY * zoom - focusY;
        scrollX = cX * zoom - focusX;
        clampScroll();
        onScaleChanged();
        onZoomSettled();
        if (zoomListener != null) zoomListener.onZoomSettled(zoom);
        notifyProgress();
        invalidate();
    }

    // ------------------------------------------------------------ 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(backgroundColor());
        if (viewW <= 0 || viewH <= 0) return;
        if (!contentReady()) {
            onDrawContent(canvas);
            return;
        }
        float z = zoom;
        float contentW = contentWidthZ1() * z;
        float originX = contentW <= viewW ? (viewW - contentW) / 2f : -scrollX;
        canvas.save();
        canvas.translate(originX, -scrollY);
        canvas.scale(z, z);
        onDrawContent(canvas);
        canvas.restore();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX = clamp(scroller.getCurrX(), 0f, maxScrollX());
            scrollY = clamp(scroller.getCurrY(), 0f, maxScrollY());
            notifyProgress();
            invalidate();
        }
    }

    private void scrollByInternal(float dx, float dy) {
        scrollX = clamp(scrollX + dx, 0f, maxScrollX());
        scrollY = clamp(scrollY + dy, 0f, maxScrollY());
        notifyProgress();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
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
            float cx = (scrollX + e.getX()) / zoom;
            float cy = (scrollY + e.getY()) / zoom;
            if (onContentTap(cx, cy)) return true;
            if (listener != null) listener.onTap();
            return true;
        }

        @Override
        public void onLongPress(MotionEvent e) {
            float cx = (scrollX + e.getX()) / zoom;
            float cy = (scrollY + e.getY()) / zoom;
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
                float cY = (scrollY + focusY) / oldZoom;
                float cX = (scrollX + focusX) / oldZoom;
                zoom = newZoom;
                scrollY = cY * zoom - focusY;
                scrollX = cX * zoom - focusX;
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
            onZoomSettled();
            if (zoomListener != null) zoomListener.onZoomSettled(zoom);
            notifyProgress();
            invalidate();
        }
    }
}
