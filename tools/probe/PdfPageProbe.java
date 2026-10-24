package com.sslongxxpdf.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;

/**
 * PDF 结构探针：直接调 {@link PdfRenderer}，逐页报告「能不能打开、页面多大、渲染有没有抛错」。
 *
 * 用途：拿到一个"别的阅读器能开、本应用打不开"的 PDF 时，先用它把问题定位到
 * 「整个文档打不开」还是「某几页打不开」，不用装 App、不用授权。
 *
 * 用法：
 *   bash tools/run_probe.sh ...PdfPageProbe <in.pdf> [起始页=0] [页数=8]
 *   bash tools/run_probe.sh ...PdfPageProbe <in.pdf> all      # 扫描全部页，只打印异常页
 */
public final class PdfPageProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: PdfPageProbe <in.pdf> [startPage] [count|all]");
            System.exit(1);
        }
        File in = new File(args[0]);
        int start = args.length > 1 && !"all".equals(args[1]) ? Integer.parseInt(args[1]) : 0;
        boolean all = args.length > 1 && "all".equals(args[1]);
        int count = all ? Integer.MAX_VALUE
                : (args.length > 2 ? Integer.parseInt(args[2]) : 8);

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(
                in, ParcelFileDescriptor.MODE_READ_ONLY);
        say("FILE " + in.getName() + " size=" + in.length());

        PdfRenderer r;
        try {
            r = new PdfRenderer(pfd);
        } catch (Throwable t) {
            say("OPEN_FAILED " + t.getClass().getName() + ": " + t.getMessage());
            say("PDF_PAGE_PROBE_RESULT=OPEN_FAILED");
            System.exit(2);
            return;
        }

        final int n = r.getPageCount();
        say("PAGE_COUNT " + n);

        int end = (int) Math.min((long) n, (long) start + count);
        int bad = 0;
        for (int i = start; i < end; i++) {
            PdfRenderer.Page p = null;
            try {
                p = r.openPage(i);
                int w = p.getWidth();
                int h = p.getHeight();
                // 用很小的位图渲染：只验证"能不能画出来"，不关心清晰度
                int tw = 32;
                int th = Math.max(1, (int) (32f * h / Math.max(1, w)));
                Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                int ink = inkPercent(bmp);
                bmp.recycle();
                if (all) {
                    // 全量扫描时只报"可疑页"：尺寸异常或整页空白
                    if (w <= 0 || h <= 0 || ink == 0) {
                        say("PAGE " + i + " size=" + w + "x" + h + " ink=0% (blank)");
                    }
                } else {
                    say("PAGE " + i + " size=" + w + "x" + h + " ink=" + ink + "%");
                }
            } catch (Throwable t) {
                bad++;
                say("PAGE " + i + " FAILED " + t.getClass().getName() + ": " + t.getMessage());
            } finally {
                if (p != null) {
                    try {
                        p.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        r.close();
        say("BAD_PAGES " + bad);
        say("PDF_PAGE_PROBE_RESULT=OK");
        System.exit(0);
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
