package com.QingYue.viewer;

import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.pdf.PdfRenderer;
import android.os.Debug;
import android.os.ParcelFileDescriptor;

import com.QingYue.viewer.probe.Boot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 设备侧基线：把「打开一份文档」拆成可量的小段，逐段报毫秒。
 *
 * 与 tools/bench/Bench.java（JVM）的分工：
 *   JVM 量纯计算（HTML 清洗、实体解码、编码判定、全文解码）；
 *   这里量必须靠框架的部分 —— PdfRenderer、docx 的 XmlPullParser、TXT 的 Paint 折行。
 * 两边输出同一套 CSV 列（sample,bytes,stage,cold_ms,best_ms,heap_kb,detail），
 * 可以直接 cat 在一起比较。
 *
 * 放在 com.QingYue.viewer 包（而不是 probe 包）是因为 TxtDocument 的构造和 build()
 * 都是包私有，和 tools/probe/TxtLineProbe.java 一个做法。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.BenchProbe <样本目录> [轮数]
 *   例：bash tools/run_probe.sh com.QingYue.viewer.BenchProbe /sdcard/bench-samples 3
 *
 * 注意：首轮 cold 包含类加载和字体初始化，正是用户第一次打开时的成本；
 * 坏样本（broken/）必须产出 error 行，绝不能让整个基线中途退出。
 */
public final class BenchProbe {

    private static int rounds = 3;

    private interface Task {
        String run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("USAGE: BenchProbe <样本目录> [轮数]");
            System.exit(1);
        }
        if (args.length > 1) rounds = Math.max(1, Integer.parseInt(args[1]));
        Boot.contextSafe();          // 不初始化 Typeface，第一次画字会直接 SIGABRT

        File dir = new File(args[0]);
        List<File> files = new ArrayList<>();
        collect(dir, files);
        Collections.sort(files, Comparator.comparing(File::getPath));

        System.out.println("sample,bytes,stage,cold_ms,best_ms,heap_kb,detail");
        for (File f : files) {
            if (f.isDirectory() || f.getName().endsWith(".csv")) continue;
            measure(dir, f);
        }
        System.out.flush();
        System.exit(0);
    }

    private static void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else out.add(f);
        }
    }

    private static void measure(File root, File f) {
        String name = root.toPath().relativize(f.toPath()).toString();
        String lower = name.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".pdf")) {
                pdf(name, f);
            } else if (lower.endsWith(".docx")) {
                row(name, f.length(), "parse", () -> {
                    DocxModel m = DocxLoader.load(f);
                    return "blocks=" + m.blocks.size() + " styles=" + m.styles.size();
                });
            } else if (lower.endsWith(".epub")) {
                File out = File.createTempFile("bench", ".txt");
                out.deleteOnExit();
                row(name, f.length(), "parse", () -> {
                    EpubLoader.Result r = EpubLoader.load(f, out);
                    return "chapters=" + r.chapterCount + " chars=" + r.charCount + " toc=" + r.toc.size();
                });
            } else if (lower.endsWith(".txt") || !lower.contains(".")) {
                row(name, f.length(), "build-lines", () -> {
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setTextSize(42f);            // 约 18sp 的常见阅读字号
                    TxtDocument d = new TxtDocument(f);
                    boolean ok = d.build(p, 1000f, null);
                    return "ok=" + ok + " lines=" + d.lineCount();
                });
            } else {
                System.out.println(csv(name, f.length(), "skip", -1, -1, -1, "no device stage"));
            }
        } catch (Throwable t) {
            System.out.println(csv(name, f.length(), "error", -1, -1, -1, err(t)));
        }
    }

    /** PDF 拆两段：打开渲染器（逐页拿尺寸之前的成本）与第一页真实渲染。 */
    private static void pdf(String name, File f) throws Exception {
        final int[] pages = new int[1];
        row(name, f.length(), "open-renderer", () -> {
            try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)) {
                PdfRenderer r = new PdfRenderer(pfd);
                pages[0] = r.getPageCount();
                r.close();
            }
            return "pages=" + pages[0];
        });
        row(name, f.length(), "first-page-render", () -> {
            try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)) {
                PdfRenderer r = new PdfRenderer(pfd);
                PdfRenderer.Page page = r.openPage(0);
                int w = 1080;
                int h = Math.max(1, Math.round(w * page.getHeight() / (float) page.getWidth()));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                page.close();
                r.close();
                int px = bmp.getPixel(w / 2, h / 2);
                bmp.recycle();
                return String.format(Locale.ROOT, "size=%dx%d centerPx=%08x", w, h, px);
            }
        });
    }

    // ---------- 计时与输出 ----------

    private static void row(String name, long bytes, String stage, Task t) {
        double cold = -1, best = -1;
        long heap = -1;
        String detail = "";
        for (int i = 0; i < rounds; i++) {
            try {
                long nativeBefore = Debug.getNativeHeapAllocatedSize();
                long t0 = System.nanoTime();
                detail = t.run();
                double ms = (System.nanoTime() - t0) / 1e6;
                if (i == 0) {
                    cold = ms;
                    heap = Math.max(0, (Debug.getNativeHeapAllocatedSize() - nativeBefore) / 1024);
                }
                if (best < 0 || ms < best) best = ms;
            } catch (Throwable th) {
                detail = err(th);
                stage = stage + "-error";
                break;               // 坏文件不必再跑第二轮
            }
        }
        System.out.println(csv(name, bytes, stage, cold, best, heap, detail));
        System.out.flush();
    }

    private static String err(Throwable t) {
        return t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
    }

    private static String csv(String name, long bytes, String stage, double cold, double best,
                              long heap, String detail) {
        return String.format(Locale.ROOT, "%s,%d,%s,%s,%s,%d,\"%s\"",
                name, bytes, stage,
                cold < 0 ? "" : String.format(Locale.ROOT, "%.3f", cold),
                best < 0 ? "" : String.format(Locale.ROOT, "%.3f", best),
                heap, detail.replace("\"", "'"));
    }
}
