package com.QingYue.viewer;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * 阅读页的「⋯」浮层面板（v2.6.7 从 ReaderActivity 抽出来）。
 *
 * 职责只有一件：把「图标 + 标题 + 一句说明」的行摆进面板，并负责遮罩的淡入淡出。
 *
 * <p>面板本身是 {@link ScrollView}（v2.9.5 改，v2.9.9sp2 恢复右上角悬浮小窗并保留滚动）：PDF 模式下有 8 项，在 600dp 高的机器上
 * 加起来超过一屏，之前的 wrap_content LinearLayout 会被父布局直接裁掉，
 * 最后一项只剩半个字，而且滑不动、点不到。</p>
 * 至于有哪些行、点了做什么，由调用方（ReaderActivity）决定 —— 那边只负责
 * 按当前文档类型列菜单项，不再夹杂 View 构建代码。
 */
final class ReaderMorePanel {

    /** 一行菜单项。 */
    static final class Row {
        final int icon;
        final String label;
        final String hint;
        /** 危险操作（关闭文档）用红色。 */
        final boolean danger;
        /** 当前生效的选项（适应宽度在 100% 时）用强调色标出。 */
        final boolean active;
        final Runnable action;

        Row(int icon, String label, String hint, boolean danger, boolean active, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.hint = hint;
            this.danger = danger;
            this.active = active;
            this.action = action;
        }
    }

    private static final int DANGER = 0xFFE0524D;

    private final Activity host;
    /** 外层滚动容器：只负责「放不下时能滚」和显隐。 */
    private final ScrollView panel;
    /** 真正装行的容器。行要加在这里，不能加到 ScrollView 上（它只允许一个子 View）。 */
    private final LinearLayout content;
    private final View scrim;

    ReaderMorePanel(Activity host, ScrollView panel, LinearLayout content, View scrim) {
        this.host = host;
        this.panel = panel;
        this.content = content;
        this.scrim = scrim;
    }

    boolean isShowing() {
        return panel != null && panel.getVisibility() == View.VISIBLE;
    }

    void show(List<Row> rows) {
        if (panel == null || rows == null) return;
        content.removeAllViews();
        for (Row row : rows) addRow(row);
        // 每次打开都从顶部开始：上次滚到一半关掉，再打开不该停在中间
        panel.scrollTo(0, 0);
        scrim.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(150).start();
        // 右上角悬浮小窗：从上方轻微下落并淡入
        float d = host.getResources().getDisplayMetrics().density;
        panel.setVisibility(View.VISIBLE);
        panel.setAlpha(0f);
        panel.setTranslationY(-10 * d);
        panel.animate().alpha(1f).translationY(0f).setDuration(160).start();
    }

    void hide() {
        if (panel == null || panel.getVisibility() != View.VISIBLE) return;
        scrim.animate().cancel();
        panel.animate().cancel();
        scrim.setAlpha(1f);
        panel.setAlpha(1f);
        panel.setTranslationY(0f);
        scrim.setVisibility(View.GONE);
        panel.setVisibility(View.GONE);
    }

    private void addRow(final Row item) {
        float d = host.getResources().getDisplayMetrics().density;
        int padH = (int) (18 * d);

        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight((int) (56 * d));
        row.setPadding(padH, (int) (8 * d), padH, (int) (8 * d));
        android.util.TypedValue tv = new android.util.TypedValue();
        if (host.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            row.setBackgroundResource(tv.resourceId);
        }

        int accent = ThemeColors.resolve(host, android.R.attr.colorAccent, 0xFF1565C0);

        ImageView icon = new ImageView(host);
        icon.setLayoutParams(new LinearLayout.LayoutParams((int) (18 * d), (int) (18 * d)));
        icon.setImageResource(item.icon);
        icon.setColorFilter(item.danger ? DANGER
                : (item.active ? accent
                        : ThemeColors.resolve(host, android.R.attr.textColorSecondary, 0xFF7A8394)));

        LinearLayout texts = new LinearLayout(host);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = (int) (18 * d);
        texts.setLayoutParams(tlp);

        TextView title = new TextView(host);
        title.setText(item.label);
        title.setTextSize(14f);
        title.setIncludeFontPadding(false);
        title.setTextColor(item.danger ? DANGER
                : (item.active ? accent
                        : ThemeColors.resolve(host, android.R.attr.textColorPrimary, 0xFF1B1F26)));
        texts.addView(title);

        if (item.hint != null && item.hint.length() > 0) {
            TextView sub = new TextView(host);
            sub.setText(item.hint);
            sub.setTextSize(11.5f);
            sub.setIncludeFontPadding(false);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = (int) (3 * d);
            sub.setLayoutParams(slp);
            sub.setTextColor(ThemeColors.resolve(host, android.R.attr.textColorSecondary, 0xFF7A8394));
            texts.addView(sub);
        }

        row.addView(icon);
        row.addView(texts);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hide();
                if (item.action != null) item.action.run();
            }
        });
        content.addView(row);
    }

    /** 让调用方少写点样板：直接收 (icon, label, hint, action)。 */
    static Row row(int icon, String label, String hint, Runnable action) {
        return new Row(icon, label, hint, false, false, action);
    }
}
