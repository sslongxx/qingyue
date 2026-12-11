package com.QingYue.viewer.bench;

import com.QingYue.viewer.EpubLoader;
import com.QingYue.viewer.TxtEncoding;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * JVM 侧基线量尺：不碰 Android 运行时，专测「纯计算」那一段。
 *
 * 为什么只有这几段：
 *   排版要 Paint、PDF 要 PdfRenderer、docx/epub 的 XML 要 android.util.Xml，
 *   这些都只能在设备上量（见 tools/probe/BenchProbe.java）。
 *   但 EPUB 的 HTML→纯文本（正则清洗 + 实体解码）和 TXT 的编码判定 / 全文解码
 *   是纯 java.*，在普通 JDK 上就能量，而且正好是 v2.8.2 预编译正则那一刀的位置。
 *
 * 每个阶段报两个数：
 *   cold = 第一趟（含 JIT 预热、类加载、首次 zip 目录读取），最接近用户第一次打开；
 *   best = 之后几趟里的最小值，用来比"改动有没有让这段变慢"，抗 GC 噪声。
 *
 * heapKb 只是 retained 堆的粗略差值（System.gc() 前后），有噪声，只看数量级，
 * 不要拿它当精确内存指标；真机上请用 BenchProbe 的 nativeHeap。
 *
 * 用法：
 *   bash tools/bench/run.sh [样本目录] [轮数] [csv 输出]
 * 默认样本目录 build/bench-samples（由 tools/bench/make_samples.py 生成，不入库）。
 */
public final class Bench {

    /** 与 TxtDocument.CHUNK_BYTES 保持一致：基线必须模拟真实切块，而不是理想整块。 */
    private static final int CHUNK = 192 * 1024;

    /** 一次测量：返回一个想记下来的量（字符数、条目数……），没有就返回 -1。 */
    private interface Task {
        long run() throws Exception;
    }

    private static final class Row {
        String sample;
        long bytes;
        String stage;
        double coldMs = -1;
        double bestMs = -1;
        long heapKb = -1;
        String detail = "";
    }

    private final List<Row> rows = new ArrayList<>();
    private int rounds = 3;

    public static void main(String[] args) throws Exception {
        File dir = args.length > 0 ? new File(args[0]) : new File("build/bench-samples");
        Bench b = new Bench();
        if (args.length > 1) b.rounds = Math.max(1, Integer.parseInt(args[1]));
        File csv = args.length > 2 ? new File(args[2]) : new File(dir, "baseline-jvm.csv");

        if (!dir.isDirectory()) {
            System.err.println("样本目录不存在: " + dir + "\n先生成: python3 tools/bench/make_samples.py");
            System.exit(2);
        }
        List<File> files = new ArrayList<>();
        collect(dir, files);
        Collections.sort(files, Comparator.comparing(File::getPath));
        if (files.isEmpty()) {
            System.err.println("目录里没有样本: " + dir);
            System.exit(2);
        }

        System.out.println("# JVM " + System.getProperty("java.version")
                + " | rounds=" + b.rounds + " | samples=" + files.size());
        for (File f : files) {
            if (f.getName().endsWith(".csv")) continue;   // 别把自己的输出当样本
            b.measure(dir, f);
        }
        b.printTable();
        b.writeCsv(csv);
        System.out.println("\nCSV -> " + csv.getPath());
    }

    private static void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else out.add(f);
        }
    }

    /** 单个样本：先量顺序读取，再按类型量各自的纯计算阶段。 */
    private void measure(File root, File f) {
        String name = root.toPath().relativize(f.toPath()).toString();
        String lower = name.toLowerCase(Locale.ROOT);
        try {
            byte[] data = readAll(f);
            Row io = new Row();
            io.sample = name;
            io.bytes = data.length;
            io.stage = "read";
            time(io, () -> (long) readAll(f).length);
            rows.add(io);

            if (lower.endsWith(".txt") || !lower.contains(".")) {
                measureTxt(name, data);
            } else if (lower.endsWith(".epub")) {
                measureEpub(name, f);
            } else if (lower.endsWith(".docx") || lower.endsWith(".pptx")) {
                measureOoxml(name, f, lower.endsWith(".docx") ? "word/document.xml" : "ppt/presentation.xml");
            } else {
                Row r = row(name, data.length, "parse");
                r.detail = "device-only: PDF 要 PdfRenderer，见 BenchProbe";
                rows.add(r);
            }
        } catch (Throwable t) {
            // 异常样本必须落成一行错误，而不是让整个基线跑挂掉
            Row r = row(name, f.length(), "error");
            r.detail = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            rows.add(r);
        }
    }

    /** TXT：编码判定（前 64 KB）与整本解码，分开计时。 */
    private void measureTxt(String name, byte[] data) {
        Row det = row(name, data.length, "detect-charset");
        time(det, () -> {
            int len = Math.min(data.length, 64 * 1024);
            boolean utf8 = TxtEncoding.validUtf8Prefix(data, 0, len);
            boolean utf16 = TxtEncoding.looksLikeUtf16(data, 0, len);
            return (utf8 ? 1 : 0) + (utf16 ? 2 : 0);
        });
        int len = Math.min(data.length, 64 * 1024);
        boolean utf8 = TxtEncoding.validUtf8Prefix(data, 0, len);
        det.detail = utf8 ? "utf-8" : "fallback-gb18030";
        rows.add(det);

        // 按 TxtDocument 的真实切块方式（192 KB、切在换行后）解码，
        // 与 App 打开文件走的是同一条路径，不是"整块 new String"的理想情况。
        Row dec = row(name, data.length, "decode-blocks");
        Charset cs = utf8 ? Charset.forName("UTF-8") : Charset.forName("GB18030");
        final long[] chars = new long[1];
        time(dec, () -> {
            CharsetDecoder d = TxtEncoding.newBlockDecoder(cs);
            CharBuffer buf = CharBuffer.allocate(CHUNK * 2 + 16);
            long n = 0;
            int start = 0;
            while (start < data.length) {
                int end = Math.min(data.length, start + CHUNK);
                int cut = end;
                for (int i = end - 1; i > start; i--) {
                    if (data[i] == '\n') {
                        cut = i + 1;
                        break;
                    }
                }
                if (cut <= start) cut = end;
                // 没有换行的超长行：像 TxtDocument.safeCut 那样退回 UTF-8 续字节，
                // 否则模拟出来的字符数会比 App 里多几个替换符。
                if (cut == end && utf8) {
                    int sc = TxtEncoding.safeUtf8Cut(data, end);
                    if (sc > start) cut = sc;
                }
                n += TxtEncoding.decodeBlock(data, start, cut - start, cs, d, buf).length();
                start = cut;
            }
            chars[0] = n;
            return n;
        });
        dec.detail = "chars=" + chars[0] + " blocks~" + ((data.length + CHUNK - 1) / CHUNK);
        rows.add(dec);
    }

    /** EPUB：对每一章跑真实的 htmlToText，这就是打开书时最费 CPU 的一段。 */
    private void measureEpub(String name, File f) throws IOException {
        Row r = row(name, f.length(), "html-to-text");
        final int[] chapters = new int[1];
        time(r, () -> {
            long chars = 0;
            int n = 0;
            try (ZipFile zip = new ZipFile(f)) {
                Enumeration<? extends ZipEntry> e = zip.entries();
                while (e.hasMoreElements()) {
                    ZipEntry ze = e.nextElement();
                    String zn = ze.getName().toLowerCase(Locale.ROOT);
                    if (ze.isDirectory() || !(zn.endsWith(".xhtml") || zn.endsWith(".html") || zn.endsWith(".htm"))) {
                        continue;
                    }
                    String html = new String(readStream(zip.getInputStream(ze)), Charset.forName("UTF-8"));
                    chars += EpubLoader.htmlToText(html).length();
                    n++;
                }
            }
            chapters[0] = n;
            return chars;
        });
        // time() 把最后一趟的返回值（字符数）放在 detail 里，这里补上章节数
        r.detail = "chapters=" + chapters[0] + " chars=" + r.detail;
        rows.add(r);
    }

    /** docx/pptx：JVM 上只量 zip 目录与主 XML 的读取量，解析留给设备。 */
    private void measureOoxml(String name, File f, String mainPart) throws IOException {
        Row r = row(name, f.length(), "read-main-xml");
        final int[] entries = new int[1];
        time(r, () -> {
            long bytes = 0;
            try (ZipFile zip = new ZipFile(f)) {
                entries[0] = zip.size();
                ZipEntry ze = zip.getEntry(mainPart);
                if (ze != null) bytes = readStream(zip.getInputStream(ze)).length;
            }
            return bytes;
        });
        r.detail = "entries=" + entries[0] + " mainXmlBytes=" + r.detail + " | parse:device-only";
        rows.add(r);
    }

    // ---------- 测量小工具 ----------

    private static Row row(String sample, long bytes, String stage) {
        Row r = new Row();
        r.sample = sample;
        r.bytes = bytes;
        r.stage = stage;
        return r;
    }

    /**
     * 跑 rounds 趟，填 cold / best / heapKb，并把最后一趟的返回值写进 detail。
     * 任何异常都记到 detail 里，不往上抛——坏样本也要在表里留痕迹。
     */
    private void time(Row r, Task t) {
        long last = -1;
        try {
            for (int i = 0; i < rounds; i++) {
                long heapBefore = usedHeap();
                long t0 = System.nanoTime();
                last = t.run();
                double ms = (System.nanoTime() - t0) / 1e6;
                if (i == 0) {
                    r.coldMs = ms;
                    r.heapKb = Math.max(0, (usedHeap() - heapBefore) / 1024);
                }
                if (r.bestMs < 0 || ms < r.bestMs) r.bestMs = ms;
            }
            r.detail = String.valueOf(last);
        } catch (Throwable th) {
            r.detail = th.getClass().getSimpleName() + ": " + String.valueOf(th.getMessage());
        }
    }

    private static long usedHeap() {
        Runtime rt = Runtime.getRuntime();
        System.gc();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readStream(in);
        }
    }

    private static byte[] readStream(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private void printTable() {
        System.out.println();
        System.out.printf("%-28s %10s %-16s %9s %9s %9s  %s%n",
                "sample", "bytes", "stage", "cold(ms)", "best(ms)", "heap(KB)", "detail");
        for (Row r : rows) {
            System.out.printf("%-28s %10d %-16s %9s %9s %9s  %s%n",
                    trim(r.sample, 28), r.bytes, r.stage,
                    r.coldMs < 0 ? "-" : String.format(Locale.ROOT, "%.1f", r.coldMs),
                    r.bestMs < 0 ? "-" : String.format(Locale.ROOT, "%.1f", r.bestMs),
                    r.heapKb < 0 ? "-" : String.valueOf(r.heapKb),
                    r.detail);
        }
    }

    private static String trim(String s, int w) {
        return s.length() <= w ? s : "…" + s.substring(s.length() - w + 1);
    }

    private void writeCsv(File csv) throws IOException {
        try (PrintWriter w = new PrintWriter(csv, "UTF-8")) {
            w.println("sample,bytes,stage,cold_ms,best_ms,heap_kb,detail");
            for (Row r : rows) {
                w.printf(Locale.ROOT, "%s,%d,%s,%s,%s,%d,\"%s\"%n",
                        r.sample, r.bytes, r.stage,
                        r.coldMs < 0 ? "" : String.format(Locale.ROOT, "%.3f", r.coldMs),
                        r.bestMs < 0 ? "" : String.format(Locale.ROOT, "%.3f", r.bestMs),
                        r.heapKb, r.detail.replace("\"", "'"));
            }
        }
    }
}
