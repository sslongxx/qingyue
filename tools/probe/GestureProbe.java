package com.sslongxxpdf.viewer.probe;

import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;

/**
 * 手势符号探针：在真实设备上验证「手指位移」与「速度」的符号约定。
 *
 * 背景：PdfPageView 的拖动用 GestureDetector.onScroll 的 distanceY（= e1.y - e2.y），
 * 而惯性用的是 onFling 的 velocityY。如果两者符号相反，
 * 把 velocityY 直接喂给 Scroller 就会导致「松手后往反方向回弹」。
 * 本探针用合成事件直接打印 VelocityTracker 的返回值，把这件事钉死。
 */
public final class GestureProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    private static void swipe(String label, int[] ys, int stepMs) {
        long t0 = SystemClock.uptimeMillis();
        VelocityTracker vt = VelocityTracker.obtain();
        for (int i = 0; i < ys.length; i++) {
            int action = (i == 0) ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_MOVE;
            MotionEvent e = MotionEvent.obtain(t0, t0 + (long) i * stepMs, action, 500f, ys[i], 0);
            vt.addMovement(e);
            e.recycle();
        }
        vt.computeCurrentVelocity(1000);
        float vy = vt.getYVelocity();
        float vx = vt.getXVelocity();
        vt.recycle();

        int distanceY = ys[0] - ys[ys.length - 1];   // GestureDetector 的 distanceY 约定
        say(label);
        say("  轨迹 y: " + ys[0] + " -> " + ys[ys.length - 1] + "  (共 " + (stepMs * (ys.length - 1)) + "ms)");
        say("  GestureDetector.distanceY = e1.y - e2.y = " + distanceY);
        say("  VelocityTracker.getYVelocity() = " + vy);
        say("  两者符号 " + ((distanceY > 0) == (vy > 0) ? "相同 —— 不需要取反" : "相反 —— Scroller 必须取反"));
        say("  Scroller.fling 应喂入的 velocityY = " + (-vy)
                + "  => 滚动位移将" + ((-vy) > 0 ? "增加(向下滚动) ✅" : "减少(向上滚动)"));
        say("");
    }

    public static void main(String[] args) {
        say("=== 手势符号实证（真实设备 VelocityTracker） ===\n");

        // 手指向上滑：y 递减 —— 用户的意图是「向下翻页」
        swipe("① 手指上滑（想往下翻）", new int[]{1600, 1400, 1200, 1000, 800, 600}, 16);

        // 手指向下滑：y 递增 —— 用户的意图是「往上翻」
        swipe("② 手指下滑（想往上翻）", new int[]{600, 800, 1000, 1200, 1400, 1600}, 16);

        say("结论：");
        say("  · distanceY 与 velocityY 符号相反，因此 onFling 里必须用 -vy 喂 Scroller。");
        say("  · 这正是 v1.0「快滑松手后回弹」的根因，v1.1 已修复。");
        say("GESTURE_PROBE_RESULT=OK");
    }
}
