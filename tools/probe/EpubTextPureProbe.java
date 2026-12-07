package com.QingYue.viewer.probe;

import com.QingYue.viewer.EpubLoader;

/**
 * EPUB 的 HTML → 纯文本 / 实体解码的回归（v2.8.2）。
 *
 * v2.8.2 把 EpubLoader 里十几条正则改成预编译常量，这段逻辑以前只能靠真机
 * 打开整本书看效果；现在把两条纯函数的输入输出钉死，改正则时能立刻发现行为变化。
 * 期望值来自修改前的代码输出（基准真值），只有数字实体一组是 v2.8.2 的新行为：
 *  - {@code &#0;} → U+FFFD（以前原样输出 NUL）；
 *  - {@code &#xD800;} 孤立代理 → U+FFFD（以前输出半个代理，写出时变成 '?'）；
 *  - {@code &#151;} 这类 0x80~0x9F → Windows-1252 对照字符（以前是不可见控制码）。
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.EpubTextPureProbe
 *       （纯 Java，也可直接 javac + java 在 JVM 上跑）
 */
public final class EpubTextPureProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static void eq(String name, String expect, String actual) {
        check(name, expect.equals(actual), "expect=" + esc(expect) + " actual=" + esc(actual));
    }

    /** 把不可见字符转成可见转义，失败时能看清差在哪。 */
    private static String esc(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F)) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }

    public static void main(String[] args) {
        String FFFD = "\uFFFD";

        // ---------------- htmlToText：结构 → 换行 ----------------
        eq("去掉行内标签，保留文字",
                "Hello world, & welcome <to> EPUB.",
                EpubLoader.htmlToText("<p>Hello <b>world</b>, &amp; welcome &lt;to&gt; EPUB.</p>"));
        eq("script / style / head / title 整块剔除",
                "Body text",
                EpubLoader.htmlToText("<html><head><title>ignored</title><style>p{}</style></head>"
                        + "<body><p>Body text</p></body></html>"));
        eq("script 内容里的伪标签也不算正文",
                "real text",
                EpubLoader.htmlToText("<script>var x = '<p>not text</p>';</script><p>real text</p>"));
        eq("<br> 变换行",
                "Line one\nLine two\nLine three",
                EpubLoader.htmlToText("<div>Line one<br/>Line two<br>Line three</div>"));
        eq("块级闭合标签变换行",
                "Para A\nPara B\nTitle\nItem 1\nItem 2",
                EpubLoader.htmlToText("<p>Para A</p><p>Para B</p><h1>Title</h1>"
                        + "<ul><li>Item 1</li><li>Item 2</li></ul>"));
        eq("表格：单元格之间空格，行之间换行",
                "r1c1 r1c2\nr2c1 r2c2",
                EpubLoader.htmlToText("<table><tr><td>r1c1</td><td>r1c2</td></tr>"
                        + "<tr><td>r2c1</td><td>r2c2</td></tr></table>"));
        eq("注释剔除",
                "after comment",
                EpubLoader.htmlToText("<!-- a comment --><p>after comment</p><!-- another -->"));
        eq("hr 变换行",
                "a\nb",
                EpubLoader.htmlToText("<p>a<hr>b</p>"));
        eq("空白折叠：行内空白合成一个空格，三个以上换行折叠成两个",
                "spaces and tabs\n\nand\nnewlines",
                EpubLoader.htmlToText("<p>  spaces   and\ttabs\n\n\n and   \n newlines  </p>"));
        eq("只有空白 → 空串", "", EpubLoader.htmlToText("   "));
        eq("没有标签的纯文本原样返回", "plain text without tags",
                EpubLoader.htmlToText("plain text without tags"));
        eq("空输入 → 空串", "", EpubLoader.htmlToText(""));

        // ---------------- decodeEntities：命名实体 ----------------
        eq("常用命名实体",
                "中文 文本—…“引号”",
                EpubLoader.decodeEntities("中文&nbsp;文本&mdash;&hellip;&ldquo;引号&rdquo;"));
        eq("&amp;amp; 只解一层（不递归）",
                "&amp;",
                EpubLoader.decodeEntities("&amp;amp;"));

        // ---------------- decodeEntities：数字实体 ----------------
        eq("十进制 / 十六进制 / 增补平面",
                "中文 — — \uD83D\uDE00",
                EpubLoader.decodeEntities("&#20013;&#x6587; &#8212; &#x2014; &#x1F600;"));
        eq("写坏的数字实体原样保留",
                "broken &#xZZ; and &#abc; and &unknown; stay",
                EpubLoader.decodeEntities("broken &#xZZ; and &#abc; and &unknown; stay"));
        eq("&#0; → U+FFFD（v2.8.2）", FFFD, EpubLoader.decodeEntities("&#0;"));
        eq("&#xD800; 孤立代理 → U+FFFD（v2.8.2）", FFFD + " " + FFFD,
                EpubLoader.decodeEntities("&#xD800; &#55296;"));
        eq("0x80~0x9F → Windows-1252（v2.8.2）",
                "a—b…c’d“e",
                EpubLoader.decodeEntities("a&#151;b&#133;c&#146;d&#147;e"));
        eq("0x80~0x9F 中无映射的位置保留原码点",
                "x\u0081y\u008Dz",
                EpubLoader.decodeEntities("x&#129;y&#141;z"));
        eq("超出 0x10FFFF 的实体原样保留（不崩）",
                "over &#x110000; end",
                EpubLoader.decodeEntities("over &#x110000; end"));

        System.out.println();
        if (failed == 0) {
            System.out.println("EPUB_TEXT_PURE_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("EPUB_TEXT_PURE_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
