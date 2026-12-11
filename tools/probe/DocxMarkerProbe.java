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

        // ---- 多级编号（v2.8.4 修的 bug）
        // 旧实现只有 replace("%1", s).replace("%2", s)，两个占位都填当前级编号，
        // 二级列表 "1.3." 会显示成 "3.3."。下面这组用例在旧实现上全部失败。
        java.util.List<DocxModel.NumLevel> levels = new java.util.ArrayList<>();
        DocxModel.NumLevel l0 = new DocxModel.NumLevel();
        l0.numFmt = DocxModel.FMT_DECIMAL;
        l0.lvlText = "%1.";
        DocxModel.NumLevel l1 = new DocxModel.NumLevel();
        l1.numFmt = DocxModel.FMT_DECIMAL;
        l1.lvlText = "%1.%2.";
        DocxModel.NumLevel l2 = new DocxModel.NumLevel();
        l2.numFmt = DocxModel.FMT_DECIMAL;
        l2.lvlText = "%1.%2.%3.";
        levels.add(l0);
        levels.add(l1);
        levels.add(l2);

        String two = DocxModel.marker(DocxModel.FMT_DECIMAL, 3, "%1.%2.", levels, new int[]{1, 3});
        check("二级 1.3.（旧实现输出 3.3.）", "1.3.".equals(two), two);

        String three = DocxModel.marker(DocxModel.FMT_DECIMAL, 4, "%1.%2.%3.",
                levels, new int[]{2, 1, 4});
        check("三级 2.1.4.（旧实现输出 4.4.4.）", "2.1.4.".equals(three), three);

        // 父级换了格式：一级大写罗马、二级小写字母
        java.util.List<DocxModel.NumLevel> mixed = new java.util.ArrayList<>();
        DocxModel.NumLevel m0 = new DocxModel.NumLevel();
        m0.numFmt = DocxModel.FMT_UPPER_ROMAN;
        m0.lvlText = "%1.";
        DocxModel.NumLevel m1 = new DocxModel.NumLevel();
        m1.numFmt = DocxModel.FMT_LOWER_LETTER;
        m1.lvlText = "%1.%2)";
        mixed.add(m0);
        mixed.add(m1);
        String mix = DocxModel.marker(DocxModel.FMT_LOWER_LETTER, 2, "%1.%2)", mixed, new int[]{4, 2});
        check("混合格式 IV.b)（父罗马本字母）", "IV.b)".equals(mix), mix);

        // 父级还没出现（文档结构异常）：不能留下 "%1" 字样
        String noParent = DocxModel.marker(DocxModel.FMT_DECIMAL, 5, "%1.%2.", levels, new int[]{0, 5});
        check("父级缺失时不残留 %1 占位", !noParent.contains("%"), noParent);

        // levels / values 传 null 时退回旧语义，单级列表必须完全不变
        check("null levels/values 时单级行为不变",
                "7.".equals(DocxModel.marker(DocxModel.FMT_DECIMAL, 7, "%1.", null, null)),
                DocxModel.marker(DocxModel.FMT_DECIMAL, 7, "%1.", null, null));

        // 项目符号不套模板
        String bullet = DocxModel.marker(DocxModel.FMT_BULLET, 3, "%1.", levels, new int[]{1, 3});
        check("项目符号不走模板", "\u2022".equals(bullet), bullet);

        // 同一级在模板里出现两次（Word 里手改样式时能遇到）
        String twice = DocxModel.marker(DocxModel.FMT_DECIMAL, 5, "%1-%1", levels, new int[]{5});
        check("同一级出现两次", "5-5".equals(twice), twice);

        System.out.println();
        if (failed == 0) {
            System.out.println("DOCX_MARKER_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("DOCX_MARKER_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
