package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * PDF 内置大纲（文档目录）控制器：后台解析、缓存、弹出可跳转的目录列表。
 * 解析只在文件路径可用时进行；失败/没有大纲就安静地不显示「文档目录」入口。
 */
final class ReaderPdfOutline {

    private final Activity host;
    private final PdfPageView pageView;
    private List<PdfOutline.Entry> entries;
    private int seq;

    ReaderPdfOutline(Activity host, PdfPageView pageView) {
        this.host = host;
        this.pageView = pageView;
    }

    void reset() {
        seq++;
        entries = null;
    }

    void load(final File file) {
        if (file == null) return;
        final int mySeq = ++seq;
        BackgroundLoad.load("pdf-outline", new BackgroundLoad.Job<List<PdfOutline.Entry>>() {
            @Override
            public List<PdfOutline.Entry> run() {
                return PdfOutline.load(file);
            }
        }, new BackgroundLoad.Done<List<PdfOutline.Entry>>() {
            @Override
            public void run(List<PdfOutline.Entry> value) {
                if (mySeq != seq) return;
                entries = value;
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                if (mySeq != seq) return;
                entries = null;
            }
        }, new BackgroundLoad.Poster() {
            @Override
            public void post(Runnable r) {
                host.runOnUiThread(r);
            }
        }, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return !host.isFinishing() && !host.isDestroyed();
            }
        });
    }

    boolean hasEntries() {
        return entries != null && !entries.isEmpty();
    }

    void show() {
        if (!pageView.isReady()) {
            Toast.makeText(host, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (entries == null || entries.isEmpty()) {
            Toast.makeText(host, R.string.no_outline, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[entries.size()];
        int checked = -1;
        int currentPage = pageView.currentPage();
        for (int i = 0; i < entries.size(); i++) {
            PdfOutline.Entry e = entries.get(i);
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < e.depth && k < 6; k++) sb.append("    ");
            sb.append(e.title);
            if (e.page < 0) sb.append("  (无可跳转页)");
            items[i] = sb.toString();
            if (e.page >= 0 && e.page <= currentPage) checked = i;
        }
        new AlertDialog.Builder(host)
                .setTitle(R.string.pdf_outline)
                .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        PdfOutline.Entry e = entries.get(which);
                        if (e.page >= 0) pageView.jumpToPage(e.page);
                        d.dismiss();
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }
}
