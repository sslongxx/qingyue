package com.sslongxxpdf.viewer.probe;

import android.graphics.Typeface;

import java.lang.reflect.Method;

/**
 * 字体系统初始化探针：app_process 里 Typeface 的默认字体为空，
 * 任何文字渲染都会触发 Skia 断言 abort。这里探索能否手动初始化。
 */
public final class FontInitProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) {
        say("=== android.graphics.Typeface 的 init 相关静态方法 ===");
        for (Method m : Typeface.class.getDeclaredMethods()) {
            if (m.getName().toLowerCase().contains("init") && java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                say("  " + m.getName() + "(" + params(m) + ") -> " + m.getReturnType().getSimpleName());
            }
        }
        try {
            Class<?> sf = Class.forName("android.graphics.fonts.SystemFonts");
            say("=== SystemFonts 方法 ===");
            for (Method m : sf.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    say("  " + m.getName() + "(" + params(m) + ") -> " + m.getReturnType().getSimpleName());
                }
            }
        } catch (Throwable t) {
            say("  SystemFonts 不可用: " + t);
        }
        say("=== Typeface 类内静态字段 ===");
        for (java.lang.reflect.Field f : Typeface.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && f.getName().toLowerCase().contains("default")) {
                say("  " + f.getName() + " : " + f.getType().getSimpleName());
            }
        }
        say("FONT_INIT_PROBE_DONE");
    }

    private static String params(Method m) {
        StringBuilder sb = new StringBuilder();
        for (Class<?> c : m.getParameterTypes()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(c.getSimpleName());
        }
        return sb.toString();
    }
}
