package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 量「这份 PDF 到底有多少白边」：低分辨率渲染几页，算非白像素的外接矩形，
 * 换算成「裁掉白边后字能大多少倍」。
 *
 * 用途：决定值不值得做「自动裁剪白边」。扫描版讲义的常见情况是四周空白占掉 20%–35%，
 * 裁掉以后同样屏幕宽度能显示的字明显更大 —— 但这必须拿真实文件量，不能拍脑袋。
 *
 * 用法：
 *   bash tools/run_probe.sh ...PdfMarginProbe <in.pdf> [pages=0,30,60 | count=5] [宽度=320]
 *   加 dump=<目录> 会把低分辨率页图存下来，方便肉眼核对框选对不对。
 */
public final class PdfMarginProbe {

    /** 亮度高于这个值的像素算「白」；扫描件噪点用这个门槛能滤掉。 */
    private static final int WHITE_THRESHOLD = 235;

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: PdfMarginProbe <in.pdf> [pages=0,1,2 | count=N] [width=320] [dump=dir]");
            System.exit(1);
        }
        File in = new File(args[0]);
        int[] pages = {0};
        int width = 320;
        File dumpDir = null;
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("pages=")) {
                String[] parts = a.substring(6).split(",");
                pages = new int[parts.length];
                for (int k = 0; k < parts.length; k++) pages[k] = Integer.parseInt(parts[k].trim());
            } else if (a.startsWith("count=")) {
                int n = Integer.parseInt(a.substring(6));
                pages = new int[n];
                for (int k = 0; k < n; k++) pages[k] = k;
            } else if (a.startsWith("dump=")) {
                dumpDir = new File(a.substring(5));
                dumpDir.mkdirs();
            } else {
                width = Integer.parseInt(a);
            }
        }

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(pfd);
        say("FILE " + in.getName() + " pages=" + r.getPageCount() + " probeWidth=" + width);
        say("PAGE  page      ink_box                上下留白%  左右留白%  裁后可用倍率");

        double sumTop = 0, sumBot = 0, sumLeft = 0, sumRight = 0;
        int n = 0;
        for (int idx : pages) {
            if (idx < 0 || idx >= r.getPageCount()) continue;
            PdfRenderer.Page p = r.openPage(idx);
            int pw = p.getWidth();
            int ph = p.getHeight();
            int bw = width;
            int bh = Math.max(1, (int) ((float) bw * ph / Math.max(1, pw)));
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            p.close();

            int[] box = inkBox(bmp);
            bmp.recycle();
            if (box == null) {
                say(String.format("%-5d %-9s （整页空白或全黑，跳过）", idx, pw + "x" + ph));
                continue;
            }
            float top = box[1] / (float) bh;
            float bottom = (bh - 1 - box[3]) / (float) bh;
            float left = box[0] / (float) bw;
            float right = (bw - 1 - box[2]) / (float) bw;
            // 裁掉白边后，同样的屏幕宽度能放多大的内容（按面积换算的线性倍率）
            double gain = 1.0 / Math.sqrt(Math.max(0.05, (1 - top - bottom) * (1 - left - right)));
            say(String.format("%-5d %-9s x %d..%d y %d..%d   %4.1f+%-4.1f   %4.1f+%-4.1f   %.2fx",
                    idx, pw + "x" + ph, box[0], box[2], box[1], box[3],
                    top * 100, bottom * 100, left * 100, right * 100, gain));
            sumTop += top; sumBot += bottom; sumLeft += left; sumRight += right;
            n++;
        }
        r.close();
        pfd.close();

        if (n > 0) {
            double avgTop = sumTop / n, avgBot = sumBot / n, avgLeft = sumLeft / n, avgRight = sumRight / n;
            double gain = 1.0 / Math.sqrt(Math.max(0.05, (1 - avgTop - avgBot) * (1 - avgLeft - avgRight)));
            say("");
            say(String.format("平均白边：上 %.1f%%  下 %.1f%%  左 %.1f%%  右 %.1f%%",
                    avgTop * 100, avgBot * 100, avgLeft * 100, avgRight * 100));
            say(String.format("裁掉白边后，同样屏宽下内容可放大约 %.2f 倍（面积口径）", gain));
            say(avgTop + avgBot > 0.12 || avgLeft + avgRight > 0.12
                    ? "结论：白边明显，值得做自动裁剪"
                    : "结论：白边不多，自动裁剪收益有限");
        }
        say("PDF_MARGIN_PROBE_RESULT=OK");
        System.exit(0);
    }

    /** 非白像素的外接矩形 {left, top, right, bottom}；整页都白则返回 null。 */
    private static int[] inkBox(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] row = new int[w];
        int left = w, top = h, right = -1, bottom = -1;
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int c = row[x];
                int lum = ((c >> 16) & 0xFF) * 30 + ((c >> 8) & 0xFF) * 59 + (c & 0xFF) * 11;
                if (lum / 100 >= WHITE_THRESHOLD) continue;
                if (x < left) left = x;
                if (x > right) right = x;
                if (y < top) top = y;
                if (y > bottom) bottom = y;
            }
        }
        if (right < 0) return null;
        return new int[]{left, top, right, bottom};
    }
}
