package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 量「生成一屏缩略图要多久」，以及**用多个 PdfRenderer 实例能不能并行**。
 *
 * 背景：Android 的 PdfRenderer 不是线程安全的，但**同一个文件可以开多个实例**
 * （各自持有一个独立的文件描述符、各自独立的解析状态），于是缩略图可以分几条线并行做。
 * 这个探针对比「串行 1 条」和「并行 N 条」的墙钟时间，用来决定总览面板要不要上线程池。
 *
 * 用法：
 *   bash tools/run_probe.sh ...PdfThumbSpeedProbe <in.pdf> [页数=15] [宽度=304] [并行数=3]
 */
public final class PdfThumbSpeedProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: PdfThumbSpeedProbe <in.pdf> [count=15] [width=304] [threads=3]");
            System.exit(1);
        }
        File in = new File(args[0]);
        int count = args.length > 1 ? Integer.parseInt(args[1]) : 15;
        int width = args.length > 2 ? Integer.parseInt(args[2]) : 304;
        int threads = args.length > 3 ? Integer.parseInt(args[3]) : 3;

        say("FILE " + in.getName() + "  " + (in.length() / 1024 / 1024) + " MB"
                + "  count=" + count + "  width=" + width + "  threads=" + threads);

        ParcelFileDescriptor probe = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer pr = new PdfRenderer(probe);
        int pages = pr.getPageCount();
        pr.close();
        probe.close();
        count = Math.min(count, pages);

        // ① 串行基线
        long t0 = System.nanoTime();
        ParcelFileDescriptor a = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer ra = new PdfRenderer(a);
        long sumMs = 0;
        for (int i = 0; i < count; i++) {
            long s = System.nanoTime();
            Bitmap b = thumb(ra, i, width);
            sumMs += (System.nanoTime() - s) / 1000000L;
            if (b != null) b.recycle();
        }
        ra.close();
        a.close();
        long serialMs = (System.nanoTime() - t0) / 1000000L;
        say(String.format("串行 1 条：%d 页墙钟 %d ms（单页均 %.0f ms）",
                count, serialMs, (double) sumMs / count));

        // ② 并行：每个线程持有自己的 PdfRenderer 实例
        final int n = count;
        final int w = width;
        final int workers = Math.max(1, threads);
        final CountDownLatch done = new CountDownLatch(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        final long p0 = System.nanoTime();
        for (int t = 0; t < workers; t++) {
            final int offset = t;
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    ParcelFileDescriptor pfd = null;
                    PdfRenderer r = null;
                    try {
                        pfd = ParcelFileDescriptor.open(in, ParcelFileDescriptor.MODE_READ_ONLY);
                        r = new PdfRenderer(pfd);
                        for (int i = offset; i < n; i += workers) {
                            Bitmap b = thumb(r, i, w);
                            if (b != null) b.recycle();
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try {
                            if (r != null) r.close();
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (pfd != null) pfd.close();
                        } catch (Throwable ignored) {
                        }
                        done.countDown();
                    }
                }
            });
        }
        done.await(120, TimeUnit.SECONDS);
        pool.shutdownNow();
        long parallelMs = (System.nanoTime() - p0) / 1000000L;

        say(String.format("并行 %d 条：%d 页墙钟 %d ms（加速比 %.2fx）",
                workers, count, parallelMs, serialMs / (double) Math.max(1, parallelMs)));
        say(String.format("结论：一屏 %d 张缩略图，串行要 %.1f 秒，并行 %.1f 秒",
                count, serialMs / 1000.0, parallelMs / 1000.0));
        say("PDF_THUMB_SPEED_PROBE_RESULT=OK");
        System.exit(0);
    }

    private static Bitmap thumb(PdfRenderer r, int index, int width) {
        Bitmap out = null;
        PdfRenderer.Page p = null;
        try {
            p = r.openPage(index);
            int pw = Math.max(1, p.getWidth());
            int ph = Math.max(1, p.getHeight());
            int h = Math.max(1, Math.round((float) width * ph / pw));
            out = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888);
            out.eraseColor(Color.WHITE);
            p.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        } catch (Throwable t) {
            if (out != null) {
                out.recycle();
                out = null;
            }
        } finally {
            if (p != null) {
                try {
                    p.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }
}
