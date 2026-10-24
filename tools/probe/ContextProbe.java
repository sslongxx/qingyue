package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.os.Looper;

import java.lang.reflect.Method;

/**
 * 能力探针：app_process 里能否拿到一个可用的 Context。
 *
 * 用途：若能拿到 Context，就能在**不安装 App、不申请权限**的前提下
 * 实例化真实的 View、measure/layout、dispatchTouchEvent、draw 到 Bitmap，
 * 从而对 docx 渲染与手势做 headless 的可视化验证。
 */
public final class ContextProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) {
        try {
            say("myLooper() before = " + Looper.myLooper());
            // systemMain() 内部会创建 Handler，因此主线程必须先有 Looper
            if (Looper.myLooper() == null) {
                Looper.prepareMainLooper();
                say("Looper.prepareMainLooper() done");
            }
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method systemMain = at.getMethod("systemMain");
            Object thread = systemMain.invoke(null);
            say("ActivityThread.systemMain() = " + thread);

            Method getSystemContext = at.getMethod("getSystemContext");
            Context ctx = (Context) getSystemContext.invoke(thread);
            say("getSystemContext() = " + ctx);

            if (ctx != null) {
                say("packageName = " + ctx.getPackageName());
                say("density     = " + ctx.getResources().getDisplayMetrics().density);
                say("widthPixels = " + ctx.getResources().getDisplayMetrics().widthPixels);
                say("sdkInt      = " + android.os.Build.VERSION.SDK_INT);
            }
            say("CONTEXT_PROBE=OK");
        } catch (Throwable t) {
            say("CONTEXT_PROBE=FAILED");
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            say(sw.toString());
        }
    }
}
