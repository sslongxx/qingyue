package com.QingYue.viewer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;

/**
 * 主题取色（v2.6.7 抽出）。
 *
 * 首页、阅读页、以及各阅读视图都要取"当前主题里的颜色"，以前三处各写了一份，
 * 而且踩过同一个坑：`resolveAttribute()` 拿到的 `tv.data` 对 ColorStateList 类型的属性
 * 是**资源 ID**（0x0106xxxx），当 ARGB 用 alpha 只有 1/255，画出来等于全透明
 * （v2.6.0 的 ⋯ 面板文字就是这样"消失"的）。
 *
 * 所以统一用 `obtainStyledAttributes` + `getColorStateList()`，只留这一份实现。
 */
public final class ThemeColors {

    private ThemeColors() {
    }

    /** 取主题属性对应的颜色；取不到时用 fallback。 */
    public static int resolve(Context context, int attr, int fallback) {
        if (context == null) return fallback;
        try {
            TypedArray a = context.getTheme().obtainStyledAttributes(new int[]{attr});
            try {
                ColorStateList csl = a.getColorStateList(0);
                if (csl != null) return csl.getDefaultColor();
                return a.getColor(0, fallback);
            } finally {
                a.recycle();
            }
        } catch (Throwable t) {
            return fallback;
        }
    }
}
