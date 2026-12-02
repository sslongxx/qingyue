package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.QingYue.viewer.NightFilter;

import java.io.File;

/**
 * PDF「单页渲染到底多贵」的量尺：按阅读器的真实参数（宽度、RENDER_MODE_FOR_DISPLAY、
 * 夜间智能反色）把指定页渲染一遍，逐页打印毫秒数。
 *
 * 用途：判断「拖动滚动条后卡半天」这类问题到底是
 *   ① 单页本身太贵（扫描件、大尺寸页），还是
 *   ② 一堆积压的渲染任务排队（v2.3.1 修的就是这个）。
 * 有了每页的成本，两者可以算得清清楚楚：积压 N 页 ≈ N × 单页成本。
 *
 * 用法：
 *   bash tools/run_probe.sh ...PdfRenderCostProbe <in.pdf> [宽度=1080] [页码,...|count=N]
 *   例：... <in.pdf> 1080 pages=0,30,60,90,114
 *       ... <in.pdf> 1080 count=10        # 前 10 页各测一次
 */
public final class PdfRenderCostProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: PdfRenderCostProbe <in.pdf> [width=1080] [pages=0,1,2 | count=N]");
            System.exit(1);
        }
        File in = new File(args[0]);
        int width = args.length > 1 ? Integer.parseInt(args[1]) : 1080;
        int[] pages;
        if (args.length > 2 && args[2].startsWith("pages=")) {
            String[] parts = args[2].substring(6).split(",");
            pages = new int[parts.length];
            for (int i = 0; i < parts.length; i++) pages[i] = Integer.parseInt(parts[i].trim());
        } else if (args.length > 2 && args[2].startsWith("count=")) {
            int n = Integer.parseInt(args[2].substring(6));
            pages = new int[n];
            for (int i = 0; i < n; i++) pages[i] = i;
        } else {
            pages = new int[]{0};
        }

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(pfd);
        int n = r.getPageCount();
        say("FILE " + in.getName() + "  " + (in.length() / 1024 / 1024) + " MB  pages=" + n
                + "  renderWidth=" + width);

        long total = 0;
        long invokeMs = 0;
        int ok = 0;
        say("PAGE  size        render_ms  invert_ms");
        for (int idx : pages) {
            if (idx < 0 || idx >= n) continue;
            PdfRenderer.Page p = r.openPage(idx);
            int pw = p.getWidth();
            int ph = p.getHeight();
            int bw = width;
            int bh = Math.max(1, (int) ((float) bw * ph / Math.max(1, pw)));
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);

            long t0 = System.nanoTime();
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            long t1 = System.nanoTime();
            long renderMs = (t1 - t0) / 1000000L;
            p.close();

            // 夜间模式多花的时间（逐像素逐行处理）
            Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, true);
            long t2 = System.nanoTime();
            NightFilter.smartInvert(copy);
            long t3 = System.nanoTime();
            long invertMs = (t3 - t2) / 1000000L;
            copy.recycle();

            say(String.format("%-5d %-11s %-10d %d", idx, pw + "x" + ph, renderMs, invertMs));
            total += renderMs + invertMs;
            invokeMs = Math.max(invokeMs, renderMs + invertMs);
            ok++;
            bmp.recycle();
        }
        r.close();
        pfd.close();

        if (ok > 0) {
            long avg = total / ok;
            say("");
            say("AVG_PAGE_MS " + avg + "   WORST_PAGE_MS " + invokeMs);
            say("按每页 " + avg + " ms 算，积压 N 页的等待时间：");
            for (int backlog : new int[]{5, 20, 60, 120}) {
                say("   " + backlog + " 页 -> " + (avg * backlog / 1000.0) + " 秒");
            }
        }
        say("PDF_RENDER_COST_PROBE_RESULT=OK");
        System.exit(0);
    }
}
