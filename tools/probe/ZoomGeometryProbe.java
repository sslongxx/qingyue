package com.QingYue.viewer.probe;

import com.QingYue.viewer.ZoomGeometry;

/**
 * 缩放坐标换算回归（v2.11.8）。
 *
 * <p>钉住缩小状态下的水平居中：旧实现不管内容是否居中，都用
 * {@code (scrollX + x) / zoom} 反算，导致 50% 时屏幕中心的页面点被算成内容最右端
 * （PDF 内部链接点不中），捏合/双击从 50% 放大到 250% 时视野会横向跳约半屏。</p>
 *
 * <p>纯浮点，不依赖 Android，可直接跑：{@code bash tools/bench/run_pure.sh}。</p>
 */
public final class ZoomGeometryProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.001f;
    }

    public static void main(String[] args) {
        // 当前所有阅读视图的 contentWidthZ1 都等于 viewW；以 1080 宽为例。
        check("50% 居中：屏幕中心 → 内容中心 540（不是 1080）",
                near(ZoomGeometry.contentX(540f, 1080f, 1080f, 0.5f, 0f), 540f),
                "got=" + ZoomGeometry.contentX(540f, 1080f, 1080f, 0.5f, 0f));
        check("50% 居中：屏幕左侧 300 → 内容 60",
                near(ZoomGeometry.contentX(300f, 1080f, 1080f, 0.5f, 0f), 60f), null);
        check("50% 居中：屏幕右侧 780 → 内容 1020",
                near(ZoomGeometry.contentX(780f, 1080f, 1080f, 0.5f, 0f), 1020f), null);
        check("25% 居中：屏幕中心仍是内容中心 540",
                near(ZoomGeometry.contentX(540f, 1080f, 1080f, 0.25f, 0f), 540f), null);

        check("200%：内容比视口宽，按 scrollX 平移",
                near(ZoomGeometry.contentX(240f, 1080f, 1080f, 2f, 300f), 270f), null);
        check("100%：无偏移",
                near(ZoomGeometry.contentX(123f, 1080f, 1080f, 1f, 0f), 123f), null);
        check("内容恰好占满视口时不居中",
                near(ZoomGeometry.originX(1080f, 1080f, 1f, 0f), 0f), null);
        check("窄内容居中 originX = (视口-内容)/2",
                near(ZoomGeometry.originX(1080f, 1080f, 0.5f, 0f), 270f), null);
        check("宽内容 originX = -scrollX",
                near(ZoomGeometry.originX(1080f, 1080f, 2f, 300f), -300f), null);
        check("内容宽 600、视口 1080 时也居中",
                near(ZoomGeometry.contentX(540f, 1080f, 600f, 1f, 0f), 300f), null);

        // PDF 页面宽 = 1080 - 2*16 = 1048，链接矩形按 (contentX-pad)/pageWidth 归一化。
        float cx = ZoomGeometry.contentX(540f, 1080f, 1080f, 0.5f, 0f);
        float nx = (cx - 16f) / 1048f;
        check("50% 时点页面中心，链接归一化 x=0.5（旧实现为 1.015）",
                near(nx, 0.5f), "nx=" + nx);

        float centerContentX = ZoomGeometry.contentX(540f, 1080f, 1080f, 0.5f, 0f);
        float sx = ZoomGeometry.scrollXKeepingFocus(centerContentX, 2.5f, 540f);
        check("50% → 250% 保持中心：scrollX=810（旧实现 clamp 到 1620）",
                near(sx, 810f), "scrollX=" + sx);
        float smallX = ZoomGeometry.contentX(540f, 1080f, 1080f, 0.25f, 0f);
        float sx2 = ZoomGeometry.scrollXKeepingFocus(smallX, 4f, 540f);
        check("25% → 400% 保持中心：scrollX=1620",
                near(sx2, 1620f), "scrollX=" + sx2);

        check("垂直坐标只加 scrollY，不居中",
                near(ZoomGeometry.contentY(700f, 2f, 300f), 500f), null);

        System.out.println();
        if (failed == 0) {
            System.out.println("ZOOM_GEOMETRY_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("ZOOM_GEOMETRY_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
