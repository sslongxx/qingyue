package com.QingYue.viewer.probe;

import com.QingYue.viewer.QuickSteps;

/**
 * 快捷条档位换算的回归（v2.8.2）。
 *
 * 档位表从 ReaderActivity 抽到 QuickSteps 时，要保证数值和换算一个没变：
 *  - 倍率档位必须是 v2.6.4 定下的 16%~400%，12 档；
 *  - 字号档位 12~40 sp，12 档；
 *  - nearestIndex 对精确命中、区间内、区间外三种取值都要对；
 *  - clampIndex 对负数和越界要夹住。
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.QuickStepsProbe
 *       （纯 Java，可直接 javac + java 在 JVM 上跑）
 */
public final class QuickStepsProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static void checkIdx(String name, float[] steps, float value, int expect) {
        int actual = QuickSteps.nearestIndex(steps, value);
        check(name + " (" + value + " → 档位 " + expect + ")", actual == expect, "actual=" + actual);
    }

    public static void main(String[] args) {
        // 档位表本身：长度和首尾值钉死，防止哪天手滑改掉范围
        check("倍率档位 12 档", QuickSteps.ZOOM.length == 12, "len=" + QuickSteps.ZOOM.length);
        check("倍率最小 16%", QuickSteps.ZOOM[0] == 0.16f, String.valueOf(QuickSteps.ZOOM[0]));
        check("倍率最大 400%", QuickSteps.ZOOM[QuickSteps.ZOOM.length - 1] == 4f,
                String.valueOf(QuickSteps.ZOOM[QuickSteps.ZOOM.length - 1]));
        check("倍率档位递增", isAscending(QuickSteps.ZOOM), null);
        check("字号档位 12 档", QuickSteps.FONT.length == 12, "len=" + QuickSteps.FONT.length);
        check("字号最小 12sp", QuickSteps.FONT[0] == 12f, String.valueOf(QuickSteps.FONT[0]));
        check("字号最大 40sp", QuickSteps.FONT[QuickSteps.FONT.length - 1] == 40f,
                String.valueOf(QuickSteps.FONT[QuickSteps.FONT.length - 1]));
        check("字号档位递增", isAscending(QuickSteps.FONT), null);

        // nearestIndex：精确命中
        checkIdx("倍率精确命中 1.0", QuickSteps.ZOOM, 1f, 5);
        checkIdx("倍率精确命中 4.0", QuickSteps.ZOOM, 4f, 11);
        checkIdx("字号精确命中 16sp", QuickSteps.FONT, 16f, 2);
        // 区间内：取更近的一档（刻意避开正中间，浮点舍入会让"正中间"不稳定）
        checkIdx("倍率 0.72 → 0.8 档", QuickSteps.ZOOM, 0.72f, 4);
        checkIdx("倍率 0.85 → 0.8 档", QuickSteps.ZOOM, 0.85f, 4);
        checkIdx("倍率 0.2 → 0.16 档", QuickSteps.ZOOM, 0.2f, 0);
        checkIdx("字号 21sp → 20 档（与 22 等距取靠前）", QuickSteps.FONT, 21f, 4);
        checkIdx("字号 23.5sp → 24 档", QuickSteps.FONT, 23.5f, 6);
        // 区间外：夹到首尾
        checkIdx("倍率 0.01（低于最小）→ 第 0 档", QuickSteps.ZOOM, 0.01f, 0);
        checkIdx("倍率 100（高于最大）→ 最后一档", QuickSteps.ZOOM, 100f, 11);
        checkIdx("字号 0 → 第 0 档", QuickSteps.FONT, 0f, 0);
        checkIdx("字号 999 → 最后一档", QuickSteps.FONT, 999f, 11);
        // 空数组不越界
        check("空数组返回 0", QuickSteps.nearestIndex(new float[0], 3f) == 0, null);

        // clampIndex
        check("clamp(-5, 12) → 0", QuickSteps.clampIndex(-5, 12) == 0, null);
        check("clamp(5, 12) → 5", QuickSteps.clampIndex(5, 12) == 5, null);
        check("clamp(11, 12) → 11", QuickSteps.clampIndex(11, 12) == 11, null);
        check("clamp(12, 12) → 11", QuickSteps.clampIndex(12, 12) == 11, null);
        check("clamp(3, 0) → 0（size<=0 不返回负数）", QuickSteps.clampIndex(3, 0) == 0, null);

        System.out.println();
        if (failed == 0) {
            System.out.println("QUICK_STEPS_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("QUICK_STEPS_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }

    private static boolean isAscending(float[] a) {
        for (int i = 1; i < a.length; i++) {
            if (a[i] <= a[i - 1]) return false;
        }
        return true;
    }
}
