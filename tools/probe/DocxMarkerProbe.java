package com.QingYue.viewer.probe;

import com.QingYue.viewer.DocxModel;

/**
 * 列表编号文本的回归（v2.8.2）。
 *
 * 修的 bug：字母编号用 (char)('a' + index % 26) 算，index 从 1 起，第一项显示成 b、
 * 第 26 项显示成 a，大小写都错。现在经 letterOffset 先减 1 再取模，首项 a / A、第 26 项 z / Z。
 * 小数和罗马数字当时是对的，这里一并钉住防回归。
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.DocxMarkerProbe
 *       （本探针不依赖 android.*，也可直接 javac + java 在 JVM 上跑）
 */
public final class DocxMarkerProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static String marker(int fmt, int index) {
        return DocxModel.marker(fmt, index, null);
    }

    public static void main(String[] args) {
        check("小数 #1 → 1.", "1.".equals(marker(DocxModel.FMT_DECIMAL, 1)), marker(DocxModel.FMT_DECIMAL, 1));
        check("小数 #3 → 3.", "3.".equals(marker(DocxModel.FMT_DECIMAL, 3)), marker(DocxModel.FMT_DECIMAL, 3));

        // 下面 5 条是这次修的：修复前分别输出 b. c. a. B. A.
        check("小写字母 #1 → a.",
                "a.".equals(marker(DocxModel.FMT_LOWER_LETTER, 1)), marker(DocxModel.FMT_LOWER_LETTER, 1));
        check("小写字母 #2 → b.",
                "b.".equals(marker(DocxModel.FMT_LOWER_LETTER, 2)), marker(DocxModel.FMT_LOWER_LETTER, 2));
        check("小写字母 #26 → z.",
                "z.".equals(marker(DocxModel.FMT_LOWER_LETTER, 26)), marker(DocxModel.FMT_LOWER_LETTER, 26));
        check("大写字母 #1 → A.",
                "A.".equals(marker(DocxModel.FMT_UPPER_LETTER, 1)), marker(DocxModel.FMT_UPPER_LETTER, 1));
        check("大写字母 #26 → Z.",
                "Z.".equals(marker(DocxModel.FMT_UPPER_LETTER, 26)), marker(DocxModel.FMT_UPPER_LETTER, 26));
        check("小写字母 #27 回绕 → a.",
                "a.".equals(marker(DocxModel.FMT_LOWER_LETTER, 27)), marker(DocxModel.FMT_LOWER_LETTER, 27));
        check("编号 0（文档 start 写错）不出现 'a' 之前的字符",
                "z.".equals(marker(DocxModel.FMT_LOWER_LETTER, 0)), marker(DocxModel.FMT_LOWER_LETTER, 0));

        check("小写罗马 #1 → i.",
                "i.".equals(marker(DocxModel.FMT_LOWER_ROMAN, 1)), marker(DocxModel.FMT_LOWER_ROMAN, 1));
        check("大写罗马 #4 → IV.",
                "IV.".equals(marker(DocxModel.FMT_UPPER_ROMAN, 4)), marker(DocxModel.FMT_UPPER_ROMAN, 4));
        check("项目符号 → •",
                "\u2022".equals(marker(DocxModel.FMT_BULLET, 1)), marker(DocxModel.FMT_BULLET, 1));
        check("无编号 → 空串",
                "".equals(marker(DocxModel.FMT_NONE, 1)), marker(DocxModel.FMT_NONE, 1));

        // lvlText 模板：Word 里常见 "%1)" 这种
        check("模板 %1) 套用字母编号",
                "a)".equals(DocxModel.marker(DocxModel.FMT_LOWER_LETTER, 1, "%1)")),
                DocxModel.marker(DocxModel.FMT_LOWER_LETTER, 1, "%1)"));

        System.out.println();
        if (failed == 0) {
            System.out.println("DOCX_MARKER_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("DOCX_MARKER_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
