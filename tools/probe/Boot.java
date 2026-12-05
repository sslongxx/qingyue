package com.QingYue.viewer.probe;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Looper;

import java.lang.reflect.Method;

/**
 * 探针引导：在 app_process 里准备好「能画图」的运行环境。
 *
 * 两个关键步骤（都实测踩过坑）：
 *  1. Looper.prepareMainLooper()：ActivityThread.systemMain() 内部会创建 Handler。
 *  2. Typeface.init()：真实应用进程由框架调用它来装载字体配置；
 *     app_process 里没人调，导致 gDefaultTypeface == nullptr，
 *     任何文字绘制都会触发 Skia 断言直接 abort（SIGABRT）。
 */
public final class Boot {

    private static Context sContext;

    private Boot() {
    }

    /** 只要 Looper（不一定要 Context）时的轻量入口，失败也不抛。 */
    public static void contextSafe() {
        try {
            context();
        } catch (Throwable t) {
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
        }
    }

    public static Context context() throws Exception {
        if (sContext != null) return sContext;
        if (Looper.myLooper() == null) {
            Looper.prepareMainLooper();
        }
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        sContext = (Context) at.getMethod("getSystemContext").invoke(thread);

        Method init = null;
        try {
            init = Typeface.class.getMethod("init");
        } catch (NoSuchMethodException e) {
            // Android 9 及更早有这个方法；部分版本已经删掉/改名，没有就算了：
            // 探针子类自己用 Typeface.createFromFile 指定字体文件，本来就不依赖默认字体。
        }
        if (init != null) {
            init.invoke(null);
        }
        return sContext;
    }
}
