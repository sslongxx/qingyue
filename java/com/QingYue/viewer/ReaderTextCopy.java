package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.os.Build;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * DOCX / PPTX 的复制文字交互（v2.12.1 从 ReaderActivity 抽出）：
 * 点段落弹窗复制本段、⋯ → 复制全文、写剪贴板。
 */
final class ReaderTextCopy {

    private ReaderTextCopy() {
    }

    /** 点某一段：弹窗显示整段文字（可选中），「复制」写进剪贴板。 */
    static void showParagraph(final Activity host, final DocxModel model, int idx) {
        if (model == null) return;
        List<DocxModel.Para> paras = model.flattenParas();
        if (idx < 0 || idx >= paras.size()) return;
        final String txt = DocxText.paraText(paras.get(idx));
        if (txt.trim().length() == 0) {
            Toast.makeText(host, R.string.copy_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        float d = host.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(host);
        tv.setText(txt);
        tv.setTextIsSelectable(true);
        tv.setTextSize(16);
        tv.setLineSpacing(0f, 1.15f);
        int pad = (int) (18 * d);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(host);
        sv.addView(tv, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 固定高度上限：长段落自己滚，按钮不会被顶出屏幕
        int maxH = Math.max((int) (120 * d),
                (int) (host.getResources().getDisplayMetrics().heightPixels * 0.6f));
        sv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        new AlertDialog.Builder(host)
                .setTitle(host.getString(R.string.para_title, idx + 1))
                .setView(sv)
                .setPositiveButton(R.string.copy_para, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int w) {
                        toClipboard(host, txt);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** ⋯ → 复制全文：整篇（含表格里的段落）一次复制。 */
    static void copyAll(final Activity host, DocxModel model) {
        if (model == null) return;
        String all = DocxText.allText(model);
        if (all.trim().length() == 0) {
            Toast.makeText(host, R.string.copy_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        toClipboard(host, all);
    }

    private static void toClipboard(Activity host, String text) {
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Activity.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(host.getString(R.string.app_name), text));
        }
        // Android 13+ 系统自己会弹「已复制」，再弹自己的就重了
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(host, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }
}
