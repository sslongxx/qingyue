package com.QingYue.viewer;

/**
 * 缩放视图的坐标换算（v2.11.8）。
 *
 * <p>内容比视口窄时，{@link ZoomScrollView#onDraw} 会把内容水平居中（originX &gt; 0）；
 * 内容比视口宽时才用 scrollX 平移（originX = -scrollX）。触摸点击和捏合/双击的焦点
 * 必须按同一套变换反算，否则低于 100% 的缩小状态下会出现：
 * 缩放时内容横向跳走、PDF 内部链接点不中。这里把变换单独抽成纯函数，
 * 让 {@code ZoomGeometryProbe} 能在普通 JVM 上钉住。</p>
 *
 * <p>不 import android.*，只做浮点运算。</p>
 */
public final class ZoomGeometry {

    private ZoomGeometry() {
    }

    /**
     * 内容在 view 坐标系里的水平原点，必须与 ZoomScrollView.onDraw 的 translate 完全一致。
     *
     * @param contentWidthZ1 zoom=1 时的内容宽度
     */
    public static float originX(float viewW, float contentWidthZ1, float zoom, float scrollX) {
        float contentW = contentWidthZ1 * zoom;
        return contentW <= viewW ? (viewW - contentW) / 2f : -scrollX;
    }

    /** 屏幕 x → 内容 x（zoom=1 坐标系）。参数必须是当前帧的数值。 */
    public static float contentX(float viewX, float viewW, float contentWidthZ1, float zoom,
                                 float scrollX) {
        float originX = originX(viewW, contentWidthZ1, zoom, scrollX);
        return (viewX - originX) / zoom;
    }

    /** 屏幕 y → 内容 y；垂直方向不做居中，只有 scrollY。 */
    public static float contentY(float viewY, float zoom, float scrollY) {
        return (viewY + scrollY) / zoom;
    }

    /** 缩放后要让焦点下的内容点保持不动，scrollX 应设成多少（调用方再 clamp）。 */
    public static float scrollXKeepingFocus(float contentX, float zoom, float focusX) {
        return contentX * zoom - focusX;
    }
}
