package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Toast;

import java.util.List;

/**
 * 书签相关的三个弹窗（v2.12.1 从 ReaderActivity 抽出）：切换当前页书签、
 * 输入书签名称、书签列表（长按删除）。
 */
final class ReaderBookmarkDialogs {

    private ReaderBookmarkDialogs() {
    }

    /** 当前页有书签就删，没有就弹输入框起个名字。 */
    static void toggle(final Activity host, final Prefs prefs, final String docKey,
                       final PdfPageView pageView) {
        if (!pageView.isReady()) {
            // 静默返回会让人以为按钮坏了；这里明确说一句
            Toast.makeText(host, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        int page = pageView.currentPage();
        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
        if (Bookmarks.has(list, page)) {
            Bookmarks.remove(list, page);
            Bookmarks.save(prefs, docKey, list);
            Toast.makeText(host, R.string.bookmark_deleted, Toast.LENGTH_SHORT).show();
            return;
        }
        askName(host, prefs, docKey, page);
    }

    /**
     * 加书签：预填「第 N 页」，可以直接确定，也可以改成「第三章 傅里叶变换」这种。
     * 名称只存在本机，跟着文档的地址走（换路径就是另一份书签）。
     */
    private static void askName(final Activity host, final Prefs prefs, final String docKey,
                                final int page) {
        final EditText edit = new EditText(host);
        edit.setText(host.getString(R.string.bookmark_page_default, page + 1));
        edit.setSelectAllOnFocus(true);
        edit.setSingleLine(true);
        new AlertDialog.Builder(host)
                .setTitle(R.string.bookmark_name_title)
                .setView(edit)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String name = edit.getText() == null ? "" : edit.getText().toString().trim();
                        if (name.isEmpty()) {
                            name = host.getString(R.string.bookmark_page_default, page + 1);
                        }
                        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
                        Bookmarks.add(list, page, name);
                        Bookmarks.save(prefs, docKey, list);
                        Toast.makeText(host, R.string.bookmark_added, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 书签列表：点一条跳过去，长按删除。 */
    static void showList(final Activity host, final Prefs prefs, final String docKey,
                         final PdfPageView pageView) {
        final List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
        if (list.isEmpty()) {
            Toast.makeText(host, R.string.bookmark_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Bookmarks.Mark m = list.get(i);
            String name = m.name.isEmpty()
                    ? host.getString(R.string.bookmark_page_default, m.page + 1) : m.name;
            // 页码用全角空格对齐，长名称会被列表项自己省略
            items[i] = (m.page + 1) + "\u3000" + name;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(host,
                android.R.layout.simple_list_item_1, items);
        final AlertDialog dlg = new AlertDialog.Builder(host)
                .setTitle(R.string.bookmark_list)
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        pageView.jumpToPage(list.get(which).page);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dlg.show();
        // setAdapter 的列表没法直接挂长按，拿到内部的 ListView 自己接
        dlg.getListView().setOnItemLongClickListener(
                new AdapterView.OnItemLongClickListener() {
                    @Override
                    public boolean onItemLongClick(AdapterView<?> parent,
                                                   View view, int position, long id) {
                        if (position < 0 || position >= list.size()) return false;
                        confirmDelete(host, prefs, docKey, dlg, list.get(position));
                        return true;
                    }
                });
    }

    private static void confirmDelete(final Activity host, final Prefs prefs, final String docKey,
                                      final AlertDialog owner, final Bookmarks.Mark mark) {
        String name = mark.name.isEmpty()
                ? host.getString(R.string.bookmark_page_default, mark.page + 1) : mark.name;
        new AlertDialog.Builder(host)
                .setTitle(R.string.bookmark_delete_title)
                .setMessage(host.getString(R.string.bookmark_delete_msg, name))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
                        Bookmarks.remove(list, mark.page);
                        Bookmarks.save(prefs, docKey, list);
                        if (owner != null) owner.dismiss();
                        Toast.makeText(host, R.string.bookmark_deleted,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
