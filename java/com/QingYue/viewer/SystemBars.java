package com.QingYue.viewer;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/**
 * 系统栏（状态栏 / 导航栏 / 刘海）的高度，以及系统栏图标的深浅色。
 *
 * <p><b>为什么需要这个类</b>：{@code targetSdk 35} 起，Android 15+ 会强制应用
 * edge-to-edge —— 窗口铺满整屏，系统不再替我们躲开状态栏和手势条。这个项目零依赖、
 * 没有 AndroidX，所以自己读 insets，把原本靠 XML 留白的位置补上系统栏高度。</p>
 *
 * <p><b>只在需要时生效</b>：Android 14 及以下仍是传统行为（系统已经给窗口加过 padding），
 * 这时如果再手动加一次就会双倍留白。判断条件是 {@code SDK_INT >= 35} ——
 * 本应用 targetSdk 36，满足 Android 15+ 强制 edge-to-edge 的前提。</p>
 *
 * <p><b>图标颜色也要管</b>：edge-to-edge 之后状态栏背景是透明的，露出的是页面底色。
 * 日间是浅色底，必须让系统把图标画成深色（LIGHT 标志），否则时间、电量会糊成一片白。</p>
 *
 * <p>读不到（监听没触发、ROM 异常）时回调 {@code (0, 0)}，布局保持原样：
 * 顶栏可能贴得高一点，但不会错位。</p>
 */
final class SystemBars {

    interface Listener {
        void onBars(int top, int bottom);
    }

    private SystemBars() {
    }

    /** 当前系统是否处在「强制 edge-to-edge、需要自己躲系统栏」的状态。 */
    static boolean needsManualInset() {
        return Build.VERSION.SDK_INT >= 35;
    }

    static void listen(Activity a, final Listener l) {
        if (a == null || l == null) return;
        if (!needsManualInset()) {
            l.onBars(0, 0);
            return;
        }
        try {
            final View decor = a.getWindow().getDecorView();
            decor.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int top = 0;
                    int bottom = 0;
                    try {
                        if (Build.VERSION.SDK_INT >= 30) {
                            android.graphics.Insets i = insets.getInsets(
                                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                            top = i.top;
                            bottom = i.bottom;
                        } else {
                            top = insets.getSystemWindowInsetTop();
                            bottom = insets.getSystemWindowInsetBottom();
                        }
                    } catch (Throwable ignored) {
                        // 某些 ROM 的 insets 对象不完整，退回 (0,0) 比抛异常好
                    }
                    l.onBars(top, bottom);
                    return insets;
                }
            });
            decor.requestApplyInsets();
        } catch (Throwable t) {
            l.onBars(0, 0);
        }
    }

    /**
     * 系统栏图标用深色（{@code light=true}）还是浅色。
     *
     * <p>日间主题是浅色底，图标要用深色；夜间反过来。不设置的话，系统默认按「深色底」
     * 处理，在浅色页面上就是白字白底。</p>
     */
    static void lightIcons(Activity a, boolean light) {
        if (a == null || !needsManualInset()) return;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = a.getWindow().getDecorView().getWindowInsetsController();
                if (c != null) {
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(light ? mask : 0, mask);
                }
            } else if (Build.VERSION.SDK_INT >= 23) {
                View decor = a.getWindow().getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (light) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
            // 个别 ROM 的 InsetsController 会抛，忽略即可（图标颜色不对不等于不能用）
        }
    }
}
