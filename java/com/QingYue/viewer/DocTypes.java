package com.QingYue.viewer;

/**
 * 「这份文件该按什么类型打开」的判定（v2.6.7 从 ReaderActivity 抽出来）。
 *
 * 先看扩展名，扩展名认不出来才 sniff MIME（分享/打开方式常常只给 MIME、
 * 或者给一个没有扩展名的名字）。抽成纯函数是为了能用探针钉住这些规则 ——
 * 这段逻辑以前埋在 onCreate 的分支里，改一行都不好看后果。
 */
public final class DocTypes {

    private DocTypes() {
    }

    /**
     * @param fileName 文件名（可能没有扩展名，甚至为 null）
     * @param mime     来源给的 MIME（可能为 null）
     * @return {@link DocItem} 里的 TYPE_* 常量
     */
    public static int resolve(String fileName, String mime) {
        int byName = DocItem.typeOf(fileName);
        if (byName != DocItem.TYPE_OTHER) return byName;
        return fromMime(mime);
    }

    /** 只看 MIME 的判定；认不出来返回 TYPE_OTHER。 */
    public static int fromMime(String mime) {
        if (mime == null) return DocItem.TYPE_OTHER;
        String m = mime.toLowerCase(java.util.Locale.ROOT);
        if (m.startsWith("text/")) return DocItem.TYPE_TXT;
        if ("application/pdf".equals(m)) return DocItem.TYPE_PDF;
        if (m.contains("epub")) return DocItem.TYPE_EPUB;
        if (m.contains("presentationml") || m.contains("powerpoint")) return DocItem.TYPE_PPTX;
        // Word 不能漏：从微信 / QQ / 浏览器「用其他应用打开」时，Intent 往往只带 MIME、
        // 名字是没有扩展名的，这时只能靠这里认。漏了就会提示「不支持这个文件」，
        // 用户看到的是「明明能打开的 docx 打不开」。
        if (m.contains("wordprocessingml")) return DocItem.TYPE_DOCX;
        if (m.contains("msword")) return DocItem.TYPE_DOC;
        return DocItem.TYPE_OTHER;
    }
}
