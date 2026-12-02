package com.QingYue.viewer.probe;

import com.QingYue.viewer.FastScrollGeometry;

/**
 * 右侧快速滚动条的**几何**回归：不需要真实 View，也不需要真机拖动。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.FastScrollProbe
 *
 * 验的是「滑块位置 / 高度 / 手指位置→进度」这几条纯算术，也就是拖动条最容易写错的地方：
 * 两端能不能拖到 0 和 1、滑块会不会缩没、往返映射是不是自洽。
 * 手势、绘制、性能仍然只能真机看（见 NOTES 坑 39）。
 */
public final class FastScrollProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    public static void main(String[] args) {
        final float trackTop = 8f;
        final float trackH = 1000f;
        final float viewH = 1000f;
        final float minThumb = 40f;

        System.out.println("== 滑块高度 ==");
        // 内容 = 视口：滑块占满整条轨道（这种时候其实不会画，但公式不能除零）
        check("内容与视口等高时滑块=轨道",
                near(FastScrollGeometry.thumbHeight(viewH, viewH, trackH, minThumb), trackH, 0.01f), null);
        // 内容 10 倍：100px，高于下限
        check("内容 10 倍视口时滑块=100",
                near(FastScrollGeometry.thumbHeight(viewH, viewH * 10f, trackH, minThumb), 100f, 0.01f), null);
        // 内容 1000 倍：算出 1px，必须被下限顶住
        check("超长内容时滑块不小于下限",
                near(FastScrollGeometry.thumbHeight(viewH, viewH * 1000f, trackH, minThumb), minThumb, 0.01f), null);
        check("下限大于轨道时也不越界",
                near(FastScrollGeometry.thumbHeight(viewH, viewH * 10f, trackH, 5000f), trackH, 0.01f), null);

        System.out.println("== 滑块位置 ==");
        float thumbH = 100f;
        check("进度 0 贴顶",
                near(FastScrollGeometry.thumbTop(0f, trackTop, trackH, thumbH), trackTop, 0.01f), null);
        check("进度 1 贴底",
                near(FastScrollGeometry.thumbTop(1f, trackTop, trackH, thumbH), trackTop + trackH - thumbH, 0.01f), null);
        check("进度 0.5 居中",
                near(FastScrollGeometry.thumbTop(0.5f, trackTop, trackH, thumbH),
                        trackTop + (trackH - thumbH) / 2f, 0.01f), null);
        check("进度越界被夹住（-1 / 2）",
                near(FastScrollGeometry.thumbTop(-1f, trackTop, trackH, thumbH), trackTop, 0.01f)
                        && near(FastScrollGeometry.thumbTop(2f, trackTop, trackH, thumbH),
                        trackTop + trackH - thumbH, 0.01f), null);

        System.out.println("== 手指位置 → 进度（滑块中心跟手）==");
        check("手指在滑块中心（进度 0）时仍是 0",
                near(FastScrollGeometry.progressAt(trackTop + thumbH / 2f, trackTop, trackH, thumbH), 0f, 0.001f), null);
        check("手指拖到轨道顶端 → 0",
                near(FastScrollGeometry.progressAt(trackTop, trackTop, trackH, thumbH), 0f, 0.001f), null);
        check("手指拖到轨道底端 → 1",
                near(FastScrollGeometry.progressAt(trackTop + trackH, trackTop, trackH, thumbH), 1f, 0.001f), null);
        check("手指拖出轨道外被夹住",
                near(FastScrollGeometry.progressAt(-500f, trackTop, trackH, thumbH), 0f, 0.001f)
                        && near(FastScrollGeometry.progressAt(5000f, trackTop, trackH, thumbH), 1f, 0.001f), null);

        System.out.println("== 往返自洽 ==");
        boolean roundTrip = true;
        for (int i = 0; i <= 10; i++) {
            float p = i / 10f;
            float top = FastScrollGeometry.thumbTop(p, trackTop, trackH, thumbH);
            float back = FastScrollGeometry.progressAt(top + thumbH / 2f, trackTop, trackH, thumbH);
            if (!near(back, p, 0.001f)) {
                roundTrip = false;
                System.out.println("        进度 " + p + " 往返后变成 " + back);
            }
        }
        check("进度 → 滑块 → 手指 十等分往返一致", roundTrip, null);

        System.out.println("== 退化情况 ==");
        check("轨道高度为 0 不除零",
                FastScrollGeometry.thumbHeight(viewH, viewH * 10f, 0f, minThumb) == 0f, null);
        check("滑块占满轨道时进度取 0",
                near(FastScrollGeometry.progressAt(500f, trackTop, trackH, trackH), 0f, 0.001f), null);
        check("内容高度为 0 不除零",
                FastScrollGeometry.thumbHeight(viewH, 0f, trackH, minThumb) == trackH, null);

        System.out.println();
        if (failed == 0) {
            System.out.println("FAST_SCROLL_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("FAST_SCROLL_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
