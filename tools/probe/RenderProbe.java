package com.sslongxxpdf.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 真机渲染探针。
 *
 * 目的：在「不安装 App、不申请任何权限」的前提下，用与 PdfPageView 内部
 * 完全相同的调用序列（ParcelFileDescriptor -> PdfRenderer -> 逐页取尺寸 ->
 * openPage/render/close）在真实设备上验证 PDF 渲染链路是否可用，
 * 并把结果落成 PNG 供人工核对。
 *
 * 运行方式（见 tools/run_render_probe.sh）：
 *   CLASSPATH=probe.jar app_process -Xnoimage-dex2oat / \
 *       com.sslongxxpdf.viewer.probe.RenderProbe <pdf> <out.png> [pageIndex] [width]
 */
public final class RenderProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("USAGE: RenderProbe <in.pdf> <out.png> [pageIndex=0] [width=1000]");
            return;
        }
        File in = new File(args[0]);
        File out = new File(args[1]);
        int pageIndex = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        int width = args.length > 3 ? Integer.parseInt(args[3]) : 1000;

        System.out.println("PROBE_IN=" + in.getAbsolutePath() + " exists=" + in.exists()
                + " size=" + in.length());

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(
                in, ParcelFileDescriptor.MODE_READ_ONLY);
        System.out.println("PFD_SIZE=" + pfd.getStatSize());

        PdfRenderer renderer = new PdfRenderer(pfd);
        int n = renderer.getPageCount();
        System.out.println("PAGES=" + n);

        // 与 PdfPageView.initRendererAsync 相同的"逐页取尺寸"步骤
        float[] aspect = new float[n];
        for (int i = 0; i < n; i++) {
            PdfRenderer.Page p = renderer.openPage(i);
            aspect[i] = (float) p.getHeight() / (float) p.getWidth();
            System.out.println("  PAGE " + (i + 1) + " = " + p.getWidth() + "x" + p.getHeight()
                    + "  aspect=" + String.format("%.4f", aspect[i]));
            p.close();
        }

        if (pageIndex < 0 || pageIndex >= n) {
            System.out.println("SKIP: pageIndex 越界");
            renderer.close();
            pfd.close();
            return;
        }

        PdfRenderer.Page page = renderer.openPage(pageIndex);
        int w = width;
        int h = Math.max(1, (int) (width * aspect[pageIndex]));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        long t0 = System.currentTimeMillis();
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        long cost = System.currentTimeMillis() - t0;
        page.close();
        renderer.close();
        pfd.close();

        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int nonWhite = 0;
        for (int v : px) {
            if ((v & 0x00FFFFFF) != 0x00FFFFFF) nonWhite++;
        }
        System.out.println("RENDER=" + w + "x" + h + " cost=" + cost + "ms");
        System.out.println("NON_WHITE_PIXELS=" + nonWhite + " ("
                + String.format("%.2f", 100.0 * nonWhite / (w * h)) + "% 有内容)");

        // 文本化预览：24x14 密度图，确认确实是「一页文档」而不是空白
        int gw = 48, gh = 24;
        StringBuilder sb = new StringBuilder("\nASCII_PREVIEW:\n");
        for (int gy = 0; gy < gh; gy++) {
            for (int gx = 0; gx < gw; gx++) {
                int x0 = gx * w / gw, x1 = Math.max(x0 + 1, (gx + 1) * w / gw);
                int y0 = gy * h / gh, y1 = Math.max(y0 + 1, (gy + 1) * h / gh);
                int dark = 0, total = 0;
                for (int y = y0; y < y1; y += 2) {
                    for (int x = x0; x < x1; x += 2) {
                        int v = px[y * w + x];
                        int lum = ((v >> 16 & 0xFF) * 30 + (v >> 8 & 0xFF) * 59 + (v & 0xFF) * 11) / 100;
                        if (lum < 200) dark++;
                        total++;
                    }
                }
                double r = total == 0 ? 0 : (double) dark / total;
                sb.append(r > 0.5 ? '#' : r > 0.2 ? '+' : r > 0.05 ? '.' : ' ');
            }
            sb.append('\n');
        }
        System.out.println(sb);

        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        System.out.println("WROTE=" + out.getAbsolutePath() + " bytes=" + out.length());
        System.out.println("PROBE_RESULT=OK");
    }
}
