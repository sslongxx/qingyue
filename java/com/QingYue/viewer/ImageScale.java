package com.QingYue.viewer;

/**
 * 内嵌图片的解码下采样倍数。
 *
 * 为什么单独成类：docx / pptx 里的图片按「显示尺寸」解码，而不是按原始尺寸。
 * 一张 4000×3000 的照片在手机上只占几百像素宽，原样解码要 48 MB，
 * 采样后只要 3 MB —— 这是大文档内存峰值最常见的来源。
 *
 * 规则：解码后的最大边落在 (wantPx, 2×wantPx] 之间。
 * 不取更小的倍数，是因为位图还要支持放大一点（滤镜平滑比糊成马赛克好）。
 */
public final class ImageScale {

    private ImageScale() {
    }

    /**
     * @param srcW   原图宽（像素，未知传 0）
     * @param srcH   原图高
     * @param wantPx 期望的解码最大边（屏幕上的显示尺寸）
     * @return inSampleSize 用的 2 的幂；图片很小或尺寸未知时返回 1
     */
    public static int sampleFor(int srcW, int srcH, int wantPx) {
        int maxDim = Math.max(srcW, srcH);
        if (maxDim <= 0 || wantPx <= 0) return 1;
        int sample = 1;
        // 用 long 比较，避免超大图 / 超大 wantPx 时乘法溢出成负数而少采样
        while (maxDim > (long) sample * wantPx * 2) {
            sample *= 2;
        }
        return sample;
    }
}
