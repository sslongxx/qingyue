package com.sslongxxpdf.viewer;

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
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.util.AttributeSet;

import java.util.ArrayList;
import java.util.HashMap;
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

    private static final class Op {
        int kind;
        float x;
        float y;
        float w;
        float h;
        StaticLayout layout;
        Bitmap image;
        int color;
        /** 该指令属于第几段（-1 = 不属于段落；-2 = 新增段落）。 */
        int paraIndex = -1;
    }

    /** 段落点击回调（编辑模式下使用）。 */
    public interface ParaTapListener {
        void onParagraphTap(int paraIndex);

        void onParagraphLongPress(int paraIndex);
    }

    private DocxEditSession session;
    private boolean editMode;
    private int flatParaIndex;
    private ParaTapListener paraTapListener;

    private DocxModel doc;
    private float dpi = 160f;
    private float contentH = 1f;
    private float padX;
    private float padTop;
    private float padBottom;
    private int builtW = -1;
    private boolean builtNight;
    private String error;

    private final List<Op> ops = new ArrayList<>();
    /** 当前指令流的输出目标（表格单元格会临时切到自己的列表，以便算完行高再偏移）。 */
    private List<Op> sink = ops;
    private final Map<Integer, Bitmap> imageCache = new HashMap<>();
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
        rebuild();
        scrollToY(0);
        invalidate();
    }

    public void setError(String message) {
        doc = null;
        error = message;
        ops.clear();
        contentH = Math.max(1f, viewH);
        invalidate();
    }

    /** 挂上编辑会话：渲染时按会话里的修改做预览。 */
    public void setSession(DocxEditSession s) {
        session = s;
        rebuild();
        invalidate();
    }

    public DocxEditSession session() {
        return session;
    }

    public void setEditMode(boolean on) {
        editMode = on;
    }

    public boolean editMode() {
        return editMode;
    }

    public void setParaTapListener(ParaTapListener l) {
        paraTapListener = l;
    }

    @Override
    protected boolean onContentTap(float contentX, float contentY) {
        if (!editMode || paraTapListener == null || doc == null) return false;
        int idx = paraIndexAt(contentY);
        if (idx < 0) return false;
        paraTapListener.onParagraphTap(idx);
        return true;
    }

    @Override
    protected void onContentLongPress(float contentX, float contentY) {
        if (!editMode || paraTapListener == null || doc == null) return;
        int idx = paraIndexAt(contentY);
        if (idx >= 0) paraTapListener.onParagraphLongPress(idx);
    }

    /** 命中测试：内容坐标落在哪一段。 */
    private int paraIndexAt(float contentY) {
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.paraIndex < 0) continue;
            if (contentY >= op.y && contentY <= op.y + op.h) return op.paraIndex;
            if (op.y > contentY) break;
        }
        int best = -1;
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.paraIndex < 0) continue;
            if (op.y <= contentY) best = op.paraIndex;
            else break;
        }
        return best;
    }

    public int paragraphCount() {
        return doc == null ? 0 : doc.blocks.size();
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
        return night ? 0xFF121212 : 0xFFFFFFFF;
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
        imageCache.clear();
        if (doc == null) {
            contentH = Math.max(1f, viewH);
            builtW = viewW;
            builtNight = night;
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
        builtNight = night;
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
        if (session != null && session.isDeleted(paraIndex)) {
            return 0f;      // 编辑预览：被删除的段落不占位
        }
        float y0 = y;
        y += tw(p.beforeTw);

        boolean hasText = false;
        boolean hasImage = false;
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) hasImage = true;
            else if (r.text != null && r.text.length() > 0) hasText = true;
        }
        boolean hasMarker = p.marker != null && p.marker.length() > 0;

        String override = (session != null && session.hasTextChange(paraIndex))
                ? session.textOf(paraIndex) : null;
        if (hasText || hasMarker || (override != null && !override.isEmpty())) {
            CharSequence text = buildSpannable(p, paraIndex, override);
            StaticLayout layout = buildLayout(text, p, width, alignOf(p, paraIndex));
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
            Bitmap bmp = decodeImage(r.image);
            if (bmp == null) continue;
            float w = r.imgWEmu / 914400f * dpi;
            float h = r.imgHEmu / 914400f * dpi;
            if (w > width) {
                h = h * width / w;
                w = width;
            }
            Op op = new Op();
            op.kind = OP_IMAGE;
            op.image = bmp;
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

        // 紧跟本段之后插入的新段落（编辑预览）
        if (session != null) {
            List<DocxEditSession.Insert> ins = session.insertsAfter(paraIndex);
            for (int i = 0; i < ins.size(); i++) {
                y += layoutInsert(ins.get(i), x, y, width);
            }
        }
        return y - y0;
    }

    /** 渲染一个新增段落（没有原样式信息，用文档默认字号）。 */
    private float layoutInsert(DocxEditSession.Insert ins, float x, float y, float width) {
        float y0 = y;
        String text = ins.text == null ? "" : ins.text;
        if (text.isEmpty()) {
            y += lineHeightPx(null, null) * 0.9f;
            return y - y0;
        }
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(resolveSize(null, null));
        tp.setColor(resolveColor(null, null));
        tp.setTypeface(baseTypeface());
        StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), tp,
                Math.max(16, Math.round(width)));
        b.setAlignment(layoutAlign(ins.align == null ? DocxModel.ALIGN_LEFT : ins.align));
        b.setLineSpacing(0f, 1.15f);
        StaticLayout layout = b.build();
        Op op = new Op();
        op.kind = OP_TEXT;
        op.x = x;
        op.y = y;
        op.layout = layout;
        op.h = layout.getHeight();
        op.paraIndex = -1;      // 新增段落暂不可再点选编辑
        sink.add(op);
        y += layout.getHeight() + tw(160);
        return y - y0;
    }

    private CharSequence buildSpannable(DocxModel.Para p, int paraIndex, String override) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (p.marker != null && p.marker.length() > 0) {
            int s = sb.length();
            sb.append(p.marker).append("  ");
            sb.setSpan(new ForegroundColorSpan(resolveColor(null, p)), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new AbsoluteSizeSpan(Math.round(resolveSize(null, p)), false), s, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (override != null) {
            // 被改过的段落：整段统一采用原段第一个文本 run 的格式（方案里说明过的降级）
            DocxModel.Run style = null;
            for (DocxModel.Run r0 : p.runs) {
                if (r0.image == null && r0.text != null && r0.text.length() > 0) {
                    style = r0;
                    break;
                }
            }
            int start = sb.length();
            sb.append(override.replace('\t', ' '));
            int end = sb.length();
            if (end > start) {
                if (style != null) {
                    applyRunSpans(sb, style, p, start, end);
                } else {
                    sb.setSpan(new ForegroundColorSpan(resolveColor(null, p)), start, end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new AbsoluteSizeSpan(Math.round(resolveSize(null, p)), false),
                            start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            applyIndent(sb, p);
            return sb;
        }
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) continue;
            if (r.text != null && r.text.length() > 0) {
                int start = sb.length();
                sb.append(r.text.replace('\t', ' '));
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

    /** 段落生效的对齐（编辑会话优先）。 */
    private int alignOf(DocxModel.Para p, int paraIndex) {
        if (session != null && paraIndex >= 0) {
            Integer a = session.alignOf(paraIndex);
            if (a != null) return a;
        }
        return p.align;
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
        if (align == DocxModel.ALIGN_JUSTIFY) {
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
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            if (op.y > bottom) break;
            if (op.y + op.h < top) continue;
            switch (op.kind) {
                case OP_TEXT:
                    canvas.save();
                    canvas.translate(op.x, op.y);
                    op.layout.draw(canvas);
                    canvas.restore();
                    break;
                case OP_IMAGE:
                    tmpRect.set(op.x, op.y, op.x + op.w, op.y + op.h);
                    canvas.drawBitmap(op.image, null, tmpRect, fillPaint);
                    break;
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

    private Bitmap decodeImage(byte[] data) {
        Integer key = System.identityHashCode(data);
        Bitmap cached = imageCache.get(key);
        if (cached != null) return cached;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            int maxDim = Math.max(o.outWidth, o.outHeight);
            int want = Math.max(512, (int) (viewW - 2 * padX));
            while (maxDim / sample > want * 2) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o2);
            if (bmp != null) imageCache.put(key, bmp);
            return bmp;
        } catch (Throwable t) {
            return null;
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
