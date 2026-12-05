package com.QingYue.viewer.probe;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.QingYue.viewer.PdfPageView;

import java.io.File;

/**
 * PDF 滚动/页码探针：验证页码跟随滚动（倍率按文件记忆依赖 SharedPreferences，
 * app_process 的系统 Context 没有 data 目录，无法在这里测，只能真机验证）。
 *
 * 用法： run_probe.sh ...PdfScrollProbe <in.pdf>
 */
public final class PdfScrollProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static final class ProbePdf extends PdfPageView {
        ProbePdf(Context c) {
            super(c);
        }

        @Override
        protected Typeface baseTypeface() {
            for (String p : new String[]{"/system/fonts/NotoSansCJK-Regular.ttc",
                    "/system/fonts/Roboto-Regular.ttf"}) {
                if (new File(p).exists()) {
                    try {
                        return Typeface.createFromFile(p);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return null;
        }
    }

    private static ProbePdf view;
    private static int step;
    private static long openedAt;
    private static boolean scanAll;

    public static void main(String[] args) throws Exception {
        say("START");
        scanAll = args.length > 1 && "scan".equals(args[1]);
        Context ctx;
        try {
            ctx = Boot.context();
            say("CONTEXT " + ctx);
        } catch (Throwable t) {
            say("BOOT_FAILED " + t);
            System.exit(2);
            return;
        }
        view = new ProbePdf(ctx);
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 1400);
        openedAt = System.currentTimeMillis();
        view.openFile(new File(args[0]));
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                ready(0);
            }
        }, 400);
        Looper.loop();
    }

    private static void ready(final int attempt) {
        if (view.pageCount() > 0) {
            say("PAGES=" + view.pageCount() + " READY_MS=" + (System.currentTimeMillis() - openedAt));
            say("after-init currentPage=" + view.currentPage());
            test();
            return;
        }
        if (attempt > 100) {
            say("PDF_SCROLL_PROBE_RESULT=FAIL(timeout)");
            System.exit(1);
        }
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                ready(attempt + 1);
            }
        }, 100);
    }

    private static void test() {
        int last = view.pageCount() - 1;
        view.jumpToPage(100);
        say("jump(100) -> " + view.currentPage());
        view.scrollToY(0);
        say("scroll top -> " + view.currentPage());
        view.scrollToY(view.totalContentHeight() * 0.5f);
        say("scroll middle -> " + view.currentPage());
        view.scrollToY(view.totalContentHeight());
        say("scroll bottom -> " + view.currentPage() + " (expect " + last + ")");
        view.jumpToPage(last);
        say("jump(last) -> " + view.currentPage());
        boolean ok = view.currentPage() == last;
        if (scanAll) {
            long t0 = System.currentTimeMillis();
            for (int i = 0; i < view.pageCount(); i++) {
                view.openPageAndCloseForTiming(i);
            }
            say("ALL_PAGES_MS=" + (System.currentTimeMillis() - t0)
                    + " (旧版启动时会做这一步)");
        }
        say("PDF_SCROLL_PROBE_RESULT=" + (ok ? "OK" : "FAIL"));
        System.exit(ok ? 0 : 1);
    }
}
