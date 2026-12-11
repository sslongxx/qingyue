package com.QingYue.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.MetricAffectingSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.UnderlineSpan;
import android.util.AttributeSet;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * docx 渲染视图：把 {@link DocxModel} 排版成一份「绘制指令流」，再由
 * {@link ZoomScrollView} 统一做连续缩放与惯性滚动。
 *
 * 排版策略：整篇文档按视图宽度重排（类似移动端 Word 的"适应宽度"），
 * 并在 zoom=1 的坐标系里排好；缩放由画布整体变换实现，所以文字始终是矢量、放大不糊。
 *
 * 只用框架能力：StaticLayout（断行/对齐/两端对齐/行距）+ Spannable 样式 span + Canvas。
 */
public class DocxView extends ZoomScrollView {

    private static final int OP_TEXT = 0;
    private static final int OP_IMAGE = 1;
    private static final int OP_FILL = 2;
    private static final int OP_STROKE = 3;

    /** 标题没有显式字号时的兜底字号（half-point）。 */
    private static final int[] OUTLINE_HALFPT = {40, 32, 28, 26, 24, 22};

    /**
     * 图片位图缓存上限。超出后按最久未使用逐出。
     * 48 MB 与 PDF 的页面缓存同量级：一屏通常只有几张图（几 MB），够放好几屏，
     * 而低端机整机堆上限常见 192 MB，不能无限占。
     */
    private static final long IMAGE_CACHE_BYTES = 48L * 1024 * 1024;

    private static final class Op {
        int kind;
        float x;
        float y;
        float w;
        float h;
        StaticLayout layout;
        /** 图片原图字节（直接引用模型里的数组，不复制）；null 表示不是图片指令。 */
        byte[] imageData;
        /** 该图片解码时用的 inSampleSize（排版时按显示尺寸算好，绘制时零计算）。 */
        int imageSample = 1;
        int color;
        /** 该指令属于第几段（-1 = 不属于段落；-2 = 新增段落）。 */
        int paraIndex = -1;
    }

    /** 图片缓存键：同一张图（同一个 byte[] 引用）+ 同一个采样倍数才算命中。 */
    private static final class ImageKey {
        final byte[] data;
        final int sample;

        ImageKey(byte[] data, int sample) {
            this.data = data;
            this.sample = sample;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ImageKey)) return false;
            ImageKey k = (ImageKey) o;
            return k.data == data && k.sample == sample;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(data) * 31 + sample;
        }
    }

    /** 段落点击回调：docx 只读，点段落由 Activity 弹出「复制本段」。 */
    public interface ParaTapListener {
        void onParagraphTap(int paraIndex);
    }

    private int flatParaIndex;
    private ParaTapListener paraTapListener;

    private DocxModel doc;
    private float dpi = 160f;
    private float contentH = 1f;
    private float padX;
    private float padTop;
    private float padBottom;
    private int builtW = -1;
    private String error;

    private final List<Op> ops = new ArrayList<>();
    /** 当前指令流的输出目标（表格单元格会临时切到自己的列表，以便算完行高再偏移）。 */
    private List<Op> sink = ops;
    /**
     * 已解码的图片位图，按访问顺序淘汰（true = accessOrder）。
     * 之所以不在排版时把所有图片都解码：100 张图的 docx 会一次性吃掉几百 MB，
     * 打开就 OOM；现在只有画到哪张才解码哪张。
     */
    private final Map<ImageKey, Bitmap> imageCache =
            new LinkedHashMap<ImageKey, Bitmap>(16, 0.75f, true);
    /** 图片原始宽高（只读文件头，比重解码便宜一个数量级），按引用身份缓存。 */
    private final Map<byte[], int[]> imageBounds = new IdentityHashMap<>();
    private final Paint fillPaint = new Paint();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    public DocxView(Context c) {
        this(c, null);
    }

    public DocxView(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        padX = 8 * d;
        padTop = 12 * d;
        padBottom = 28 * d;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1f, d * 0.6f));
        textPaint.setTextSize(15 * d);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    // ------------------------------------------------------------ 对外 API

    public void setDocument(DocxModel d) {
        doc = d;
        error = null;
        // 换文档才丢图片缓存；换字号 / 转屏 / 切夜间都保留（同一张图不必重解码）
        imageCache.clear();
        imageBounds.clear();
        rebuild();
        scrollToY(0);
        invalidate();
    }

    public void setError(String message) {
        doc = null;
        error = message;
        ops.clear();
        imageCache.clear();
        imageBounds.clear();
        contentH = Math.max(1f, viewH);
        invalidate();
    }

    public void setParaTapListener(ParaTapListener l) {
        paraTapListener = l;
    }

    @Override
    protected boolean onContentTap(float contentX, float contentY) {
        if (paraTapListener == null || doc == null) return false;
        int idx = paraIndexAt(contentY);
        if (idx < 0) return false;
        paraTapListener.onParagraphTap(idx);
        return true;
    }

    /**
     * 命中测试：内容坐标落在哪一段。
     *
     * <p>必须全表遍历，不能「op.y > contentY 就 break」。指令流的 y **不是全局单调**的：
     * 表格一行里的多个单元格是逐个追加的，单元格 A 排完 y 已经很大，单元格 B 又从
     * 行首开始排。提前结束会漏掉同行后面的单元格，点在表格下方时命中错误的段落
     * （v2.8.3 修绘制漏画时踩过同一个坑，这里是第二处）。</p>
     *
     * <p>成本：几万条指令 × 一次点击，可以接受；点击不是逐帧操作。</p>
     */
    private int paraIndexAt(float contentY) {
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.paraIndex < 0) continue;
            if (contentY >= op.y && contentY <= op.y + op.h) return op.paraIndex;
        }
        // 没点中任何一段：退回「最接近的上一段」。同样不能取最后一条，
        // 得比较 op.y 找出真正最靠下的那一段。
        int best = -1;
        float bestY = -Float.MAX_VALUE;
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.paraIndex < 0) continue;
            if (op.y <= contentY && op.y > bestY) {
                bestY = op.y;
                best = op.paraIndex;
            }
        }
        return best;
    }

    @Override
    protected float contentHeightZ1() {
        return contentH;
    }

    @Override
    protected boolean contentReady() {
        return doc != null;
    }

    @Override
    protected int backgroundColor() {
        return themeColor(R.attr.pageBg, night ? 0xFF0F1216 : 0xFFF2F6FC);
    }

    @Override
    protected void onNightChanged() {
        rebuild();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != builtW) rebuild();
    }

    // ------------------------------------------------------------ 排版

    private void rebuild() {
        ops.clear();
        sink = ops;
        flatParaIndex = 0;      // 段落序号按文档顺序重数（与 DocxModel.flatten 顺序一致）
        // 注意：这里不清 imageCache。夜间切换、转屏、字号变化都会走到这里，
        // 但图片内容和颜色无关，重解码一遍纯属浪费（大文档会卡好几百毫秒）。
        if (doc == null) {
            contentH = Math.max(1f, viewH);
            builtW = viewW;
            return;
        }
        if (viewW <= 0) {
            contentH = 1f;
            return;
        }
        float avail = Math.max(40f, viewW - 2 * padX);
        dpi = avail * 1440f / doc.contentWidthTw();
        float y = padTop + layoutBlocks(doc.blocks, padX, padTop, avail);
        contentH = y + padBottom;
        builtW = viewW;
        // 宽度变了，之前按旧显示尺寸解码的图可能不再命中（键里带 sample）；
        // 顺手按预算收一遍，别让旧尺寸的位图一直占着。
        trimImageCache();
    }

    private float layoutBlocks(List<DocxModel.Block> blocks, float x, float y, float width) {
        float y0 = y;
        for (DocxModel.Block b : blocks) {
            if (b instanceof DocxModel.Para) {
                y += layoutPara((DocxModel.Para) b, x, y, width);
            } else if (b instanceof DocxModel.Table) {
                y += layoutTable((DocxModel.Table) b, x, y, width);
            }
        }
        return y - y0;
    }

    private float layoutPara(DocxModel.Para p, float x, float y, float width) {
        final int paraIndex = flatParaIndex++;
        float y0 = y;
        y += tw(p.beforeTw);

        boolean hasText = false;
        boolean hasImage = false;
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) hasImage = true;
            else if (r.text != null && r.text.length() > 0) hasText = true;
        }
        boolean hasMarker = p.marker != null && p.marker.length() > 0;

        if (hasText || hasMarker) {
            CharSequence text = buildSpannable(p);
            StaticLayout layout = buildLayout(text, p, width, p.align);
            Op op = new Op();
            op.kind = OP_TEXT;
            op.x = x;
            op.y = y;
            op.layout = layout;
            op.h = layout.getHeight();
            op.paraIndex = paraIndex;
            sink.add(op);
            y += op.h;
        } else if (!hasImage) {
            // 空段落：保留一行高度
            y += lineHeightPx(null, p) * 0.9f;
        }

        for (DocxModel.Run r : p.runs) {
            if (r.image == null) continue;
            float w = r.imgWEmu / 914400f * dpi;
            float h = r.imgHEmu / 914400f * dpi;
            if (w > width) {
                h = h * width / w;
                w = width;
            }
            // 这里只算「解码几张、多大」，不真的解码：图片可能有一百张，
            // 打开时全解一遍会直接吃掉几百兆。真正解码放到绘制时（imageFor）。
            Op op = new Op();
            op.kind = OP_IMAGE;
            op.imageData = r.image;
            int[] bounds = imageBounds(r.image);
            op.imageSample = ImageScale.sampleFor(bounds[0], bounds[1],
                    (int) Math.ceil(Math.max(w, h)));
            op.x = x + (width - w) / 2f;
            op.y = y;
            op.w = w;
            op.h = h;
            op.paraIndex = paraIndex;
            sink.add(op);
            y += h;
        }

        int afterTw = p.afterTw;
        if (afterTw <= 0 && p.afterTw == 0) afterTw = hasText || hasImage ? 160 : 60;
        y += tw(afterTw);
        return y - y0;
    }

    private CharSequence buildSpannable(DocxModel.Para p) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (p.marker != null && p.marker.length() > 0) {
            int s = sb.length();
            sb.append(p.marker).append("  ");
            sb.setSpan(new ForegroundColorSpan(resolveColor(null, p)), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new AbsoluteSizeSpan(Math.round(resolveSize(null, p)), false), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) continue;
            if (r.text != null && r.text.length() > 0) {
                int start = sb.length();
                sb.append(TextCompat.sanitize(r.text).replace('\t', ' '));
                int end = sb.length();
                applyRunSpans(sb, r, p, start, end);
            }
            if (r.lineBreak) sb.append('\n');
        }
        applyIndent(sb, p);
        return sb;
    }

    private void applyIndent(SpannableStringBuilder sb, DocxModel.Para p) {
        int lead = Math.round(tw(p.indentLeftTw));
        int first = Math.round(tw(p.indentLeftTw + p.firstLineTw));
        if (lead > 0 || first != lead) {
            sb.setSpan(new LeadingMarginSpan.Standard(Math.max(0, first), Math.max(0, lead)),
                    0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static Layout.Alignment layoutAlign(int align) {
        switch (align) {
            case DocxModel.ALIGN_CENTER:
                return Layout.Alignment.ALIGN_CENTER;
            case DocxModel.ALIGN_RIGHT:
                return Layout.Alignment.ALIGN_OPPOSITE;
            default:
                return Layout.Alignment.ALIGN_NORMAL;
        }
    }

    private void applyRunSpans(SpannableStringBuilder sb, DocxModel.Run r, DocxModel.Para p,
                               int start, int end) {
        if (end <= start) return;
        int fg = resolveColor(r, p);
        boolean hl = r.highlight != -1;
        if (hl) {
            sb.setSpan(new BackgroundColorSpan(r.highlight), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        sb.setSpan(new ForegroundColorSpan(hl && night ? 0xFF000000 : fg), start, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new AbsoluteSizeSpan(Math.round(resolveSize(r, p)), false), start, end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (r.bold || r.italic) {
            sb.setSpan(fontSpanFor(r.bold, r.italic), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (r.underline) {
            sb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (r.strike) {
            sb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /**
     * 字体样式 span。
     *
     * 生产环境返回框架默认字体的粗/斜变体；探针环境（app_process）默认字体不可用，
     * 子类可覆盖本方法，改用 Typeface.createFromFile 的字体 + 伪粗/伪斜。
     */
    protected Object fontSpanFor(boolean bold, boolean italic) {
        int style = (bold ? Typeface.BOLD : 0) | (italic ? Typeface.ITALIC : 0);
        Typeface tf = style == 0 ? Typeface.DEFAULT : Typeface.create(Typeface.DEFAULT, style);
        return new FontSpan(tf, false, 0f);
    }

    /** 段落基准字体；探针环境会覆盖它。 */
    protected Typeface baseTypeface() {
        return Typeface.DEFAULT;
    }

    /** 直接设置字体的 span（可带伪粗与伪斜），替代 StyleSpan，避免依赖默认字体表。 */
    protected static final class FontSpan extends MetricAffectingSpan {
        private final Typeface typeface;
        private final boolean fakeBold;
        private final float skew;

        public FontSpan(Typeface typeface, boolean fakeBold, float skew) {
            this.typeface = typeface;
            this.fakeBold = fakeBold;
            this.skew = skew;
        }

        @Override
        public void updateMeasureState(TextPaint tp) {
            apply(tp);
        }

        @Override
        public void updateDrawState(TextPaint tp) {
            apply(tp);
        }

        private void apply(TextPaint tp) {
            if (typeface != null) tp.setTypeface(typeface);
            tp.setFakeBoldText(fakeBold);
            tp.setTextSkewX(skew);
        }
    }

    private StaticLayout buildLayout(CharSequence text, DocxModel.Para p, float width, int align) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(resolveSize(null, p));
        tp.setColor(resolveColor(null, p));
        tp.setTypeface(baseTypeface());

        StaticLayout.Builder b = StaticLayout.Builder.obtain(
                text, 0, text.length(), tp, Math.max(16, Math.round(width)));
        b.setAlignment(layoutAlign(align));
        if (align == DocxModel.ALIGN_JUSTIFY
                && android.os.Build.VERSION.SDK_INT >= 26) {
            // setJustificationMode 是 API 26 才有的；Android 7.x（minSdk 24）直接调会
            // NoSuchMethodError，整个 docx 渲染崩在 buildLayout 里。
            // 低版本退化成普通对齐，只是两端对齐的观感差一点。
            b.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
        }
        float mult = 1.15f;
        float add = 0f;
        if (p.lineTw > 0) {
            if (p.lineAuto) mult = Math.max(0.6f, p.lineTw / 240f);
            else {
                mult = 1f;
                add = tw(p.lineTw);
            }
        }
        b.setLineSpacing(add, mult);
        b.setIncludePad(false);
        return b.build();
    }

    private float lineHeightPx(DocxModel.Run r, DocxModel.Para p) {
        return resolveSize(r, p) * 1.35f;
    }

    // ------------------------------------------------------------ 表格

    private float layoutTable(DocxModel.Table t, float x, float y, float width) {
        int cols = columnCount(t);
        if (cols <= 0 || t.rows.isEmpty()) return 0f;
        float[] cw = columnWidths(t, width, cols);
        float[] xs = new float[cols + 1];
        xs[0] = x;
        for (int i = 0; i < cols; i++) xs[i + 1] = xs[i] + cw[i];

        float cellPad = Math.max(2f, tw(80));
        float y0 = y;
        for (DocxModel.Row row : t.rows) {
            float rowH = 0f;
            List<List<Op>> cellOps = new ArrayList<>();
            List<int[]> meta = new ArrayList<>();   // {c0, c1, shade}
            int col = 0;
            for (DocxModel.Cell c : row.cells) {
                int span = Math.max(1, c.colSpan);
                int c0 = Math.min(col, cols - 1);
                int c1 = Math.min(col + span, cols);
                float cwid = Math.max(12f, xs[c1] - xs[c0] - 2 * cellPad);
                // 单元格内容先量进自己的列表（y 从 0 起），等整行高度算出来再统一偏移
                List<Op> tmp = new ArrayList<>();
                List<Op> saved = sink;
                sink = tmp;
                float h = layoutBlocks(c.blocks, xs[c0] + cellPad, 0f, cwid);
                sink = saved;
                rowH = Math.max(rowH, h + 2 * cellPad);
                cellOps.add(tmp);
                meta.add(new int[]{c0, c1, c.shade});
                col += span;
            }
            if (rowH < lineHeightPx(null, null) * 0.9f) rowH = lineHeightPx(null, null);
            for (int i = 0; i < cellOps.size(); i++) {
                int[] m = meta.get(i);
                float left = xs[m[0]];
                float right = xs[m[1]];
                if (m[2] != 0) {
                    Op f = new Op();
                    f.kind = OP_FILL;
                    f.x = left;
                    f.y = y;
                    f.w = right - left;
                    f.h = rowH;
                    f.color = m[2];
                    sink.add(f);
                }
                for (Op op : cellOps.get(i)) {
                    op.y += y + cellPad;
                    sink.add(op);
                }
                if (t.borders) {
                    Op s = new Op();
                    s.kind = OP_STROKE;
                    s.x = left;
                    s.y = y;
                    s.w = right - left;
                    s.h = rowH;
                    s.color = night ? 0xFF6B7A8F : t.borderColor;
                    sink.add(s);
                }
            }
            y += rowH;
        }
        return y - y0;
    }

    private int columnCount(DocxModel.Table t) {
        int max = t.gridTw.size();
        for (DocxModel.Row r : t.rows) {
            int n = 0;
            for (DocxModel.Cell c : r.cells) n += Math.max(1, c.colSpan);
            max = Math.max(max, n);
        }
        return max;
    }

    private float[] columnWidths(DocxModel.Table t, float width, int cols) {
        float[] w = new float[cols];
        float total = 0f;
        for (int i = 0; i < cols; i++) {
            int twips = i < t.gridTw.size() ? t.gridTw.get(i) : 0;
            w[i] = twips > 0 ? twips : 2000;
            total += w[i];
        }
        float scale = dpi / 1440f;
        for (int i = 0; i < cols; i++) w[i] *= scale;
        float sum = 0f;
        for (float v : w) sum += v;
        if (sum > width) {
            float k = width / sum;
            for (int i = 0; i < cols; i++) w[i] *= k;
        }
        return w;
    }

    // ------------------------------------------------------------ 绘制

    @Override
    protected void onDrawContent(Canvas canvas) {
        if (doc == null) {
            textPaint.setColor(night ? 0xFFBDBDBD : 0xFF666666);
            String msg = error != null ? error : text(R.string.loading, "正在载入…");
            String[] lines = msg.split("\n");
            float lh = textPaint.getTextSize() * 1.6f;
            float yy = viewH / 2f - (lines.length - 1) * lh / 2f;
            for (String line : lines) {
                canvas.drawText(line, viewW / 2f, yy, textPaint);
                yy += lh;
            }
            return;
        }
        // 视口在 zoom=1 坐标系中的范围（多留一屏余量，滚动时不会闪）
        float top = scrollY / zoom - viewH / zoom;
        float bottom = (scrollY + viewH) / zoom + viewH / zoom;
        int prefetched = 0;
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            // 不能用「op.y > bottom 就 break」提前结束：表格一行里的多个单元格是
            // 逐个追加的，同一行内 y 会来回跳（单元格 A 的末尾 y 很大，单元格 B 又从行首开始）。
            // 行高超过一屏时，早退会把右边/后面的单元格整块漏画。
            if (op.y > bottom) {
                // 顺手预取下一屏的图片（每帧最多两张）：图片是绘制时才解码的，
                // 不预取的话快速滑动会先看到一块空白，再突然出现。
                // 只挑还没解码的，否则永远在预取最前面那两张、后面的轮不到。
                if (prefetched < 2 && op.kind == OP_IMAGE && op.y < bottom + viewH
                        && !imageCache.containsKey(new ImageKey(op.imageData, op.imageSample))) {
                    imageFor(op.imageData, op.imageSample);
                    prefetched++;
                }
                continue;
            }
            if (op.y + op.h < top) continue;
            switch (op.kind) {
                case OP_TEXT:
                    canvas.save();
                    canvas.translate(op.x, op.y);
                    op.layout.draw(canvas);
                    canvas.restore();
                    break;
                case OP_IMAGE: {
                    Bitmap bmp = imageFor(op.imageData, op.imageSample);
                    if (bmp != null) {
                        tmpRect.set(op.x, op.y, op.x + op.w, op.y + op.h);
                        canvas.drawBitmap(bmp, null, tmpRect, fillPaint);
                    }
                    break;
                }
                case OP_FILL:
                    fillPaint.setColor(op.color);
                    canvas.drawRect(op.x, op.y, op.x + op.w, op.y + op.h, fillPaint);
                    break;
                case OP_STROKE:
                    strokePaint.setColor(op.color);
                    canvas.drawRect(op.x, op.y, op.x + op.w, op.y + op.h, strokePaint);
                    break;
                default:
                    break;
            }
        }
    }

    // ------------------------------------------------------------ 工具

    private float tw(int twips) {
        return twips / 1440f * dpi;
    }

    private float resolveSize(DocxModel.Run r, DocxModel.Para p) {
        int half;
        if (r != null && r.sizeHalfPt > 0) {
            half = r.sizeHalfPt;
        } else if (p != null && p.outline >= 0) {
            half = OUTLINE_HALFPT[Math.min(p.outline, OUTLINE_HALFPT.length - 1)];
        } else {
            half = doc != null && doc.defaultSizeHalfPt > 0 ? doc.defaultSizeHalfPt : 21;
        }
        return half * dpi / 144f;
    }

    private int resolveColor(DocxModel.Run r, DocxModel.Para p) {
        int c = (r != null && r.color != -1) ? r.color : (doc != null ? doc.defaultColor : 0xFF000000);
        if (night) {
            int lum = ((c >> 16 & 0xFF) * 30 + (c >> 8 & 0xFF) * 59 + (c & 0xFF) * 11) / 100;
            if (lum < 110) return 0xFFE6E6E6;
        }
        return c;
    }

    /** 只读图片头拿原始宽高；解析失败返回 {0,0}（采样倍数会退化为 1）。 */
    private int[] imageBounds(byte[] data) {
        int[] b = imageBounds.get(data);
        if (b != null) return b;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable ignored) {
        }
        b = new int[]{o.outWidth, o.outHeight};
        imageBounds.put(data, b);
        return b;
    }

    /** 绘制时按需解码（同一张图 + 同一采样倍数只解一次）。 */
    private Bitmap imageFor(byte[] data, int sample) {
        if (data == null) return null;
        ImageKey key = new ImageKey(data, sample);
        Bitmap cached = imageCache.get(key);
        if (cached != null) return cached;
        Bitmap bmp;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = Math.max(1, sample);
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable t) {
            return null;                 // 坏图 / OOM：这一张不画，不影响整页
        }
        if (bmp != null) {
            imageCache.put(key, bmp);
            trimImageCache();
        }
        return bmp;
    }

    /** 按字节预算淘汰最久未使用的位图（accessOrder 的迭代顺序就是使用顺序）。 */
    private void trimImageCache() {
        if (imageCache.isEmpty()) return;
        long total = 0;
        for (Bitmap b : imageCache.values()) total += bitmapBytes(b);
        if (total <= IMAGE_CACHE_BYTES) return;
        Iterator<Map.Entry<ImageKey, Bitmap>> it = imageCache.entrySet().iterator();
        while (it.hasNext() && total > IMAGE_CACHE_BYTES) {
            if (imageCache.size() <= 1) break;   // 正在画的那张不淘汰
            Map.Entry<ImageKey, Bitmap> e = it.next();
            total -= bitmapBytes(e.getValue());
            it.remove();
        }
    }

    private static long bitmapBytes(Bitmap b) {
        try {
            return b.getAllocationByteCount();
        } catch (Throwable t) {
            return (long) b.getWidth() * b.getHeight() * 4;
        }
    }

    private String text(int resId, String fallback) {
        try {
            return getContext().getString(resId);
        } catch (Throwable t) {
            return fallback;
        }
    }
}
