package com.QingYue.viewer;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * 右侧快速滚动条的**绘制**：轨道 + 滑块 + 拖动气泡。
 *
 * 刻意不持有 View / 不看 View 状态：调用方把已经算好的几何传进来。
 * 这样 `tools/probe/FastScrollPaintProbe` 可以在 app_process 里直接拿一张 Bitmap
 * 当画布把它画出来看——这台机器上实例化 View 的探针跑不了（见 NOTES 坑 39），
 * 否则滚动条长什么样就只能靠猜。
 *
 * 颜色约定：气泡始终是深底白字（日间夜间都成立），轨道/滑块按 night 换黑白并乘全局 alpha。
 */
public final class FastScrollPainter {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public FastScrollPainter() {
        textPaint.setTypeface(Typeface.DEFAULT);
    }

    /** 探针在 app_process 里没有默认字体，需要用字体文件覆盖（生产环境不用调）。 */
    public void setTypeface(Typeface tf) {
        if (tf != null) textPaint.setTypeface(tf);
    }

    /** 气泡里没有文字时用的兜底文案。 */
    public static String labelFor(String label, float progress) {
        if (label != null && label.length() > 0) return label;
        return Math.round(progress * 100) + "%";
    }

    /**
     * @param viewW/viewH  控件尺寸
     * @param trackTop/trackH 轨道区间
     * @param thumbTop/thumbH 滑块位置
     * @param density      dp → px
     * @param dragging     是否正在拖动（决定加粗与是否画气泡）
     * @param night        夜间配色
     * @param alpha        0..1 整体不透明度
     */
    public void draw(Canvas canvas, float viewW, float viewH,
                     float trackTop, float trackH, float thumbTop, float thumbH,
                     float density, boolean dragging, boolean night, float alpha, String label) {
        if (trackH <= 0f || thumbH <= 0f) return;

        // 轨道 5dp、滑块 8dp（拖动时 9dp）：系统默认的细线在扫描件上几乎看不见
        float trackW = density * 5f;
        float thumbW = density * (dragging ? 9f : 8f);
        float cx = viewW - density * 6f - trackW / 2f;

        // 轨道
        fill.setColor(withAlpha(night ? 0xFFFFFF : 0x0A1020, alpha * 0.20f));
        rect.set(cx - trackW / 2f, trackTop, cx + trackW / 2f, trackTop + trackH);
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, fill);

        // 滑块：静置时也保持 0.6 的不透明度，一眼能看出这里能拖
        fill.setColor(withAlpha(night ? 0xFFFFFF : 0x2A2F37, Math.max(0.6f, alpha)));
        rect.set(cx - thumbW / 2f, thumbTop, cx + thumbW / 2f, thumbTop + thumbH);
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, fill);

        if (dragging) {
            drawBubble(canvas, viewW, viewH, thumbTop, thumbH, density, night, label);
        }
    }

    private void drawBubble(Canvas canvas, float viewW, float viewH,
                            float thumbTop, float thumbH, float density,
                            boolean night, String label) {
        textPaint.setTextSize(density * 13f);
        // 夜间底色本来就很暗，深色气泡会糊在背景里，所以夜里反过来用浅底深字
        fill.setColor(night ? 0xFFE9EBEE : 0xE6212224);
        textPaint.setColor(night ? 0xFF15171A : 0xFFFFFFFF);
        Paint.FontMetrics fm = textPaint.getFontMetrics();

        float padH = density * 10f;
        float padV = density * 5f;
        float bw = textPaint.measureText(label) + 2 * padH;
        float bh = (fm.descent - fm.ascent) + 2 * padV;
        float right = viewW - density * 16f;
        float left = right - bw;
        float top = thumbTop + thumbH / 2f - bh / 2f;
        top = Math.max(density * 4f, Math.min(top, viewH - bh - density * 4f));
        if (left < density * 4f) {   // 极窄屏：气泡顶到左边就贴左，别画到屏幕外
            left = density * 4f;
            right = left + bw;
        }

        rect.set(left, top, right, top + bh);
        canvas.drawRoundRect(rect, density * 8f, density * 8f, fill);
        canvas.drawText(label, left + padH, top + padV - fm.ascent, textPaint);
    }

    private static int withAlpha(int rgb, float alpha) {
        int a = (int) (FastScrollGeometry.clamp01(alpha) * 255f + 0.5f);
        return (a << 24) | (rgb & 0xFFFFFF);
    }
}
