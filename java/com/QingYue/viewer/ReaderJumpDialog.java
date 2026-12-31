package com.QingYue.viewer;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;

/**
 * 跳转页码对话框（v2.9.9sp2，v2.12.1 从 ReaderActivity 抽出）。
 *
 * <p>一行「页码 / 总页数 + 跳转」的紧凑卡片；输入不合法时在卡片内就地显示红字，
 * 不弹 Toast（Android 16 的 Toast 会排队，连点后旧提示滞留很久）。</p>
 */
final class ReaderJumpDialog {

    private ReaderJumpDialog() {
    }

    static void show(final Activity host, final PdfPageView pageView) {
        if (pageView.pageCount() <= 0) return;
        final int total = pageView.pageCount();
        final Dialog dlg = new Dialog(host);
        // 用 Activity 的 Context 解析布局：对话框自带的主题里没有 cardBg / subText 这些自定义属性
        View content = LayoutInflater.from(host).inflate(R.layout.dialog_jump, null);
        dlg.setContentView(content);
        final EditText edit = (EditText) content.findViewById(R.id.jumpInput);
        TextView totalView = (TextView) content.findViewById(R.id.jumpTotal);
        final TextView error = (TextView) content.findViewById(R.id.jumpError);
        totalView.setText(host.getString(R.string.jump_total, total));
        edit.setText(String.valueOf(pageView.currentPage() + 1));
        edit.setSelectAllOnFocus(true);

        final Runnable submit = new Runnable() {
            @Override
            public void run() {
                int p;
                try {
                    p = Integer.parseInt(edit.getText().toString().trim());
                } catch (Exception e) {
                    p = -1;
                }
                if (p < 1 || p > total) {
                    error.setText(host.getString(R.string.jump_range_error, total));
                    error.setVisibility(View.VISIBLE);
                    return;
                }
                dlg.dismiss();
                pageView.jumpToPage(p - 1);
            }
        };
        content.findViewById(R.id.jumpOk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit.run();
            }
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (error.getVisibility() == View.VISIBLE) error.setVisibility(View.GONE);
            }
        });
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submit.run();
                    return true;
                }
                return false;
            }
        });
        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }
}
