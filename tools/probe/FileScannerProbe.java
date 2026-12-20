package com.QingYue.viewer.probe;

import com.QingYue.viewer.DocItem;
import com.QingYue.viewer.FileScanner;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 首页目录列举与排序的回归探针（v2.11.4）。
 *
 * <p>钉住 v2.10 ~ v2.11 新增的逻辑：</p>
 * <ul>
 *   <li>只列子目录和受支持的文档（隐藏项、未知扩展名不列出），目录始终排在文档前；</li>
 *   <li>按名称：忽略大小写升序；</li>
 *   <li>按导入/修改时间：降序（最新在前），同一时间按名称排序兜底，目录/文档仍分开排；</li>
 *   <li>按查看时间且没有偏好对象（prefs == null）：不崩，退回名称顺序；</li>
 *   <li>目录不存在 / 传入 null：返回空列表；</li>
 *   <li>{@link FileScanner#countDocs(List)} 只数文档，不数目录。</li>
 * </ul>
 *
 * <p>注意：{@code SORT_VIEWED} 真正读取 {@code seen2:<摘要>} 需要 SharedPreferences，
 * 这里没有 Android 运行时，只验证空偏好时的降级路径；真实查看时间排序要在真机/模拟器上测。</p>
 *
 * <p>纯 {@code java.io.File}，普通 JVM 直接跑：{@code bash tools/bench/run_pure.sh}。</p>
 */
public final class FileScannerProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static void write(File dir, String name, int bytes, long modified) throws IOException {
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[bytes]);
        }
        if (!f.setLastModified(modified)) {
            throw new IOException("setLastModified failed: " + f);
        }
    }

    private static File mkdir(File dir, String name, long modified) throws IOException {
        File d = new File(dir, name);
        if (!d.mkdirs()) throw new IOException("mkdir failed: " + d);
        if (!d.setLastModified(modified)) throw new IOException("setLastModified failed: " + d);
        return d;
    }

    private static List<String> names(List<DocItem> items) {
        List<String> out = new ArrayList<>();
        for (DocItem it : items) out.add(it.name);
        return out;
    }

    private static boolean dirsFirst(List<DocItem> items) {
        boolean seenFile = false;
        for (DocItem it : items) {
            if (it.isDir) {
                if (seenFile) return false;
            } else {
                seenFile = true;
            }
        }
        return true;
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteTree(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File root = File.createTempFile("filescanner-probe", "");
        //noinspection ResultOfMethodCallIgnored
        root.delete();
        if (!root.mkdirs()) throw new IOException("temp dir failed: " + root);
        try {
            // 基准设为 2023 年附近，避免 0 值被某些文件系统当作「不支持设置」
            final long base = 1_700_000_000_000L;
            mkdir(root, "BetaDir", base + 1_000L);
            mkdir(root, "alphaDir", base + 3_000L);
            mkdir(root, ".hiddenDir", base + 9_000L);

            write(root, "b.pdf", 10, base + 5_000L);
            write(root, "A.TXT", 20, base + 2_000L);
            write(root, "c.docx", 30, base + 4_000L);
            write(root, "d.epub", 40, base + 2_000L);
            write(root, "e.pptx", 50, base + 6_000L);
            write(root, "f.doc", 60, base + 1_000L);
            write(root, "g.ppt", 70, base + 3_000L);
            write(root, "ignore.md", 80, base + 9_000L);
            write(root, "cover.png", 90, base + 9_000L);
            write(root, ".hidden.pdf", 100, base + 9_000L);

            // ---- 1. 默认按名称：目录在前，忽略大小写，过滤隐藏项与不支持格式
            List<DocItem> byName = FileScanner.list(root);
            check("目录在前、文档在后", dirsFirst(byName), names(byName).toString());
            check("按名称（忽略大小写）排序",
                    names(byName).toString().equals(
                            "[alphaDir, BetaDir, A.TXT, b.pdf, c.docx, d.epub, e.pptx, f.doc, g.ppt]"),
                    names(byName).toString());
            check("过滤隐藏文件/隐藏目录", !names(byName).contains(".hidden.pdf")
                    && !names(byName).contains(".hiddenDir"), names(byName).toString());
            check("过滤不支持的扩展名", !names(byName).contains("ignore.md")
                    && !names(byName).contains("cover.png"), names(byName).toString());
            check("只列目录和受支持文档", byName.size() == 9, "size=" + byName.size());
            check("countDocs 只数文档", FileScanner.countDocs(byName) == 7,
                    "count=" + FileScanner.countDocs(byName));

            // ---- 2. 按导入 / 修改时间：最新在前，同时间按名称兜底，目录与文档各自分组
            List<DocItem> byTime = FileScanner.list(root, FileScanner.SORT_TIME);
            check("按时间：目录仍排在文档前", dirsFirst(byTime), names(byTime).toString());
            check("按时间：降序 + 同时间按名称兜底",
                    names(byTime).toString().equals(
                            "[alphaDir, BetaDir, e.pptx, b.pdf, c.docx, g.ppt, A.TXT, d.epub, f.doc]"),
                    names(byTime).toString());

            // ---- 3. 按查看时间但 prefs == null：不崩，退回名称顺序
            List<DocItem> byViewedNoPrefs = FileScanner.list(root, FileScanner.SORT_VIEWED);
            check("查看时间无偏好对象：退回名称顺序",
                    names(byViewedNoPrefs).toString().equals(names(byName).toString()),
                    names(byViewedNoPrefs).toString());

            // ---- 4. 类型标签与可列出类型
            check("类型标签 PDF/DOCX/TXT/EPUB/PPTX/DOC/PPT",
                    DocItem.of(new File(root, "b.pdf")).badge().equals("PDF")
                            && DocItem.of(new File(root, "c.docx")).badge().equals("DOCX")
                            && DocItem.of(new File(root, "A.TXT")).badge().equals("TXT")
                            && DocItem.of(new File(root, "d.epub")).badge().equals("EPUB")
                            && DocItem.of(new File(root, "e.pptx")).badge().equals("PPTX")
                            && DocItem.of(new File(root, "f.doc")).badge().equals("DOC")
                            && DocItem.of(new File(root, "g.ppt")).badge().equals("PPT")
                            && DocItem.dir(new File(root, "alphaDir")).badge().equals("目录"),
                    null);
            check("isListable 支持 7 种扩展名且大小写不敏感",
                    DocItem.isListable("a.PDF") && DocItem.isListable("a.docx")
                            && DocItem.isListable("a.DOC") && DocItem.isListable("a.txt")
                            && DocItem.isListable("a.epub") && DocItem.isListable("a.PPTX")
                            && DocItem.isListable("a.ppt")
                            && !DocItem.isListable("a.md") && !DocItem.isListable("a.png")
                            && !DocItem.isListable("noext"),
                    null);
            check("key 使用绝对路径（查看时间记录与进度共用的键）",
                    new File(root, "b.pdf").getAbsolutePath()
                            .equals(DocItem.of(new File(root, "b.pdf")).key()),
                    null);

            // ---- 5. 空边界
            check("dir == null 返回空列表", FileScanner.list(null).isEmpty(), null);
            check("不存在的目录返回空列表",
                    FileScanner.list(new File(root, "no-such-subdir")).isEmpty(), null);
        } finally {
            deleteTree(root);
        }

        System.out.println(failed == 0 ? "FILESCANNER_RESULT=OK"
                : "FILESCANNER_RESULT=FAIL(" + failed + ")");
        if (failed != 0) System.exit(1);
    }
}
