package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.sslongxxpdf.viewer.PdfPageView;

import java.io.File;
import java.io.FileOutputStream;

/**
 * PDF 阅读视图的 headless 探针：不安装、不授权，直接实例化 {@link PdfPageView}，
 * 等后台线程渲染完页面，再画到 Bitmap 输出 PNG。
 *
 * 用途：给"重构 PdfPageView"这类改动做**行为回归比对** —— 改前存一份基准图，
 * 改后再出一份，逐字节比对即可证明渲染没被改坏。
 *
 * 重要（本环境踩过的坑）：app_process 里 **`Looper.loop()` 一旦返回，进程立刻被杀**。
 * 所以这个探针是全事件驱动的：所有工作都放在 postDelayed 的 runnable 里，
 * 最后用 System.exit(0) 结束，永不从 loop() 返回。
 *
 * 用法： run_probe.sh ...PdfViewProbe <in.pdf> <outPrefix> [宽=1080] [高=1400] [切片数=2]
 *        也支持指定页：... <in.pdf> <outPrefix> 1080 1400 0 pages=0,20,372
 */
public final class PdfViewProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    /** 探针子类：app_process 里没有可用默认字体，改用字体文件，否则占位文字会 abort 进程。 */
    static final class ProbePdfView extends PdfPageView {
        private static Typeface sTf;

        ProbePdfView(Context c) {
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
                        // 换下一个候选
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

    private PdfPageView view;
    private String prefix;
    private int width = 1080;
    private int height = 1400;
    private int slices = 2;
    private int[] pageList;   // 非空时按显式页号出图（验证"缺失页占位"用）
    private int index;

    public static void main(String[] args) throws Exception {
        new PdfViewProbe().run(args);
    }

    private void run(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: PdfViewProbe <in.pdf> <outPrefix> [width] [height] [slices]");
            System.exit(1);
        }
        File in = new File(args[0]);
        prefix = args[1];
        if (args.length > 2) width = Integer.parseInt(args[2]);
        if (args.length > 3) height = Integer.parseInt(args[3]);
        if (args.length > 4) slices = Integer.parseInt(args[4]);
        if (args.length > 5 && args[5].startsWith("pages=")) {
            String[] parts = args[5].substring("pages=".length()).split(",");
            pageList = new int[parts.length];
            for (int i = 0; i < parts.length; i++) pageList[i] = Integer.parseInt(parts[i].trim());
            slices = pageList.length;
        }

        Context ctx = Boot.context();
        view = new ProbePdfView(ctx);
        view.setMemoryClass(128);
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
        view.openFile(in);
        say("OPENED " + in.getName() + " viewport=" + width + "x" + height + " slices=" + slices);

        // 等渲染器就绪（真实耗时是毫秒级，这里给足余量）
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                startSlices();
            }
        }, 900);
        Looper.loop();   // 由 System.exit 结束，永不返回
    }

    private void startSlices() {
        int pages = view.pageCount();
        say("PAGES=" + pages);
        if (pages <= 0) {
            say("PDF_VIEW_PROBE_RESULT=FAIL(no pages)");
            System.exit(1);
        }
        sliceNext();
    }

    /** 跳到第 i 片对应的页，先画一次触发渲染请求，再延迟真正出图。 */
    private void sliceNext() {
        if (index >= slices) {
            view.close();
            say("PDF_VIEW_PROBE_RESULT=OK");
            System.exit(0);
        }
        final int pages = view.pageCount();
        final int page = pageList != null
                ? Math.max(0, Math.min(pages - 1, pageList[index]))
                : (slices <= 1 ? 0
                : (int) Math.round((double) index * (pages - 1) / (slices - 1)));
        view.jumpToPage(page);

        Bitmap scratch = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        scratch.eraseColor(0xFFFFFFFF);
        view.draw(new Canvas(scratch));   // onDraw 里会为可见页发起渲染
        scratch.recycle();

        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                saveSlice(page);
            }
        }, 700);
    }

    private void saveSlice(int page) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFFFFFFF);
        view.draw(new Canvas(bmp));
        try {
            File out = new File(prefix + "_" + index + ".png");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
            fos.close();
            say("SLICE " + index + " page=" + (page + 1) + " ink=" + inkPercent(bmp)
                    + "% -> " + out.getName() + " " + out.length() + "B");
        } catch (Exception e) {
            say("SLICE " + index + " WRITE_FAILED " + e);
        }
        bmp.recycle();
        index++;
        sliceNext();
    }

    private static int inkPercent(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int bg = px[0] & 0x00FFFFFF;
        int n = 0;
        for (int p : px) {
            if ((p & 0x00FFFFFF) != bg) n++;
        }
        return (int) (100.0 * n / px.length);
    }
}
