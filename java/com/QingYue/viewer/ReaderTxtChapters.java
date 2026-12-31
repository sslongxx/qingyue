package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * TXT 章节目录控制器（v2.12.0 从 ReaderActivity 抽出）。
 *
 * <p>排版完成后在后台识别章节标题，缓存结果；点「更多 → 章节目录」时
 * 弹出单选列表，当前章节高亮，点一条跳到对应字符偏移。</p>
 */
final class ReaderTxtChapters {

    private final Activity host;
    private final TxtView txtView;
    private List<TxtChapters.Chapter> chapters;
    private boolean loaded;
    private int seq;

    ReaderTxtChapters(Activity host, TxtView txtView) {
        this.host = host;
        this.txtView = txtView;
    }

    /** 切换文档时重置状态（进行中的后台任务按 seq 作废）。 */
    void reset() {
        seq++;
        chapters = null;
        loaded = false;
    }

    void loadIfNeeded() {
        if (loaded) return;
        final TxtDocument doc = txtView.documentNow();
        if (doc == null) return;
        final int mySeq = ++seq;
        BackgroundLoad.load("txt-chapters",
                new BackgroundLoad.Job<List<TxtChapters.Chapter>>() {
                    @Override
                    public List<TxtChapters.Chapter> run() {
                        return doc.detectChapters();
                    }
                },
                new BackgroundLoad.Done<List<TxtChapters.Chapter>>() {
                    @Override
                    public void run(List<TxtChapters.Chapter> value) {
                        if (mySeq != seq) return;
                        chapters = value;
                        loaded = true;
                    }
                },
                new BackgroundLoad.Done<Exception>() {
                    @Override
                    public void run(Exception e) {
                        if (mySeq != seq) return;
                        chapters = new ArrayList<TxtChapters.Chapter>();
                        loaded = true;
                    }
                },
                new BackgroundLoad.Poster() {
                    @Override
                    public void post(Runnable r) {
                        host.runOnUiThread(r);
                    }
                },
                new BackgroundLoad.Alive() {
                    @Override
                    public boolean get() {
                        return !host.isFinishing() && !host.isDestroyed();
                    }
                });
    }

    void show() {
        if (!txtView.isReady()) {
            Toast.makeText(host, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (chapters == null || chapters.isEmpty()) {
            Toast.makeText(host, R.string.no_chapters, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[chapters.size()];
        for (int i = 0; i < items.length; i++) {
            items[i] = (i + 1) + ". " + chapters.get(i).title;
        }
        int offset = txtView.currentCharOffset();
        int current = 0;
        for (int i = 0; i < chapters.size(); i++) {
            if (chapters.get(i).charOffset <= offset) current = i;
            else break;
        }
        new AlertDialog.Builder(host)
                .setTitle(R.string.chapter_toc)
                .setSingleChoiceItems(items, current, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        txtView.jumpToCharOffset(chapters.get(which).charOffset);
                        d.dismiss();
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }
}
