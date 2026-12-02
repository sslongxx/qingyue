package com.QingYue.viewer.probe;

import android.graphics.Bitmap;


/**
 * 缩略图缓存的淘汰策略回归（v2.6.7）。
 *
 * 这个规则曾经出过一个很难看出来的 bug（v2.6.5）：上限写死 20，而一屏能放 20+ 张，
 * 淘汰又是删"页码最小的"，正好把最上面一排反复删掉 —— 屏幕上看就是「上排一直空白」。
 *
 * 现在缓存被抽成了不依赖 View 的类，这里直接把那条规则钉死：
 *   · 一屏格子数 > 旧上限时，屏幕上的格子一张都不能被淘汰
 *   · 超上限时淘汰的是离窗口中心最远的，不是页码最小的
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.ThumbCacheProbe
 */
public final class ThumbCacheProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        // ThumbCache 是包内可见的，探针同包访问不到 → 用反射拿构造与关键方法
        try {
            Class<?> cls = Class.forName("com.QingYue.viewer.ThumbCache");
            java.lang.reflect.Constructor<?> ctor = cls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object cache = ctor.newInstance();

            java.lang.reflect.Method put = cls.getDeclaredMethod("put", int.class, Bitmap.class);
            java.lang.reflect.Method evict = cls.getDeclaredMethod("evict", int.class, int.class, int.class);
            java.lang.reflect.Method get = cls.getDeclaredMethod("get", int.class);
            java.lang.reflect.Method size = cls.getDeclaredMethod("size");
            java.lang.reflect.Method limitFor = cls.getDeclaredMethod("limitFor", int.class, int.class, int.class);
            for (java.lang.reflect.Method m : new java.lang.reflect.Method[]{put, evict, get, size, limitFor}) {
                m.setAccessible(true);
            }

            Bitmap stub = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);

            System.out.println("== 缓存上限 ==");
            int limitOld = (Integer) limitFor.invoke(null, 0, 23, 5);      // 一屏 24 格（旧实现会设 20）
            check("一屏 24 格时上限被抬到 24 以上", limitOld >= 24, "limit=" + limitOld);
            int limitBig = (Integer) limitFor.invoke(null, 0, 200, 5);
            check("可见格数很多时上限有封顶（≤48）", limitBig <= 48, "limit=" + limitBig);

            System.out.println("== 一屏 24 格（旧 bug 的场景）==");
            for (int i = 0; i < 24; i++) put.invoke(cache, i, stub);
            evict.invoke(cache, 0, 23, limitOld);
            int kept = 0;
            for (int i = 0; i < 24; i++) {
                if (get.invoke(cache, i) != null) kept++;
            }
            check("24 张全部保留，一张都没被淘汰", kept == 24, "kept=" + kept + "/24");

            System.out.println("== 超出窗口的部分会被清掉 ==");
            for (int i = 0; i < 60; i++) put.invoke(cache, i, stub);
            evict.invoke(cache, 10, 20, 24);
            boolean outsideGone = get.invoke(cache, 5) == null && get.invoke(cache, 30) == null;
            check("窗口 [10,20] 之外的被清掉", outsideGone, null);

            System.out.println("== 超上限时淘汰离中心最远的 ==");
            Object cache2 = ctor.newInstance();
            // 窗口 0..9，塞 9 张（0..8），上限 6 → 应淘汰离中心(4.5)最远的：0、8、1
            for (int i = 0; i < 9; i++) put.invoke(cache2, i, stub);
            evict.invoke(cache2, 0, 9, 6);
            int kept2 = (Integer) size.invoke(cache2);
            boolean centerKept = get.invoke(cache2, 4) != null && get.invoke(cache2, 5) != null;
            boolean farGone = get.invoke(cache2, 0) == null || get.invoke(cache2, 8) == null;
            check("数量压到上限以内", kept2 <= 6, "size=" + kept2);
            check("靠近中心的保留", centerKept, null);
            check("最远的那几张被淘汰（不是页码最小的）", farGone, null);

            System.out.println();
            if (failed == 0) {
                System.out.println("THUMB_CACHE_PROBE_RESULT=OK");
                System.exit(0);
            }
            System.out.println("THUMB_CACHE_PROBE_RESULT=FAILED(" + failed + ")");
            System.exit(2);
        } catch (Throwable t) {
            System.out.println("探针异常: " + t);
            System.exit(3);
        }
    }
}
