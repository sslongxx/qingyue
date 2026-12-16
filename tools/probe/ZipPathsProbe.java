package com.QingYue.viewer.probe;

import com.QingYue.viewer.ZipPaths;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * zip 路径解析的回归探针（v2.8.4）。
 *
 * <p>钉住的 bug：EPUB 的 OPF/spine 里 href 是 URL，空格写成 {@code %20}、中文写成
 * {@code %E5%BA%8F}，而 zip 条目名是解码后的真名。旧实现直接 {@code zip.getEntry(path)}，
 * 于是这类书「整章空白」——目录点了没反应，读到的是空字符串，而且不报错。
 * docx 的关系文件 Target 同理，命中不到就是「图片全丢」。</p>
 *
 * <p>同时钉住三种不能破坏的边界：{@code +} 不能被当成空格（那是 query 的规则）、
 * 文件名里真的带 {@code %} 时不能因解码失败放弃查找、找不到时必须返回 null 而不是乱指一个条目。</p>
 *
 * <p>纯 {@code java.util.zip}，普通 JVM 直接跑：
 * {@code bash tools/bench/run_pure.sh}（已并入）</p>
 */
public final class ZipPathsProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static void put(ZipOutputStream zos, String name, String text) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(text.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static boolean has(ZipFile zip, String path) {
        return ZipPaths.find(zip, path) != null;
    }

    private static String nameOf(ZipFile zip, String path) {
        ZipEntry e = ZipPaths.find(zip, path);
        return e == null ? "<null>" : e.getName();
    }

    public static void main(String[] args) throws Exception {
        File tmp = File.createTempFile("zippaths-probe", ".zip");
        try {
            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(tmp))) {
                put(zos, "OEBPS/chapter 1.xhtml", "chapter one");
                put(zos, "OEBPS/\u5e8f\u7ae0.xhtml", "preface");
                put(zos, "word/media/image 1.png", "png-bytes");
                put(zos, "OEBPS/a+b.xhtml", "plus");
                put(zos, "OEBPS/100%.xhtml", "percent");
                put(zos, "META-INF/container.xml", "<container/>");
                StringBuilder big = new StringBuilder();
                for (int i = 0; i < 4096; i++) big.append('a');
                put(zos, "OEBPS/big.txt", big.toString());
            }

            try (ZipFile zip = new ZipFile(tmp)) {
                // ---- 1. 原样路径（回归基线）
                check("精确路径能命中", has(zip, "OEBPS/chapter 1.xhtml"), null);
                check("内容一致",
                        "chapter one".equals(new String(
                                ZipPaths.readBytes(zip, "OEBPS/chapter 1.xhtml"), StandardCharsets.UTF_8)),
                        null);

                // ---- 2. 前导斜杠
                check("带前导斜杠也能命中", has(zip, "/OEBPS/chapter 1.xhtml"), null);
                check("不带前导斜杠也能命中", has(zip, "META-INF/container.xml"), null);

                // ---- 3. 本次修的核心：URL 编码
                check("%20 空格（旧实现失败）", has(zip, "OEBPS/chapter%201.xhtml"),
                        nameOf(zip, "OEBPS/chapter%201.xhtml"));
                check("%20 内容正确",
                        "chapter one".equals(new String(
                                ZipPaths.readBytes(zip, "OEBPS/chapter%201.xhtml"), StandardCharsets.UTF_8)),
                        null);
                // 「序章」的 UTF-8 百分号编码
                check("中文 %E5%BA%8F%E7%AB%A0（旧实现失败）",
                        has(zip, "OEBPS/%E5%BA%8F%E7%AB%A0.xhtml"),
                        nameOf(zip, "OEBPS/%E5%BA%8F%E7%AB%A0.xhtml"));
                check("带前导斜杠 + 百分号编码",
                        has(zip, "/OEBPS/chapter%201.xhtml"), null);
                check("docx 图片路径 %20",
                        has(zip, "word/media/image%201.png"), nameOf(zip, "word/media/image%201.png"));
                check("百分号编码的图片内容正确",
                        "png-bytes".equals(new String(
                                ZipPaths.readBytes(zip, "word/media/image%201.png"),
                                StandardCharsets.UTF_8)),
                        null);

                // ---- 4. '+' 不能当空格
                check("路径里的 + 原样命中", has(zip, "OEBPS/a+b.xhtml"), null);
                check("percentDecode 不把 + 变空格",
                        "a+b".equals(ZipPaths.percentDecode("a+b")),
                        ZipPaths.percentDecode("a+b"));
                check("percentDecode 正确解 %2B 成 +",
                        "a+b".equals(ZipPaths.percentDecode("a%2Bb")),
                        ZipPaths.percentDecode("a%2Bb"));

                // ---- 5. 真的 % （非法转义）不能把查找搞崩
                check("文件名含裸 % 时仍能命中", has(zip, "OEBPS/100%.xhtml"), null);
                check("percentDecode 遇到非法转义原样返回",
                        "100%.xhtml".equals(ZipPaths.percentDecode("100%.xhtml")),
                        ZipPaths.percentDecode("100%.xhtml"));

                // ---- 6. 兜底：路径前缀算错时按文件名找
                check("路径前缀错误按文件名兜底", has(zip, "wrong/dir/chapter 1.xhtml"),
                        nameOf(zip, "wrong/dir/chapter 1.xhtml"));

                // ---- 7. 确实不存在的必须返回 null
                check("不存在的条目返回 null", !has(zip, "OEBPS/nope.xhtml"), null);
                check("readBytes 对不存在条目返回 null",
                        ZipPaths.readBytes(zip, "OEBPS/nope.xhtml") == null, null);
                check("空路径返回 null", !has(zip, ""), null);
                check("null 路径返回 null", ZipPaths.find(zip, null) == null, null);

                // ---- 8. 重复解码一次不会把已有 % 吃掉（%2520 应解成 %20，不是空格）
                check("percentDecode 解 %25 成 %",
                        "%20".equals(ZipPaths.percentDecode("%2520")),
                        ZipPaths.percentDecode("%2520"));

                // ---- 9. 单条目大小上限（P1，v2.9.8）：超限必须返回 null，不能整包读进内存
                check("超限条目返回 null",
                        ZipPaths.readBytes(zip, "OEBPS/big.txt", 1024) == null, null);
                byte[] exact = ZipPaths.readBytes(zip, "OEBPS/big.txt", 4096);
                check("恰好等于上限仍可读",
                        exact != null && exact.length == 4096,
                        exact == null ? "null" : String.valueOf(exact.length));
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }

        System.out.println(failed == 0 ? "ZIP_PATHS_RESULT=OK" : "ZIP_PATHS_RESULT=FAIL(" + failed + ")");
        if (failed != 0) System.exit(1);
    }
}
