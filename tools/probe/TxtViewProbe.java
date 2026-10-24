package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.sslongxxpdf.viewer.TxtView;

import java.io.File;
import java.io.FileOutputStream;

/**
 * TXT 阅读视图的 headless 探针：不安装、不授权，直接实例化 {@link TxtView}，
 * 等后台排版完成后按不同滚动位置出图。
 *
 * 用法： run_probe.sh ...TxtViewProbe <in.txt> <outPrefix> [宽=1080] [高=1400] [字号sp=18]
 *
 * 和 PdfViewProbe 一样是全事件驱动的：app_process 里 Looper.loop() 一旦返回进程就被杀。
 */
public final class TxtViewProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static final class ProbeTxtView extends TxtView {
        private static Typeface sTf;

        ProbeTxtView(Context c) {
            super(c);
        }

        private static Typeface tf() {
            if (sTf == null) {
                String[] cands = {
                        "/system/fonts/NotoSansCJK-Regular.ttc",
                        "/system/fonts/Roboto-Regular.ttf",
                        "/system/fonts/DroidSans.ttf",
                };
                for (String p : cands) {
                    try {
                        if (new File(p).exists()) {
                            sTf = Typeface.createFromFile(p);
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return sTf;
        }

        @Override
        protected Typeface baseTypeface() {
            return tf();
        }
    }

    private TxtView view;
    private String prefix;
    private int width = 1080;
    private int height = 1400;
    private int step;          // 0 顶部 / 1 中间 / 2 末尾
    private long started;

    public static void main(String[] args) throws Exception {
        new TxtViewProbe().run(args);
    }

    private void run(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: TxtViewProbe <in.txt> <outPrefix> [width] [height] [fontSp]");
            System.exit(1);
        }
        File in = new File(args[0]);
        prefix = args[1];
        if (args.length > 2) width = Integer.parseInt(args[2]);
        if (args.length > 3) height = Integer.parseInt(args[3]);

        Context ctx = Boot.context();
        view = new ProbeTxtView(ctx);
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
        if (args.length > 4) view.setFontSizeSp(Float.parseFloat(args[4]));
        started = System.currentTimeMillis();
        view.openFile(in);
        say("OPENED " + in.getName() + " size=" + in.length()
                + " viewport=" + width + "x" + height);
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                waitReady(0);
            }
        }, 300);
        Looper.loop();
    }

    private void waitReady(final int attempt) {
        if (view.isReady()) {
            say("LINES=" + view.lineCount() + " font=" + view.fontSizeSp()
                    + " loadMs=" + (System.currentTimeMillis() - started));
            step = 0;
            nextSlice();
            return;
        }
        if (attempt > 100) {
            say("TXT_VIEW_PROBE_RESULT=FAIL(timeout)");
            System.exit(1);
        }
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                waitReady(attempt + 1);
            }
        }, 100);
    }

    private void nextSlice() {
        if (step > 2) {
            say("TXT_VIEW_PROBE_RESULT=OK");
            System.exit(0);
        }
        float max = view.totalContentHeight() - height;
        if (max < 0) max = 0;
        float y = step == 0 ? 0 : (step == 1 ? max / 2f : max);
        view.scrollToY(y);

        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFFFFFFF);
        view.draw(new Canvas(bmp));
        try {
            File out = new File(prefix + "_" + step + ".png");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
            fos.close();
            say("SLICE " + step + " y=" + (int) y + " ink=" + inkPercent(bmp)
                    + "% -> " + out.getName() + " " + out.length() + "B");
        } catch (Exception e) {
            say("SLICE " + step + " WRITE_FAILED " + e);
        }
        bmp.recycle();
        step++;
        nextSlice();
    }

    private static int inkPercent(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int n = 0;
        for (int p : px) {
            if ((p & 0x00FFFFFF) != 0x00FFFFFF) n++;
        }
        return (int) (100.0 * n / px.length);
    }
}
