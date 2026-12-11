package com.QingYue.viewer.probe;

import com.QingYue.viewer.DocItem;
import com.QingYue.viewer.DocTypes;

/**
 * 文档类型判定的回归（v2.6.7）。规则很短，但"分享过来的文件没有扩展名"这类情况
 * 以前只能靠手试；现在这段逻辑是纯函数，直接钉死。
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.DocTypesProbe
 */
public final class DocTypesProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        check("扩展名 .pdf", DocTypes.resolve("a.pdf", null) == DocItem.TYPE_PDF, null);
        check("扩展名大写 .PDF", DocTypes.resolve("A.PDF", null) == DocItem.TYPE_PDF, null);
        check("扩展名优先于 MIME",
                DocTypes.resolve("a.txt", "application/pdf") == DocItem.TYPE_TXT, null);
        check("没扩展名时看 MIME: pdf",
                DocTypes.resolve("下载", "application/pdf") == DocItem.TYPE_PDF, null);
        check("没扩展名时看 MIME: text/plain",
                DocTypes.resolve(null, "text/plain") == DocItem.TYPE_TXT, null);
        check("没扩展名时看 MIME: epub",
                DocTypes.resolve("book", "application/epub+zip") == DocItem.TYPE_EPUB, null);
        check("没扩展名时看 MIME: pptx",
                DocTypes.resolve("slides",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation")
                        == DocItem.TYPE_PPTX, null);
        // Word 这两条是 v2.8.3 补的：分享进来的 docx 名字往往没有扩展名，
        // 之前只靠 MIME，而这里没认 Word，于是「明明能打开的 docx 提示不支持」。
        check("没扩展名时看 MIME: docx",
                DocTypes.resolve("合同",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                        == DocItem.TYPE_DOCX, null);
        check("没扩展名时看 MIME: 老 doc",
                DocTypes.resolve("report", "application/msword") == DocItem.TYPE_DOC,
                null);
        check("老 ppt 的 MIME 归到 PPTX 分支",
                DocTypes.resolve("x", "application/vnd.ms-powerpoint") == DocItem.TYPE_PPTX, null);
        check("都认不出来 → OTHER",
                DocTypes.resolve("a.bin", "application/octet-stream") == DocItem.TYPE_OTHER, null);
        check("null 名字 + null MIME 不崩",
                DocTypes.resolve(null, null) == DocItem.TYPE_OTHER, null);

        System.out.println();
        if (failed == 0) {
            System.out.println("DOC_TYPES_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("DOC_TYPES_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
