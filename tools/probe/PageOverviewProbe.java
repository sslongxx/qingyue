package com.QingYue.viewer.probe;

import com.QingYue.viewer.PageOverviewGeometry;

/**
 * 「页面总览」网格几何的回归：列数、格子尺寸、滚动范围、命中判定、可见范围。
 *
 * 全是纯算术，不需要真机（这台机器上实例化 View 的探针跑不了，见 NOTES 坑 39）。
 * 要验的是最容易错的两件事：**点到的和跳到的是不是同一页**、**滚到底有没有露出最后一页**。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.PageOverviewProbe
 */
public final class PageOverviewProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    public static void main(String[] args) {
        final float d = 3f;                      // 密度 3（1080px 宽的常见手机）
        final float aspect = 841f / 595f;
        final int pages = 115;

        // 和 PageOverviewView 里构造时用的参数一致
        PageOverviewGeometry g = new PageOverviewGeometry(
                1080, 1920, 56 * d, 16 * d, 12 * d, 24 * d, 12 * d, 16 * d, 22 * d,
                aspect, 100 * d);

        System.out.println("== 尺寸 ==");
        check("1080px 宽排 3 列", g.columns == 3, "columns=" + g.columns);
        check("格子宽度按列数与间距算对",
                near(g.cellW, (1080 - 2 * 48 - 2 * 36) / 3f, 0.01f), "cellW=" + g.cellW);
        check("格子高度 = 宽 × 页面比例", near(g.cellH, g.cellW * aspect, 0.01f), "cellH=" + g.cellH);

        // 平板：更宽 → 更多列，但不超过 5
        PageOverviewGeometry tablet = new PageOverviewGeometry(
                1600, 2560, 56 * 3, 16 * 3, 12 * 3, 24 * 3, 12 * 3, 16 * 3, 22 * 3,
                aspect, 100 * 3);
        check("1600px 宽排更多列（≤5）", tablet.columns > 3 && tablet.columns <= 5,
                "columns=" + tablet.columns);
        check("列数不会超过 5", PageOverviewGeometry.columnsFor(4000f, 36f, 100f) == 5,
                "columns=" + PageOverviewGeometry.columnsFor(4000f, 36f, 100f));

        System.out.println();
        System.out.println("== 滚动 ==");
        check("3 页的文档不需要滚动", g.maxScroll(3) == 0f, "maxScroll=" + g.maxScroll(3));
        check("115 页的文档需要滚动", g.maxScroll(pages) > 0f, "maxScroll=" + (int) g.maxScroll(pages));
        check("滚动量被夹在 [0, max]",
                g.clampScroll(-100f, pages) == 0f
                        && near(g.clampScroll(1e9f, pages), g.maxScroll(pages), 0.01f), null);

        System.out.println();
        System.out.println("== 命中判定 ==");
        // 第 1 页格子中心（滚动为 0）
        float cx0 = g.cellLeft(0) + g.cellW / 2f;
        float cy0 = g.cellTop(0) + g.headerH - 0f + g.cellH / 2f;
        check("点第 1 页格子中心 → 第 1 页", g.indexAt(cx0, cy0, 0f, pages) == 0,
                "hit=" + g.indexAt(cx0, cy0, 0f, pages));

        float cx1 = g.cellLeft(1) + g.cellW / 2f;
        check("点同一行第 2 格 → 第 2 页", g.indexAt(cx1, cy0, 0f, pages) == 1,
                "hit=" + g.indexAt(cx1, cy0, 0f, pages));

        check("点标题栏不命中任何页", g.indexAt(cx0, g.headerH / 2f, 0f, pages) == -1, null);
        check("点列间空隙不命中", g.indexAt(g.cellLeft(0) + g.cellW + g.gapX / 2f, cy0, 0f, pages) == -1, null);
        check("点页码那一行也算命中",
                g.indexAt(cx0, g.cellTop(0) + g.headerH + g.cellH + g.labelH / 2f, 0f, pages) == 0, null);

        System.out.println();
        System.out.println("== 滚动后命中还是同一页 ==");
        boolean scrollHitOk = true;
        for (int p : new int[]{0, 1, 2, 40, 60, 114}) {
            float scroll = g.clampScroll(g.cellTop(p) - 200f, pages);
            float x = g.cellLeft(p) + g.cellW / 2f;
            float y = g.cellTop(p) - scroll + g.headerH + g.cellH / 2f;
            int hit = g.indexAt(x, y, scroll, pages);
            if (hit != p) {
                scrollHitOk = false;
                System.out.println("        第 " + p + " 页滚到 scroll=" + (int) scroll + " 后点到的是 " + hit);
            }
        }
        check("滚动到任意位置后，点格子中心仍是那一页", scrollHitOk, null);

        System.out.println();
        System.out.println("== 可见范围 ==");
        int first0 = g.firstVisibleIndex(0f, pages);
        int last0 = g.lastVisibleIndex(0f, pages);
        check("顶部时从第 1 页开始", first0 == 0, "first=" + first0);
        check("顶部时至少能看到一行", last0 >= g.columns - 1, "last=" + last0);
        float maxScroll = g.maxScroll(pages);
        check("滚到底时最后一页在可见范围内",
                g.lastVisibleIndex(maxScroll, pages) == pages - 1,
                "last=" + g.lastVisibleIndex(maxScroll, pages));

        System.out.println();
        System.out.println("== 定位到当前页 ==");
        check("第 1 页不滚动", near(g.scrollForIndex(0, pages), 0f, 0.01f), null);
        check("最后一页滚到底",
                near(g.scrollForIndex(pages - 1, pages), g.maxScroll(pages), 0.01f), null);
        boolean visibleAfterJump = true;
        for (int p = 0; p < pages; p++) {
            float s = g.scrollForIndex(p, pages);
            if (p < g.firstVisibleIndex(s, pages) || p > g.lastVisibleIndex(s, pages)) {
                visibleAfterJump = false;
                System.out.println("        定位到第 " + (p + 1) + " 页后它却不在可见范围里");
                break;
            }
        }
        check("定位到任意一页后，它一定在屏幕上", visibleAfterJump, null);

        System.out.println();
        if (failed == 0) {
            System.out.println("PAGE_OVERVIEW_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("PAGE_OVERVIEW_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
