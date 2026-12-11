package com.QingYue.viewer.probe;

import com.QingYue.viewer.EpubLoader;

import java.io.File;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * htmlToText 的差分探针：把 v2.8.2 的旧实现逐字复制在下面，和新实现比输出。
 *
 * 为什么不用"期望字符串"那种写法：htmlToText 的输入是整本 XHTML，边界情况太多
 * （属性里带 '>' 的标签、注释、script 里含 '<'、连续空行、CRLF），手写期望值既写不全
 * 也看不出改哪一处导致了差异。这里直接喂真实书稿，**逐字节比对**，任何一处不同都打印
 * 首个差异位置的上下文。
 *
 * 用法：
 *   bash tools/bench/run_diff.sh [样本目录]         # 纯 JVM，不需要 Android
 *   （等价于 javac 后 java com.QingYue.viewer.probe.EpubTextDiffProbe <dir>）
 *
 * 输出最后一行 EPUB_DIFF_RESULT=OK/MISMATCH，便于脚本判定。
 */
public final class EpubTextDiffProbe {

    // ---- 下面是 v2.8.2 的旧实现，只用于对比，不要跟着新实现一起改 ----
    private static final Pattern OLD_SCRIPT =
            Pattern.compile("(?is)<(script|style|head|title)\\b.*?</\\1\\s*>");
    private static final Pattern OLD_COMMENT = Pattern.compile("(?is)<!--.*?-->");
    private static final Pattern OLD_BR = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern OLD_BLOCK_END =
            Pattern.compile("(?i)</(p|div|h[1-6]|li|tr|blockquote|section|article|figcaption)\\s*>");
    private static final Pattern OLD_HR = Pattern.compile("(?i)<(hr|/tr)\\s*/?>");
    private static final Pattern OLD_TD = Pattern.compile("(?i)</t[dh]\\s*>");
    private static final Pattern OLD_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern OLD_SPACES = Pattern.compile("[ \\t\\x0B\\f\\r]+");
    private static final Pattern OLD_NL_PAD = Pattern.compile(" *\\n *");
    private static final Pattern OLD_NL_MANY = Pattern.compile("\\n{3,}");

    private static String oldHtmlToText(String html) {
        String s = html;
        s = OLD_SCRIPT.matcher(s).replaceAll(" ");
        s = OLD_COMMENT.matcher(s).replaceAll(" ");
        s = OLD_BR.matcher(s).replaceAll("\n");
        s = OLD_BLOCK_END.matcher(s).replaceAll("\n");
        s = OLD_HR.matcher(s).replaceAll("\n");
        s = OLD_TD.matcher(s).replaceAll(" ");
        s = OLD_TAG.matcher(s).replaceAll("");
        s = EpubLoader.decodeEntities(s);      // 实体解码这轮没改，直接复用
        s = OLD_SPACES.matcher(s).replaceAll(" ");
        s = OLD_NL_PAD.matcher(s).replaceAll("\n");
        s = OLD_NL_MANY.matcher(s).replaceAll("\n\n");
        return s.trim();
    }
    // ---- 旧实现结束 ----

    private static int cases;
    private static int failed;

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "build/bench-samples");

        // 1) 手写边界样本：专挑正则合并最容易出事的地方
        String[] edges = {
                "<p>普通段落</p>",
                "<script>if (a < b) { x = '</p>'; }</script><p>正文</p>",
                "<!-- <p>注释里的标签</p> --><p>正文</p>",
                "<style>p{color:red}</style><p>正文</p>",
                "<div>块一</div><div>块二</div>",
                "<h1>标题</h1><h2>小标题</h2>",
                "行一<br>行二<br/>行三",
                "<hr><p>分隔线后</p>",
                "<table><tr><td>甲</td><td>乙</td></tr><tr><td>丙</td><td>丁</td></tr></table>",
                "<blockquote>引用</blockquote><section>节</section><article>文</article>",
                "<p>a &amp; b &lt; c &gt; d</p>",
                "<p>&amp;lt; 双重转义</p>",
                "<p>&#151; &#133; &#146; &#0;</p>",
                "<p>  多余   空格\t和\r\n换行  </p>",
                "<p>连续</p>\n\n\n\n<p>空行</p>",
                "<p>属性里带>的标签 <span title=\"a>b\">文字</span></p>",
                "<p >未闭合段落<br",
                "<p>emoji 😀👨‍👩‍👧‍👦 混排</p>",
                "",
                "   ",
        };
        for (String html : edges) diff("edge#" + cases, html);

        // 2) 真实书稿：每章当一条用例
        List<File> epubs = new ArrayList<>();
        collect(dir, epubs);
        for (File f : epubs) {
            if (!f.getName().toLowerCase().endsWith(".epub")) continue;
            try (ZipFile zip = new ZipFile(f)) {
                Enumeration<? extends ZipEntry> e = zip.entries();
                int i = 0;
                while (e.hasMoreElements()) {
                    ZipEntry ze = e.nextElement();
                    String n = ze.getName().toLowerCase();
                    if (ze.isDirectory() || !(n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm"))) {
                        continue;
                    }
                    String html = new String(read(zip, ze), "UTF-8");
                    diff(f.getName() + "#" + (i++), html);
                }
            } catch (Throwable t) {
                System.out.println("  SKIP  " + f.getName() + " " + t.getClass().getSimpleName());
            }
        }

        System.out.println("EPUB_DIFF_CASES=" + cases + " MISMATCH=" + failed);
        System.out.println("EPUB_DIFF_RESULT=" + (failed == 0 ? "OK" : "MISMATCH"));
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void diff(String name, String html) {
        cases++;
        String a = oldHtmlToText(html);
        String b = EpubLoader.htmlToText(html);
        if (a.equals(b)) return;
        failed++;
        int at = 0;
        while (at < a.length() && at < b.length() && a.charAt(at) == b.charAt(at)) at++;
        System.out.println("  FAIL  " + name + " 首个差异 @" + at);
        System.out.println("        old=" + esc(a.substring(Math.max(0, at - 20), Math.min(a.length(), at + 30))));
        System.out.println("        new=" + esc(b.substring(Math.max(0, at - 20), Math.min(b.length(), at + 30))));
    }

    private static String esc(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    private static void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else out.add(f);
        }
    }

    private static byte[] read(ZipFile zip, ZipEntry ze) throws Exception {
        try (java.io.InputStream in = zip.getInputStream(ze);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
