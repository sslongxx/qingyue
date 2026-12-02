package com.QingYue.viewer;

/**
 * 「页面总览」缩略图网格的纯几何：列数、格子尺寸、内容总高、命中判定、可见范围。
 *
 * 和 {@link FastScrollGeometry} 一样**不 import android.\***，所以能在 app_process 里
 * headless 验（见 tools/probe/PageOverviewProbe）—— 免得装到手机上才发现点错一页、
 * 或者滚到底少一格。
 *
 * 坐标系：
 *   · 视图坐标 (x, y)，原点左上；顶部 [0, headerH) 是标题栏，不参与滚动
 *   · 网格内容坐标 cy = (y - headerH) + scrollY
 *   · 每格 = 卡片(cellW × cellH) + 下方页码(labelH)；行高 rowH = cellH + labelH + gapY
 */
public final class PageOverviewGeometry {

    public final float width;
    public final float height;
    public final float headerH;
    public final float padH;
    public final float padTop;
    public final float padBottom;
    public final float gapX;
    public final float gapY;
    /** 页码那一段的保留高度（卡片下方）。 */
    public final float labelH;
    public final int columns;

    public final float cellW;
    public final float cellH;
    public final float rowH;

    /**
     * @param width     视图宽（px）
     * @param height    视图高（px）
     * @param aspect    页面「高/宽」；整本用同一个比例，网格才整齐
     * @param minCellPx 一格至少多宽（px）；用它反推列数，窄屏不会挤成 4 列
     */
    public PageOverviewGeometry(float width, float height, float headerH, float padH,
                                float padTop, float padBottom, float gapX, float gapY,
                                float labelH, float aspect, float minCellPx) {
        this.width = width;
        this.height = height;
        this.headerH = headerH;
        this.padH = padH;
        this.padTop = padTop;
        this.padBottom = padBottom;
        this.gapX = gapX;
        this.gapY = gapY;
        this.labelH = labelH;

        float usable = Math.max(1f, width - 2 * padH);
        this.columns = columnsFor(usable, gapX, minCellPx);
        this.cellW = Math.max(1f, (usable - (columns - 1) * gapX) / columns);
        this.cellH = Math.max(1f, cellW * (aspect > 0.05f ? aspect : 1.414f));
        this.rowH = cellH + labelH + gapY;
    }

    /** 可用宽度能放几列；夹在 [1, 5]，避免极端屏幕出现 6 列小图或 1 列巨图。 */
    public static int columnsFor(float usable, float gapX, float minCellPx) {
        if (minCellPx <= 0f) return 3;
        int c = (int) ((usable + gapX) / (minCellPx + gapX));
        if (c < 1) c = 1;
        if (c > 5) c = 5;
        return c;
    }

    private int rowCount(int pageCount) {
        return pageCount <= 0 ? 0 : (pageCount + columns - 1) / columns;
    }

    /** 网格内容总高（不含标题栏）。 */
    public float contentHeight(int pageCount) {
        int r = rowCount(pageCount);
        if (r <= 0) return padTop + padBottom;
        return padTop + r * rowH - gapY + padBottom;
    }

    /** 最大滚动量；0 表示一屏放得下。 */
    public float maxScroll(int pageCount) {
        float viewport = Math.max(0f, height - headerH);
        return Math.max(0f, contentHeight(pageCount) - viewport);
    }

    public float clampScroll(float scrollY, int pageCount) {
        if (scrollY < 0f) return 0f;
        float max = maxScroll(pageCount);
        return scrollY > max ? max : scrollY;
    }

    private float rowTop(int row) {
        return padTop + row * rowH;
    }

    /** 第 index 页卡片的左边（视图坐标，不随滚动变化）。 */
    public float cellLeft(int index) {
        int col = index % columns;
        return padH + col * (cellW + gapX);
    }

    /** 第 index 页卡片的顶边（**内容坐标**：屏幕上要再减 scrollY 加 headerH）。 */
    public float cellTop(int index) {
        return rowTop(index / columns);
    }

    /** 内容坐标 → 行号（可能为负或越界，调用方自己判断）。 */
    public int rowAtContentY(float cy) {
        if (rowH <= 0f) return 0;
        return (int) Math.floor((cy - padTop) / rowH);
    }

    /**
     * 点 (x, y) 命中第几页；-1 = 没命中。
     * 卡片和它下面的页码都算命中，手指不用非得戳在图中间。
     */
    public int indexAt(float x, float y, float scrollY, int pageCount) {
        if (pageCount <= 0 || x < 0f || x > width || y < headerH || y > height) return -1;
        float cy = (y - headerH) + scrollY;
        int row = rowAtContentY(cy);
        if (row < 0) return -1;
        float withinRow = cy - rowTop(row);
        if (withinRow < 0f || withinRow > cellH + labelH) return -1;
        int col = (int) Math.floor((x - padH) / (cellW + gapX));
        if (col < 0 || col >= columns) return -1;
        float withinCol = x - (padH + col * (cellW + gapX));
        if (withinCol > cellW) return -1;
        int index = row * columns + col;
        return index < pageCount ? index : -1;
    }

    /** 视口内第一页（含半格）。 */
    public int firstVisibleIndex(float scrollY, int pageCount) {
        if (pageCount <= 0) return -1;
        int row = rowAtContentY(scrollY);
        if (row < 0) row = 0;
        return Math.min(row * columns, pageCount - 1);
    }

    /** 视口内最后一页（含半格）。 */
    public int lastVisibleIndex(float scrollY, int pageCount) {
        if (pageCount <= 0) return -1;
        float viewport = Math.max(0f, height - headerH);
        int row = rowAtContentY(scrollY + viewport);
        if (row < 0) row = 0;
        return Math.min((row + 1) * columns - 1, pageCount - 1);
    }

    /** 打开总览时把「当前页」滚到中间附近。 */
    public float scrollForIndex(int index, int pageCount) {
        if (pageCount <= 0) return 0f;
        float viewport = Math.max(0f, height - headerH);
        float target = cellTop(index) - (viewport - rowH) / 2f;
        return clampScroll(target, pageCount);
    }
}
