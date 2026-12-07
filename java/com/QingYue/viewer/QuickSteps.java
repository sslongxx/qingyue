package com.QingYue.viewer;

/**
 * 顶栏快捷条的档位表与档位换算（v2.8.2 从 ReaderActivity 抽出来）。
 *
 * 快捷条是一根 SeekBar，但 PDF 调的是倍率、TXT 调的是字号，两头都是「非均匀
 * 档位数组」：SeekBar 的进度是数组下标，显示的是数组里的值。这里只放数据
 * 和两条纯换算，不碰任何 View，所以能在 JVM 上直接钉住行为：
 *  - {@link #nearestIndex(float[], float)} 给定一个真实值，找最接近的档位下标
 *    （打开文档、双指缩放停下后要把滑块对到最近的档位）；
 *  - {@link #clampIndex(int, int)} 把外部进度夹到合法下标（SeekBar 回调里的
 *    progress 理论上不会越界，但这个值会被拿来当数组下标，夹一下不花钱）。
 */
public final class QuickSteps {

    /**
     * PDF 倍率档位（倍）。v2.6.4 起统一成 16%~400%，和双指捏合缩放的范围一致；
     * 抽出来时数值一个没动。
     */
    public static final float[] ZOOM = {
            0.16f, 0.25f, 0.4f, 0.6f, 0.8f, 1f, 1.3f, 1.6f, 2f, 2.5f, 3.2f, 4f
    };

    /** TXT 字号档位（sp）。 */
    public static final float[] FONT = {
            12f, 14f, 16f, 18f, 20f, 22f, 24f, 27f, 30f, 34f, 38f, 40f
    };

    private QuickSteps() {
    }

    /**
     * 在升序档位数组里找离 value 最近的下标；距离相等时取靠前的（更小的那档）。
     * 数组为空时返回 0 —— 调用方不会传空数组，这里只是不让它越界。
     */
    public static int nearestIndex(float[] steps, float value) {
        int best = 0;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < steps.length; i++) {
            float d = Math.abs(steps[i] - value);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** 把下标夹到 [0, size-1]；size<=0 时返回 0。 */
    public static int clampIndex(int i, int size) {
        if (size <= 0) return 0;
        return i < 0 ? 0 : (i >= size ? size - 1 : i);
    }
}
