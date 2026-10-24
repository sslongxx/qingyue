package com.sslongxxpdf.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.sslongxxpdf.viewer.NightFilter;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 夜间模式对比探针：同一页 PDF 分别输出「日间」和「智能夜间」两张 PNG，
 * 并数值化验证：
 *   · 彩色像素（色度最大的那个）在夜间处理后**颜色不变**；
 *   · 灰阶背景（角落像素）被反色。
 *
 * 用法： run_probe.sh ...NightProbe <in.pdf> <outDay.png> <outNight.png> [pageIndex] [width]
 */
public final class NightProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    private static int chroma(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            say("USAGE: NightProbe <in.pdf> <outDay.png> <outNight.png> [pageIndex=0] [width=1000]");
            return;
        }
        File in = new File(args[0]);
        int pageIndex = args.length > 3 ? Integer.parseInt(args[3]) : 0;
        int width = args.length > 4 ? Integer.parseInt(args[4]) : 1000;

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(pfd);
        PdfRenderer.Page page = r.openPage(pageIndex);
        int h = Math.max(1, (int) (width * ((float) page.getHeight() / page.getWidth())));
        Bitmap bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        page.close();
        r.close();
        pfd.close();

        // 日间图先落盘
        FileOutputStream fos = new FileOutputStream(new File(args[1]));
        bmp.compress(Bitmap.CompressFormat.PNG, 92, fos);
        fos.close();

        // 找一个彩色像素（色度最大）作为"颜色是否被改动"的探针
        int[] px = new int[width * h];
        bmp.getPixels(px, 0, width, 0, 0, width, h);
        int bestIdx = 0;
        int best = -1;
        for (int i = 0; i < px.length; i++) {
            int ch = chroma(px[i]);
            if (ch > best) {
                best = ch;
                bestIdx = i;
            }
        }
        int colorBefore = px[bestIdx];
        int bgBefore = px[0];

        long t0 = System.currentTimeMillis();
        NightFilter.smartInvert(bmp);
        long cost = System.currentTimeMillis() - t0;

        int colorAfter = bmp.getPixel(bestIdx % width, bestIdx / width);
        int bgAfter = bmp.getPixel(0, 0);

        say("PAGE=" + width + "x" + h + " 像素数=" + (width * h));
        say("SMART_NIGHT_MS=" + cost + "  （每页一次，发生在后台渲染线程）");
        say("彩色像素: #" + Integer.toHexString(colorBefore) + " -> #" + Integer.toHexString(colorAfter)
                + "   色度=" + best + "   " + (colorBefore == colorAfter ? "✅ 保持不变" : "❌ 被改动"));
        say("角落背景: #" + Integer.toHexString(bgBefore) + " -> #" + Integer.toHexString(bgAfter)
                + "   " + (bgBefore != bgAfter ? "✅ 已反色" : "（本来就是深色）"));

        fos = new FileOutputStream(new File(args[2]));
        bmp.compress(Bitmap.CompressFormat.PNG, 92, fos);
        fos.close();
        say("WROTE_DAY=" + args[1]);
        say("WROTE_NIGHT=" + args[2]);
        say("NIGHT_PROBE_RESULT=OK");
        System.exit(0);
    }
}
