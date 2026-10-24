package com.sslongxxpdf.viewer;

import android.graphics.Bitmap;

/**
 * 夜间模式的像素级处理。
 *
 * 朴素做法（ColorMatrix 整页反色）会把**彩色内容反成负片**：照片、图表、
 * 印章、彩色标题全部变色，只有纯黑白文档才好看。
 *
 * 这里改成「智能反色」：逐像素判断色度（max-min），
 *   · 近似灰阶的像素（黑字、白底、灰线）→ 反色，于是变成白字黑底；
 *   · 有彩色的像素（照片、图表、彩色文字）→ 原样保留。
 * 这样黑白文档与彩色文档都能用同一档夜间模式。
 *
 * 逐行处理，避免为整页再分配一份 int[]（2000x2800 的整页数组要 22MB）。
 */
public final class NightFilter {

    /** 色度阈值：max-min 小于它就算"无彩色"。 */
    private static final int CHROMA_THRESHOLD = 30;

    private NightFilter() {
    }

    /** 就地做智能反色，返回处理耗时（毫秒），便于验证性能。 */
    public static long smartInvert(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return 0L;
        long t0 = System.currentTimeMillis();
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            boolean changed = false;
            for (int i = 0; i < w; i++) {
                int c = row[i];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int max = Math.max(r, Math.max(g, b));
                int min = Math.min(r, Math.min(g, b));
                if (max - min <= CHROMA_THRESHOLD) {
                    int n = (c & 0xFF000000) | ((255 - r) << 16) | ((255 - g) << 8) | (255 - b);
                    if (n != c) {
                        row[i] = n;
                        changed = true;
                    }
                }
            }
            if (changed) bmp.setPixels(row, 0, w, 0, y, w, 1);
        }
        return System.currentTimeMillis() - t0;
    }
}
