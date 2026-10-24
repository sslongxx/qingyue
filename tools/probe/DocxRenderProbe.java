package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;

import com.sslongxxpdf.viewer.DocxLoader;
import com.sslongxxpdf.viewer.DocxModel;
import com.sslongxxpdf.viewer.DocxView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * docx **渲染**探针（headless 可视化验证）。
 *
 * 不安装 App、不申请权限：借 ActivityThread.systemMain() 拿到系统 Context，
 * 直接实例化 DocxView → measure/layout → 画到 Bitmap → 输出 PNG。
 * 这样在没有设备控制权限的情况下，也能"看见"自研渲染器的排版结果。
 *
 * 用法：
 *   run_probe.sh ...DocxRenderProbe <in.docx> <outPrefix> [宽] [高] [切片数] [day|night]
 */
public final class DocxRenderProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: DocxRenderProbe <in.docx> <outPrefix> [width=1080] [height=1400] [slices=4] [day|night]");
            return;
        }
        File in = new File(args[0]);
        String prefix = args[1];
        int width = args.length > 2 ? Integer.parseInt(args[2]) : 1080;
        int height = args.length > 3 ? Integer.parseInt(args[3]) : 1400;
        int slices = args.length > 4 ? Integer.parseInt(args[4]) : 4;
        boolean night = args.length > 5 && "night".equals(args[5]);

        Context ctx = Boot.context();
        say("CONTEXT=" + ctx + " density=" + ctx.getResources().getDisplayMetrics().density);

        long t0 = System.currentTimeMillis();
        DocxModel m = DocxLoader.load(in);
        long t1 = System.currentTimeMillis();
        say("PARSE_MS=" + (t1 - t0) + " blocks=" + m.blocks.size());

        ProbeDocxView v = new ProbeDocxView(ctx);
        long t2 = System.currentTimeMillis();
        v.setDocument(m);
        if (night) v.setNight(true);
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, width, height);
        long t3 = System.currentTimeMillis();

        float total = v.totalContentHeight();
        say("LAYOUT_MS=" + (t2 - t2) + " totalContentHeight=" + (int) total + "px  viewport=" + width + "x" + height);

        float maxScroll = Math.max(0f, total - height);
        for (int i = 0; i < slices; i++) {
            float sy = slices <= 1 ? 0 : maxScroll * i / (slices - 1);
            v.scrollToY(sy);
            Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(night ? 0xFF121212 : 0xFFFFFFFF);
            Canvas c = new Canvas(bmp);
            long d0 = System.currentTimeMillis();
            v.draw(c);
            long d1 = System.currentTimeMillis();

            int nonBg = 0;
            int[] px = new int[width * height];
            bmp.getPixels(px, 0, width, 0, 0, width, height);
            int bg = px[0] & 0x00FFFFFF;
            for (int p : px) {
                if ((p & 0x00FFFFFF) != bg) nonBg++;
            }
            File of = new File(prefix + "_" + i + ".png");
            FileOutputStream fos = new FileOutputStream(of);
            bmp.compress(Bitmap.CompressFormat.PNG, 90, fos);
            fos.close();
            say("SLICE " + i + " scrollY=" + (int) sy + " draw=" + (d1 - d0) + "ms"
                    + " ink=" + String.format("%.1f%%", 100.0 * nonBg / (width * height))
                    + " -> " + of.getAbsolutePath() + " " + of.length() + "B");
            bmp.recycle();
        }
        say("DOCX_RENDER_PROBE_RESULT=OK");
        System.exit(0);
    }
}
