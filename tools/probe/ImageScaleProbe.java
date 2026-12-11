package com.QingYue.viewer.probe;

import com.QingYue.viewer.ImageScale;

/**
 * ImageScale 的纯逻辑探针：docx / pptx 图片解码倍数。
 *
 * 这个函数的错误代价很直接：
 *   · 采样不足 → 大图按原尺寸解码，打开文档就 OOM；
 *   · 采样过头 → 图糊成马赛克，或者算成 0 导致 BitmapFactory 抛异常。
 * 所以这里既查具体数字，也查两条通用性质。
 */
public final class ImageScaleProbe {

    private static int failed;

    public static void main(String[] args) {
        // 1. 常见照片：4000×3000 显示在 800px 宽的页面上 → 4 倍采样（1000×750）
        check("4000x3000 want 800", 4000, 3000, 800, 4);
        // 2. 小图不放大
        check("100x100 want 800", 100, 100, 800, 1);
        // 3. 尺寸未知（decodeBounds 失败）→ 原样解码，交给 BitmapFactory 自己兜底
        check("unknown size", 0, 0, 800, 1);
        // 4. 显示尺寸为 0（extent 缺失的极端情况）→ 不采样
        check("want 0", 2000, 2000, 0, 1);
        // 5. 刚好在边界上：1600 不大于 800×2，不再往上翻倍
        check("1600 exactly 2x", 1600, 1600, 800, 1);
        check("1601 just over 2x", 1601, 1601, 800, 2);
        // 6. 竖图按长边算：6000/4=1500，落在 (1000, 2000]
        check("portrait 1000x6000 want 1000", 1000, 6000, 1000, 4);
        // 7. 极端大数不溢出（旧写法 maxDim/sample 不会溢出，但倍增判断用 int 乘法会）
        int huge = ImageScale.sampleFor(Integer.MAX_VALUE, Integer.MAX_VALUE, 1000);
        expect("MAX_VALUE sample>0", huge > 0);
        expect("MAX_VALUE covers max dim",
                Integer.MAX_VALUE <= (long) huge * 1000 * 2);
        // 8. 一拍即合：want 比图大很多，永远 1
        check("tiny want 1", 4000, 4000, 100000, 1);

        // 通用性质：解码后的长边必须落在 (want, 2*want]，且不能比上一档更松
        int[] sizes = {1, 2, 3, 100, 511, 512, 1000, 1920, 2048, 4000, 8000, 12000};
        int[] wants = {0, 1, 64, 320, 512, 800, 1080, 1440, 2000, 4000};
        int n = 0;
        for (int s : sizes) {
            for (int w : wants) {
                int sample = ImageScale.sampleFor(s, s / 2 + 1, w);
                long decoded = s / (long) sample;
                if (w <= 0) {
                    expect("w<=0 sample=1 for " + s, sample == 1);
                } else if (sample > 1) {
                    expect("s=" + s + " w=" + w + " upper bound", decoded <= (long) w * 2);
                    expect("s=" + s + " w=" + w + " lower bound",
                            (long) (sample / 2) * w * 2 < s);
                } else if (s <= (long) w * 2) {
                    expect("s=" + s + " w=" + w + " no sample needed", sample == 1);
                }
                n++;
            }
        }
        System.out.println("  组合检查 " + n + " 组");

        if (failed > 0) {
            System.out.println("IMAGE_SCALE_RESULT=FAIL failures=" + failed);
            System.exit(1);
        }
        System.out.println("IMAGE_SCALE_RESULT=OK");
    }

    private static void check(String name, int w, int h, int want, int expected) {
        int actual = ImageScale.sampleFor(w, h, want);
        boolean ok = actual == expected;
        if (!ok) failed++;
        System.out.println((ok ? "  ok   " : "  FAIL ") + name
                + " 期望 " + expected + " 实际 " + actual);
    }

    private static void expect(String name, boolean ok) {
        if (!ok) {
            failed++;
            System.out.println("  FAIL " + name);
        }
    }
}
