package com.sslongxxpdf.viewer.probe;

import android.os.Handler;
import android.os.Looper;

/**
 * 环境对照探针：什么都不做，只让进程活 5 秒并每 500ms 打一次点。
 *
 * 目的：判断"app_process 子进程是不是活久了就会被外部杀掉"。
 * 如果这个空转探针也会中途被 KILL，那 headless 长时验证在本环境就不可靠，
 * 相关结论只能靠短时探针 + 真机。
 */
public final class SleepProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) {
        final long total = args.length > 0 ? Long.parseLong(args[0]) : 5000L;
        Boot.contextSafe();
        say("SLEEP_START total=" + total + "ms");

        Handler h = new Handler(Looper.myLooper());
        for (long t = 500; t < total; t += 500) {
            final long at = t;
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    say("  t=" + at + "ms alive");
                }
            }, t);
        }
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                say("SLEEP_DONE");
                Looper.myLooper().quitSafely();
            }
        }, total);
        Looper.loop();
        say("SLEEP_EXIT_CLEAN");
        System.exit(0);
    }
}
