package com.QingYue.viewer;

import java.util.List;

/**
 * 从 docx 模型里取「可复制的纯文本」（v2.7.0 起 docx 只读，编辑与写回已删除）。
 *
 * 这里只做两件事：把一段的所有 run 拼起来、把整篇按段落拼起来。
 * 刻意不 import android.*，所以复制出来的内容能在 app_process 探针里逐字核对
 * （tools/probe/DocxTextProbe）—— 以前编辑流程整块绑在 Activity 上，一行都没法自动验证。
 *
 * 几条规则：
 * - 图片 run 跳过（剪贴板里放不了图）；
 * - 段落标记（列表的 "•" / "3."）保留：它出现在屏幕上，复制出去也该带着；
 * - {@code Run.lineBreak} 输出成 '\n'，段落之间也用一个 '\n' 连接；
 * - 空段落（分段符、图片段）不单独占一行，避免复制出来一堆空行。
 */
public final class DocxText {

    private DocxText() {
    }

    /** 一段的文字；不含段落标记时就是纯 run 文本。 */
    public static String paraText(DocxModel.Para p) {
        if (p == null) return "";
        StringBuilder sb = new StringBuilder();
        if (p.marker != null && p.marker.length() > 0) {
            sb.append(p.marker).append(' ');
        }
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) continue;
            if (r.text != null) sb.append(r.text);
            if (r.lineBreak) sb.append('\n');
        }
        // 段尾的换行没有意义（段落之间由 allText 统一补）
        int end = sb.length();
        while (end > 0 && (sb.charAt(end - 1) == '\n' || sb.charAt(end - 1) == '\r')) end--;
        sb.setLength(end);
        return sb.toString();
    }

    /** 整篇文字：按文档顺序（含表格单元格里的段落）用换行连接，跳过空段。 */
    public static String allText(DocxModel doc) {
        if (doc == null) return "";
        StringBuilder sb = new StringBuilder();
        List<DocxModel.Para> paras = doc.flattenParas();
        for (int i = 0; i < paras.size(); i++) {
            String t = paraText(paras.get(i)).trim();
            if (t.length() == 0) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString();
    }
}
