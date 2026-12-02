package com.QingYue.viewer;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * 「页面总览」的绘制：标题栏 + 缩略图网格 + 页码 + 当前页标记。
 *
 * 和 {@link FastScrollPainter} 同样的思路：不持有 View、不吃 View 状态，
 * 调用方把几何和「第几页有图」交给它。这样 tools/probe/PageOverviewPaintProbe
 * 能直接出 PNG 看图（这台机器上实例化 View 的探针跑不了，见 NOTES 坑 39）。
 *
 * 视觉基调：底色一层、卡片一张白纸一根细边、页码一行小字，只有当前页用强调色。
 * 不加阴影、不加渐变、不加动画元素 —— 简约优先。
 */
public final class PageOverviewPainter {

    /** 取第 index 页的缩略图；返回 null 表示还在生成（画占位）。 */
    public interface Thumbs {
        Bitmap thumb(int index);
    }

    /** 强调色（当前页描边与页码）。 */
    private static final int ACCENT = 0xFF4A9BF5;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF ring = new RectF();
    private final Path clip = new Path();

    public PageOverviewPainter() {
        stroke.setStyle(Paint.Style.STROKE);
        text.setTypeface(Typeface.DEFAULT);
    }

    /** 探针没有默认字体时用字体文件覆盖（生产环境不用调）。 */
    public void setTypeface(Typeface tf) {
        if (tf != null) text.setTypeface(tf);
    }

    /**
     * @param scrollY  网格滚动位置
     * @param night    夜间配色
     * @param density  1dp = 多少 px
     * @param title    标题栏文字
     * @param close    右侧关闭按钮文字
     */
    public void draw(Canvas canvas, PageOverviewGeometry g, float scrollY, int pageCount,
                     int currentPage, boolean night, float density,
                     Thumbs thumbs, String title, String close) {
        // 底色
        canvas.drawColor(night ? 0xFF16181A : 0xFFF6F7F8);

        // 网格（裁剪到标题栏以下，滚动时不会盖住标题）
        canvas.save();
        canvas.clipRect(0, g.headerH, g.width, g.height);
        int first = Math.max(0, g.firstVisibleIndex(scrollY, pageCount));
        int last = g.lastVisibleIndex(scrollY, pageCount);
        for (int i = first; i <= last && i < pageCount; i++) {
            drawCell(canvas, g, i, scrollY, i == currentPage, night, density, thumbs);
        }
        canvas.restore();

        drawHeader(canvas, g, night, density, title, close);
    }

    private void drawHeader(Canvas canvas, PageOverviewGeometry g, boolean night,
                            float density, String title, String close) {
        text.setTextSize(density * 17f);
        text.setColor(night ? 0xFFECECEC : 0xFF1B1B1B);
        text.setTextAlign(Paint.Align.LEFT);
        float baseline = g.headerH / 2f - (text.descent() + text.ascent()) / 2f;
        canvas.drawText(title, g.padH, baseline, text);

        text.setTextSize(density * 14f);
        text.setColor(night ? 0xFF9AA0A6 : 0xFF6B6B6B);
        text.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(close, g.width - g.padH, baseline, text);
        text.setTextAlign(Paint.Align.LEFT);

        // 标题栏下沿的一条 hairline，比整块色块更干净
        fill.setColor(night ? 0x1FFFFFFF : 0x14000000);
        canvas.drawRect(0, g.headerH - Math.max(1f, density * 0.5f), g.width, g.headerH, fill);
    }

    private void drawCell(Canvas canvas, PageOverviewGeometry g, int index, float scrollY,
                          boolean current, boolean night, float density, Thumbs thumbs) {
        float left = g.cellLeft(index);
        float top = g.cellTop(index) - scrollY + g.headerH;
        float right = left + g.cellW;
        float bottom = top + g.cellH;
        float radius = density * 4f;

        // 纸张
        rect.set(left, top, right, bottom);
        fill.setColor(night ? 0xFF22262A : 0xFFFFFFFF);
        canvas.drawRoundRect(rect, radius, radius, fill);

        Bitmap bmp = thumbs == null ? null : thumbs.thumb(index);
        if (bmp != null && !bmp.isRecycled()) {
            clip.reset();
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            canvas.drawBitmap(bmp, null, rect, null);
            canvas.restore();
            // 夜间缩略图已经是反色后的，不再叠蒙层
        } else {
            // 占位：比白纸明显深一点的灰，中间点三个小点 —— 一眼看出"这张还在生成"，
            // 而不是"这一页是空白"（v2.6.5 之前占位色几乎和白纸一样）
            fill.setColor(night ? 0xFF2A3038 : 0xFFE6EAF1);
            canvas.drawRoundRect(rect, radius, radius, fill);
            fill.setColor(night ? 0x33FFFFFF : 0x22000000);
            float dotR = Math.max(1.2f, density * 1.4f);
            float dotGap = density * 7f;
            float cy = top + g.cellH / 2f;
            float cx = left + g.cellW / 2f;
            canvas.drawCircle(cx - dotGap, cy, dotR, fill);
            canvas.drawCircle(cx, cy, dotR, fill);
            canvas.drawCircle(cx + dotGap, cy, dotR, fill);
        }

        // 细边
        stroke.setStrokeWidth(Math.max(1f, density * 0.7f));
        stroke.setColor(night ? 0x22FFFFFF : 0x1A000000);
        canvas.drawRoundRect(rect, radius, radius, stroke);

        // 当前页：外面再描一圈强调色
        if (current) {
            stroke.setStrokeWidth(Math.max(2f, density * 1.8f));
            stroke.setColor(ACCENT);
            float out = density * 2.5f;
            ring.set(left - out, top - out, right + out, bottom + out);
            canvas.drawRoundRect(ring, radius + out, radius + out, stroke);
        }

        // 页码
        text.setTextSize(density * 11f);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(current ? ACCENT : (night ? 0xFF8E9296 : 0xFF9A9A9A));
        float labelCy = bottom + g.labelH / 2f;
        float labelBaseline = labelCy - (text.descent() + text.ascent()) / 2f;
        canvas.drawText(String.valueOf(index + 1), left + g.cellW / 2f, labelBaseline, text);
        text.setTextAlign(Paint.Align.LEFT);
    }
}
