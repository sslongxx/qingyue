package com.QingYue.viewer.probe;

import com.QingYue.viewer.RenderWindow;

/**
 * 「拖动滚动条会不会把渲染队列撑爆」的策略回归（v2.3.1）。
 *
 * 场景复刻：115 页的扫描 PDF，单页渲染实测 286 ms（见 PdfRenderCostProbe）。
 * 旧实现是单线程 FIFO：拖动时每帧投一个任务，滑过的每一页都要老老实实渲染一遍，
 * 落点那页排在最后 —— 60 页积压就是 17 秒。新实现排到任务时再看一眼视口，
 * 早滑过去的直接丢。这个探针就是验「丢得对不对、该留的是不是留住了」。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.RenderWindowProbe
 */
public final class RenderWindowProbe {

    private static final int PAGE_MS = 286;   // 实测：1080 宽扫描页渲染 + 夜间反色
    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        System.out.println("== 判定本身 ==");
        check("可见范围内放行", RenderWindow.accepts(10, 10, 10, RenderWindow.AHEAD), null);
        check("前 AHEAD 页放行（轻微回滚不用重排）",
                RenderWindow.accepts(9, 10, 10, RenderWindow.AHEAD), null);
        check("后 AHEAD 页放行", RenderWindow.accepts(11, 10, 10, RenderWindow.AHEAD), null);
        check("再远一页就丢弃", !RenderWindow.accepts(12, 10, 10, RenderWindow.AHEAD), null);
        check("远远滑过去的一定丢弃", !RenderWindow.accepts(3, 100, 101, RenderWindow.AHEAD), null);
        check("还不知道视口（-1）时保守放行", RenderWindow.accepts(77, -1, -1, RenderWindow.AHEAD), null);

        System.out.println();
        System.out.println("== 模拟：按住滚动条从第 1 页滑到第 115 页（共 115 页，约 2 秒的快拖）==");
        // 快拖时每帧跨一页左右：每次 onDraw 都会为当时可见的那页投一个任务，
        // 单线程队列就开始按顺序渲染 —— 这就是积压的来源。
        final int pages = 115;
        int acceptedOld = 0;
        int acceptedNew = 0;
        for (int view = 0; view < pages; view++) {
            acceptedOld++;                                                 // 旧实现：排到就渲染
            if (RenderWindow.accepts(view, pages - 1, pages - 1, RenderWindow.AHEAD)) {
                acceptedNew++;                                             // 新实现：只有落点附近值得渲染
            }
        }
        System.out.println("  投出任务 " + pages + " 个，落点第 " + pages + " 页");
        System.out.println("  旧实现要渲染 " + acceptedOld + " 页 ≈ " + (acceptedOld * PAGE_MS / 1000.0) + " 秒");
        System.out.println("  新实现要渲染 " + acceptedNew + " 页 ≈ " + (acceptedNew * PAGE_MS / 1000.0) + " 秒");
        check("落点那一页一定被放行",
                RenderWindow.accepts(pages - 1, pages - 1, pages - 1, RenderWindow.AHEAD), null);
        check("新实现只剩落点页附近的要渲染（≤2）", acceptedNew <= 2, "acceptedNew=" + acceptedNew);
        check("旧实现确实会积压（>10 秒，对得上用户报的现象）",
                acceptedOld * PAGE_MS > 10000, "约 " + (acceptedOld * PAGE_MS / 1000) + " 秒");
        check("新实现把等待压到 1 秒以内",
                acceptedNew * PAGE_MS < 1000, "约 " + (acceptedNew * PAGE_MS) + " ms");

        System.out.println();
        System.out.println("== 模拟：正常慢速阅读（每页都停一会儿）==");
        boolean allKept = true;
        for (int view = 0; view < 10; view++) {
            if (!RenderWindow.accepts(view, view, view, RenderWindow.AHEAD)) allKept = false;
        }
        check("逐页正常滚动时，每一页都照常渲染", allKept, null);

        System.out.println();
        if (failed == 0) {
            System.out.println("RENDER_WINDOW_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("RENDER_WINDOW_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
