package com.QingYue.viewer;

/**
 * 快速滚动条（右侧拖动条）的纯几何计算。
 *
 * 这里刻意**不 import 任何 android.* **：滑块位置/高度、触摸位置到进度的映射都是纯算术，
 * 放进单独一个类就能 headless 验证（见 tools/probe/FastScrollProbe），
 * 不必在手机上真机拖动才知道有没有算错。
 *
 * 约定：
 *   · progress 是 0..1 的阅读进度（scrollY / maxScrollY）
 *   · track   是轨道可用的竖直区间 [trackTop, trackTop + trackH]
 *   · thumb   是滑块矩形 [thumbTop, thumbTop + thumbH]
 *   · 拖动时让**滑块中心跟着手指**，所以两端刚好能拖到 0 和 1（如果按滑块顶部跟手，
 *     手指拖到轨道末端时进度永远差一截）。
 */
public final class FastScrollGeometry {

    private FastScrollGeometry() {
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    /**
     * 滑块高度：按「视口占内容的比例」缩放，并夹在 [minThumbH, trackH] 之间。
     * 内容远长于视口时也不会缩成一条看不见的线。
     */
    public static float thumbHeight(float viewH, float contentH, float trackH, float minThumbH) {
        if (trackH <= 0f) return 0f;
        if (contentH <= 0f || viewH <= 0f) return trackH;
        float minH = Math.min(minThumbH, trackH);
        float h = trackH * viewH / contentH;
        return Math.max(minH, Math.min(trackH, h));
    }

    /** 滑块顶部 y：进度 0 贴轨道顶，进度 1 贴轨道底。 */
    public static float thumbTop(float progress, float trackTop, float trackH, float thumbH) {
        float span = trackH - thumbH;
        if (span <= 0f) return trackTop;
        return trackTop + span * clamp01(progress);
    }

    /** 手指 y → 进度：滑块中心跟手，两端可精确到 0 / 1。 */
    public static float progressAt(float y, float trackTop, float trackH, float thumbH) {
        float span = trackH - thumbH;
        if (span <= 0f) return 0f;
        return clamp01((y - trackTop - thumbH / 2f) / span);
    }
}
