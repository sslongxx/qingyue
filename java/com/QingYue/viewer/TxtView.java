package com.QingYue.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TXT 阅读视图：连续滚动 + 按宽度自动换行 + 可调字号。
 *
 * 大文件不整份读进内存：排版（折行）在后台线程做，只留下「行索引」，
 * 屏幕上要画的几十行再按块回读（见 {@link TxtDocument}）。
 * 改字号或转屏会触发重新排版，旧任务通过 generation 作废。
 */
public class TxtView extends ZoomScrollView {

    public interface TxtListener {
        void onLoaded(int lineCount);

        void onError(String message);
    }

    private static final float MIN_FONT_SP = 12f;
    private static final float MAX_FONT_SP = 40f;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint searchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final int pad;
    private final int topPadBase;
    private final int botPad;
    private int topInset;
    private float lineHeight;

    private TxtDocument doc;
    private boolean ready;
    private String errorMessage;
    private int loadPercent;
    private float fontSp = 18f;

    private int generation;
    private int lastBuiltWidth;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TxtListener listener;
    private boolean closed;

    /** 全文搜索状态（v2.12.0）：命中在解码字符流里的绝对偏移。 */
    private String searchQuery = "";
    private int[] searchStarts = new int[0];
    private int activeSearch = -1;

    public TxtView(Context c) {
        this(c, null);
    }

    public TxtView(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        pad = (int) (14 * d);
        topPadBase = (int) (12 * d);
        botPad = (int) (44 * d);   // 留出「已到末尾」提示的位置
        textPaint.setColor(0xFF222222);
        textPaint.setTypeface(Typeface.DEFAULT);
        hintPaint.setColor(0xFF888888);
        hintPaint.setTextSize(15 * d);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        lineHeight = fontPx() * 1.6f;
    }

    public void setTxtListener(TxtListener l) {
        listener = l;
    }

    /** 提示/正文用的字体。生产环境是框架默认字体；headless 探针会覆盖成字体文件。 */
    protected Typeface baseTypeface() {
        return Typeface.DEFAULT;
    }

    // ------------------------------------------------------------ 对外 API

    public float fontSizeSp() {
        return fontSp;
    }

    /** 跳到某个字符偏移所在的行（EPUB 目录跳章 / TXT 章节目录用）。 */
    public void jumpToCharOffset(int charOffset) {
        if (!ready || doc == null) return;
        int line = doc.lineAtChar(Math.max(0, charOffset));
        float contentY = topPadBase + topInset + line * lineHeight;
        scrollToY(contentY * zoom);
    }

    /** 当前视口顶部附近的字符偏移（章节目录高亮当前章用）。 */
    public int currentCharOffset() {
        if (!ready || doc == null) return 0;
        float y = scrollY / zoom - topPadBase - topInset;
        int line = (int) (y / Math.max(1f, lineHeight));
        if (line < 0) line = 0;
        if (line >= doc.lineCount()) line = doc.lineCount() - 1;
        return doc.lineStartChar(line);
    }

    /** 当前排版对应的文档快照（后台搜索 / 章节识别用）。 */
    TxtDocument documentNow() {
        return doc;
    }

    /** 设置搜索命中并高亮（偏移为解码字符流里的绝对偏移）。 */
    public void setSearch(String query, int[] starts, int active) {
        searchQuery = query == null ? "" : query;
        searchStarts = starts == null ? new int[0] : starts;
        activeSearch = active;
        invalidate();
    }

    public void setActiveSearchMatch(int index) {
        if (searchStarts == null || searchStarts.length == 0) return;
        if (index < 0) index = 0;
        if (index >= searchStarts.length) index = searchStarts.length - 1;
        activeSearch = index;
        scrollToSearchMatch(index);
        invalidate();
    }

    public void clearSearch() {
        if (searchStarts.length == 0 && searchQuery.length() == 0) return;
        searchQuery = "";
        searchStarts = new int[0];
        activeSearch = -1;
        invalidate();
    }

    private void scrollToSearchMatch(int index) {
        if (!ready || doc == null || searchStarts == null
                || index < 0 || index >= searchStarts.length) return;
        int line = doc.lineAtChar(Math.max(0, searchStarts[index]));
        float contentY = topPadBase + topInset + line * lineHeight;
        scrollToY(Math.max(0f, contentY * zoom - viewH * 0.35f));
    }

    /** 排版是否已完成（探针与测试用）。 */
    public boolean isReady() {
        return ready;
    }

    public int lineCount() {
        return doc == null ? 0 : doc.lineCount();
    }

    /** 字号以 sp 为单位（滑块用）；会触发后台重新排版。 */
    public void setFontSizeSp(float sp) {
        sp = Math.max(MIN_FONT_SP, Math.min(MAX_FONT_SP, sp));
        if (Math.abs(sp - fontSp) < 0.01f) return;
        // 先按旧字号算滚动比例，再改行高（否则算出来的比例是错的）
        float keep = maxScrollY() > 0 ? scrollY / maxScrollY() : 0f;
        fontSp = sp;
        lineHeight = fontPx() * 1.6f;
        rebuild(keep);
    }

    public void setTopInset(int px) {
        if (px == topInset) return;
        topInset = px;
        invalidate();
    }

    public void openFile(File f) {
        ready = false;
        errorMessage = null;
        loadPercent = 0;
        searchQuery = "";
        searchStarts = new int[0];
        activeSearch = -1;
        doc = new TxtDocument(f);
        invalidate();
        rebuild(0f);
    }

    public void close() {
        closed = true;
        if (doc != null) doc.cancelled = true;
        worker.shutdown();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        close();
    }

    // ------------------------------------------------------------ 排版

    private float fontPx() {
        return fontSp * getResources().getDisplayMetrics().scaledDensity;
    }

    private void rebuild(final float keepFraction) {
        final TxtDocument target = doc;
        if (target == null) return;
        if (viewW <= 0) {
            // 还没量出宽度：等 onSizeChanged 再来
            return;
        }
        if (closed) return;
        final int myGen = ++generation;
        target.cancelled = true;          // 作废旧任务
        final TxtDocument fresh = new TxtDocument(target.file());
        doc = fresh;
        ready = false;
        loadPercent = 0;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(baseTypeface());
        p.setTextSize(fontPx());
        final float width = Math.max(1f, viewW - 2 * pad);
        lastBuiltWidth = viewW;

        worker.execute(new Runnable() {
            @Override
            public void run() {
                final boolean ok = fresh.build(p, width, new TxtDocument.Progress() {
                    @Override
                    public void onProgress(final int percent) {
                        if (myGen != generation) return;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (myGen != generation) return;
                                loadPercent = percent;
                                invalidate();
                            }
                        });
                    }
                });
                final int lines = fresh.lineCount();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (myGen != generation || closed) return;
                        ready = ok && lines > 0;
                        if (!ready && lines == 0) {
                            errorMessage = "无法读取这个文本文件";
                            if (listener != null) listener.onError(errorMessage);
                        } else if (listener != null) {
                            listener.onLoaded(lines);
                        }
                        scrollToY(keepFraction * maxScrollY());
                        invalidate();
                    }
                });
            }
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && (w != lastBuiltWidth || !ready)) {
            rebuild(ready && maxScrollY() > 0 ? scrollY / maxScrollY() : 0f);
        }
    }

    // ------------------------------------------------------------ ZoomScrollView 钩子

    @Override
    protected float contentHeightZ1() {
        if (!ready || doc == null) return viewH;
        return topPadBase + topInset + doc.lineCount() * lineHeight + botPad;
    }

    @Override
    protected float contentWidthZ1() {
        return viewW;
    }

    @Override
    protected boolean contentReady() {
        return ready;
    }

    @Override
    protected int backgroundColor() {
        if (night) return 0xFF0F1216;
        if (paper) return ReaderPaper.BG;
        return themeColor(R.attr.pageBg, 0xFFF2F6FC);
    }

    @Override
    protected void onNightChanged() {
        invalidate();
    }

    @Override
    protected void onPaperChanged() {
        invalidate();
    }

    @Override
    protected void onDrawContent(Canvas canvas) {
        hintPaint.setColor(night ? 0xFF888888 : (paper ? ReaderPaper.SUB : 0xFF888888));
        if (!ready) {
            String msg = errorMessage != null ? errorMessage
                    : text(R.string.txt_loading, loadPercent);
            canvas.drawText(msg, viewW / 2f, viewH / 2f, hintPaint);
            return;
        }
        if (doc == null) return;

        textPaint.setTextSize(fontPx());
        textPaint.setTypeface(baseTypeface());
        textPaint.setColor(night ? 0xFFD6D6D6 : (paper ? ReaderPaper.TEXT : 0xFF222222));

        float top = topPadBase + topInset;
        float visibleTop = scrollY / zoom;
        float visibleBottom = (scrollY + viewH) / zoom;
        int first = (int) Math.floor((visibleTop - top) / lineHeight) - 1;
        int last = (int) Math.ceil((visibleBottom - top) / lineHeight) + 1;
        if (first < 0) first = 0;
        if (last > doc.lineCount() - 1) last = doc.lineCount() - 1;

        float baselineOffset = -textPaint.ascent();
        final int qLen = searchQuery.length();
        for (int i = first; i <= last; i++) {
            String line = TextCompat.sanitize(doc.lineText(i));
            if (line.isEmpty()) continue;
            float lineTop = top + i * lineHeight;
            if (qLen > 0 && searchStarts.length > 0) {
                drawLineSearchHighlights(canvas, line, doc.lineStartChar(i), doc.lineEndChar(i),
                        lineTop, qLen);
            }
            canvas.drawText(line, pad, lineTop + baselineOffset, textPaint);
        }

        // 内容末尾留一点提示，避免最后一行紧贴屏幕底
        if (last == doc.lineCount() - 1) {
            hintPaint.setColor(night ? 0xFF666666 : (paper ? ReaderPaper.SUB : 0xFFAAAAAA));
            hintPaint.setTextSize(13 * getResources().getDisplayMetrics().density);
            hintPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(text(doc.isTruncated() ? R.string.txt_truncated : R.string.txt_end),
                    viewW / 2f,
                    top + doc.lineCount() * lineHeight
                            + 20 * getResources().getDisplayMetrics().density,
                    hintPaint);
        }
    }

    /** 给一行里的搜索命中画底色（当前命中橙色，其余黄色）。 */
    private void drawLineSearchHighlights(Canvas canvas, String line, int lineStart, int lineEnd,
                                          float lineTop, int qLen) {
        int idx = firstOverlap(lineStart, qLen);
        while (idx < searchStarts.length) {
            int ms = searchStarts[idx];
            if (ms >= lineEnd) break;
            int me = ms + qLen;
            if (me > lineStart) {
                int ls = Math.max(ms, lineStart) - lineStart;
                int le = Math.min(me, lineEnd) - lineStart;
                if (ls < 0) ls = 0;
                if (le > line.length()) le = line.length();
                if (le > ls) {
                    float x1 = pad + textPaint.measureText(line, 0, ls);
                    float x2 = pad + textPaint.measureText(line, 0, le);
                    searchPaint.setColor(idx == activeSearch
                            ? (night ? 0x99FF9800 : 0xCCFFA726)
                            : (night ? 0x66FFD54F : 0x80FFE082));
                    canvas.drawRect(x1, lineTop, x2, lineTop + lineHeight, searchPaint);
                }
            }
            idx++;
        }
    }

    /** 第一个「结束位置 > lineStart」的命中下标（searchStarts 按升序）。 */
    private int firstOverlap(int lineStart, int qLen) {
        int lo = 0;
        int hi = searchStarts.length - 1;
        int ans = searchStarts.length;
        int need = lineStart - qLen + 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (searchStarts[mid] >= need) {
                ans = mid;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }
        if (ans > 0 && searchStarts[ans - 1] + qLen > lineStart) return ans - 1;
        return ans;
    }

    /** 取本应用字符串；headless 探针用系统 Context，取不到时兜底。 */
    private String text(int resId, Object... args) {
        try {
            return (args == null || args.length == 0)
                    ? getContext().getString(resId)
                    : getContext().getString(resId, args);
        } catch (Throwable t) {
            return "…";
        }
    }

}
