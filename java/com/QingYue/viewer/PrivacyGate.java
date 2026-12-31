package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 首次启动的隐私政策确认（v2.9.6）。
 *
 * <p>为什么必须做：隐私政策里写"您点击同意"，实现里却"安装即同意"，两者不一致；
 * 而且应用商店（含国内各家的合规检测）会检查首次启动是否有隐私弹窗。
 * 没有这一步，政策写得再好也站不住。</p>
 *
 * <p>三条约束：</p>
 * <ul>
 *   <li><b>不可绕过</b>：弹窗 {@code setCancelable(false)}，返回键关不掉，
 *       只能选"同意并继续"或"不同意"；</li>
 *   <li><b>不同意就退出</b>：不能点完按钮还留在界面里；</li>
 *   <li><b>全文可读</b>：条款全文打包在 {@code res/raw}，完全本地展示，
 *       不联网、不跳浏览器（本应用没有 INTERNET 权限，跳外部浏览器会让"无联网"
 *       这句话变得可疑）。</li>
 * </ul>
 */
final class PrivacyGate {

    private PrivacyGate() {
    }

    /**
     * 「同意并继续」被点击后的回调：宿主在这之后才能申请权限、读存储（v2.9.8）。
     *
     * <p>不同的入口各接各的：首页拿它来触发首屏刷新，阅读页（从「打开方式 / 分享」冷启动时
     * 不经过首页）拿它来决定要不要继续解析文档。</p>
     */
    interface OnAgreed {
        void onAgreed();
    }

    /** 未确认过则弹出确认框。确认过的老用户直接返回，不弹窗也不回调。 */
    static void askIfNeeded(final Activity host, final Prefs prefs) {
        askIfNeeded(host, prefs, null);
    }

    /**
     * 未确认过则弹出确认框，用户点「同意并继续」时回调 {@code onAgreed}。
     *
     * <p>为什么需要回调（v2.9.8）：{@code AlertDialog.show()} 不阻塞生命周期，弹窗之后
     * 宿主的 {@code onResume()} 照样会执行。以前首启时它立刻去申请存储权限、列目录，
     * 等于用户还没点同意就已经在读存储了（Android 7–10 上系统权限框还会叠在隐私框上）。
     * 现在宿主在 {@code onResume()} 里先看 {@code prefs.privacyAccepted()}，只有这里
     * 点了同意之后才继续；点「不同意」走 {@code host.finish()}，什么都不读。</p>
     *
     * <p>注意：已经同意过的老用户不触发回调——那条路径由宿主的 {@code onResume()} 正常处理，
     * 两边都调会重复刷新一次。</p>
     */
    static void askIfNeeded(final Activity host, final Prefs prefs, final OnAgreed onAgreed) {
        if (prefs == null || prefs.privacyAccepted()) return;
        AlertDialog dlg = new AlertDialog.Builder(host)
                .setTitle(R.string.privacy_title)
                .setMessage(R.string.privacy_summary)
                .setCancelable(false)
                .setPositiveButton(R.string.privacy_agree, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        prefs.setPrivacyAccepted(true);
                        if (onAgreed != null) onAgreed.onAgreed();
                    }
                })
                .setNegativeButton(R.string.privacy_disagree, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        // 不同意就不能继续用：直接退出，不在后台留一个可用界面
                        host.finish();
                    }
                })
                .setNeutralButton(R.string.privacy_read_full, null)
                .create();
        dlg.show();
        // 手动接管中性按钮：默认实现点完会关掉对话框，用户就没法读全文了
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showChooser(host);
            }
        });
    }

    /** "查看全文"：首次启动摘要里的入口，先选看哪一份，再展示。 */
    static void showChooser(final Activity host) {
        new AlertDialog.Builder(host)
                .setTitle(R.string.privacy_read_full)
                .setItems(new CharSequence[]{
                        host.getString(R.string.privacy_policy),
                        host.getString(R.string.user_agreement)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    showText(host, R.string.privacy_policy, R.raw.privacy_policy);
                                } else {
                                    showText(host, R.string.user_agreement, R.raw.user_agreement);
                                }
                            }
                        })
                .show();
    }

    /** 设置页入口：直接展示隐私政策 / 用户协议全文。 */
    static void showPrivacyPolicy(Activity host) {
        showText(host, R.string.privacy_policy, R.raw.privacy_policy);
    }

    static void showUserAgreement(Activity host) {
        showText(host, R.string.user_agreement, R.raw.user_agreement);
    }

    /** 设置页「关于 → 开源许可」：直接展示打包进 res/raw 的 MIT 许可证。 */
    static void showLicense(Activity host) {
        showText(host, R.string.open_source_license, R.raw.license);
    }

    /** 条款全文对话框：可滚动，长文不会撑破屏幕。 */
    private static void showText(Activity host, int titleRes, int rawRes) {
        float d = host.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(host);
        tv.setText(readRaw(host, rawRes));
        tv.setTextSize(12.5f);
        tv.setLineSpacing(4 * d, 1f);
        int pad = (int) (18 * d);
        tv.setPadding(pad, (int) (12 * d), pad, pad);
        tv.setTextIsSelectable(true);

        ScrollView sv = new ScrollView(host);
        sv.addView(tv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(host)
                .setTitle(titleRes)
                .setView(sv)
                .setPositiveButton(R.string.ok, null)
                .show();
    }

    /** 读 res/raw 里的条款纯文本。失败时返回一句提示，不留空白框。 */
    private static String readRaw(Activity host, int rawRes) {
        InputStream in = null;
        try {
            in = host.getResources().openRawResource(rawRes);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return host.getString(R.string.privacy_load_failed);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
