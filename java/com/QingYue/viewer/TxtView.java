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

    /** 跳到某个字符偏移所在的行（EPUB 目录跳章用）。 */
    public void jumpToCharOffset(int charOffset) {
        if (!ready || doc == null) return;
        int line = doc.lineAtChar(Math.max(0, charOffset));
        float contentY = topPadBase + topInset + line * lineHeight;
        scrollToY(contentY * zoom);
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
        return themeColor(R.attr.pageBg, night ? 0xFF0F1216 : 0xFFF2F6FC);
    }

    @Override
    protected void onNightChanged() {
        invalidate();
    }

    @Override
    protected void onDrawContent(Canvas canvas) {
        if (!ready) {
            String msg = errorMessage != null ? errorMessage
                    : text(R.string.txt_loading, loadPercent);
            canvas.drawText(msg, viewW / 2f, viewH / 2f, hintPaint);
            return;
        }
        if (doc == null) return;

        textPaint.setTextSize(fontPx());
        textPaint.setTypeface(baseTypeface());
        textPaint.setColor(night ? 0xFFD6D6D6 : 0xFF222222);

        float top = topPadBase + topInset;
        float visibleTop = scrollY / zoom;
        float visibleBottom = (scrollY + viewH) / zoom;
        int first = (int) Math.floor((visibleTop - top) / lineHeight) - 1;
        int last = (int) Math.ceil((visibleBottom - top) / lineHeight) + 1;
        if (first < 0) first = 0;
        if (last > doc.lineCount() - 1) last = doc.lineCount() - 1;

        float baselineOffset = -textPaint.ascent();
        for (int i = first; i <= last; i++) {
            String line = TextCompat.sanitize(doc.lineText(i));
            if (line.isEmpty()) continue;
            canvas.drawText(line, pad, top + i * lineHeight + baselineOffset, textPaint);
        }

        // 内容末尾留一点提示，避免最后一行紧贴屏幕底
        if (last == doc.lineCount() - 1) {
            hintPaint.setColor(night ? 0xFF666666 : 0xFFAAAAAA);
            hintPaint.setTextSize(13 * getResources().getDisplayMetrics().density);
            hintPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(text(doc.isTruncated() ? R.string.txt_truncated : R.string.txt_end),
                    viewW / 2f,
                    top + doc.lineCount() * lineHeight
                            + 20 * getResources().getDisplayMetrics().density,
                    hintPaint);
        }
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
