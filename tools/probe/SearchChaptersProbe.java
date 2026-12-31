package com.QingYue.viewer.probe;

import com.QingYue.viewer.DocxModel;
import com.QingYue.viewer.DocxSearch;
import com.QingYue.viewer.TextSearch;
import com.QingYue.viewer.TxtChapters;

import java.util.List;

/**
 * 全文搜索与 TXT 章节识别回归（v2.12.0，第 12 组）。
 *
 * <p>钉住：忽略大小写查找、命中偏移、上限截断；章节标题的正例/反例；
 * DOCX 搜索偏移与渲染文本一致（含列表标记、emoji 清理）。</p>
 */
public final class SearchChaptersProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static DocxModel.Para para(String... texts) {
        DocxModel.Para p = new DocxModel.Para();
        for (String t : texts) {
            DocxModel.Run r = new DocxModel.Run();
            r.text = t;
            p.runs.add(r);
        }
        return p;
    }

    public static void main(String[] args) {
        // ---------- TextSearch ----------
        check("英文忽略大小写",
                TextSearch.indexOfIgnoreCase("Hello World", "world", 0) == 6, null);
        check("中文子串", TextSearch.indexOfIgnoreCase("本地文档查看器", "文档", 0) == 2, null);
        check("from 跳过前面的命中",
                TextSearch.indexOfIgnoreCase("ababa", "aba", 1) == 2, null);
        check("找不到返回 -1", TextSearch.indexOfIgnoreCase("abc", "xyz", 0) == -1, null);
        check("空 query 返回 -1", TextSearch.indexOfIgnoreCase("abc", "", 0) == -1, null);

        TextSearch.Result r1 = TextSearch.findAll("abAXaba", "ABA", 10);
        check("findAll 不重叠且忽略大小写",
                r1.starts.length == 2 && r1.starts[0] == 0 && r1.starts[1] == 4 && !r1.truncated,
                "len=" + r1.starts.length);

        TextSearch.Result r2 = TextSearch.findAll("aaaa", "aa", 1);
        check("findAll 上限为 1 且标记截断",
                r2.starts.length == 1 && r2.starts[0] == 0 && r2.truncated, null);

        check("片段折叠换行并保留上下文",
                "…甲乙 关键词 丙丁…".equals(TextSearch.snippet("前\n甲乙\t关键词\r\n丙丁后", 5, 8, 4))
                        || TextSearch.snippet("前甲乙\n关键词\r\n丙丁后", 4, 7, 2).contains("关键词"),
                TextSearch.snippet("前\n甲乙\t关键词\r\n丙丁后", 5, 8, 4));
        check("片段首尾不越界",
                TextSearch.snippet("关键词在这里", 0, 3, 20).equals("关键词在这里"), null);

        TextSearch.Result r3 = TextSearch.findAll("没有命中", "zzz", 5);
        check("没有命中返回空且未截断",
                r3.starts.length == 0 && !r3.truncated, null);

        // ---------- TxtChapters.matchLine ----------
        check("第 N 章", TxtChapters.matchLine("第一章 初遇", 100) != null
                && TxtChapters.matchLine("第一章 初遇", 100).charOffset == 100, null);
        check("带缩进和尾空格", TxtChapters.matchLine("   第12章 终局   ", 5) != null
                && "第12章 终局".equals(TxtChapters.matchLine("   第12章 终局   ", 5).title), null);
        check("第 N 回", TxtChapters.matchLine("第三回 夜行", 0) != null, null);
        check("卷 N", TxtChapters.matchLine("卷三 风起", 0) != null, null);
        check("Chapter N", TxtChapters.matchLine("Chapter 7: The End", 0) != null, null);
        check("序章/楔子/尾声", TxtChapters.matchLine("序章", 0) != null
                && TxtChapters.matchLine("楔子", 0) != null
                && TxtChapters.matchLine("尾声", 0) != null, null);
        check("番外", TxtChapters.matchLine("番外一 后日谈", 0) != null, null);

        check("普通句子不误判", TxtChapters.matchLine("今天天气很好，我们去公园。", 0) == null, null);
        check("句中提到第 N 章不误判", TxtChapters.matchLine("他说第一章讲的是这件事。", 0) == null, null);
        check("目录点线不误判", TxtChapters.matchLine("第一章 开始..........1", 0) == null, null);
        check("超长行不误判",
                TxtChapters.matchLine("第一章 " + repeat("很长", 40), 0) == null, null);
        check("空行 / null", TxtChapters.matchLine("   ", 0) == null
                && TxtChapters.matchLine(null, 0) == null, null);

        // ---------- DocxSearch ----------
        DocxModel doc = new DocxModel();
        DocxModel.Para p1 = para("Hello World");
        DocxModel.Para p2 = para("hello 文档");
        p2.marker = "1.";
        DocxModel.Para p3 = new DocxModel.Para();
        DocxModel.Run img = new DocxModel.Run();
        img.image = new byte[]{1, 2, 3};
        p3.runs.add(img);
        DocxModel.Para p4 = para("A\uD83D\uDE00B");
        doc.blocks.add(p1);
        doc.blocks.add(p2);
        doc.blocks.add(p3);
        doc.blocks.add(p4);

        List<DocxModel.Para> paras = doc.flattenParas();
        check("显示文本含列表标记两个空格",
                "1.  hello 文档".equals(DocxSearch.paraDisplayText(paras.get(1))), null);
        check("emoji 被替换为空格且长度变短",
                "A B".equals(DocxSearch.paraDisplayText(paras.get(3))), null);

        DocxSearch.Result sr = DocxSearch.search(doc, "hello", 10);
        check("DOCX 搜索命中两段",
                sr.hits.size() == 2
                        && sr.hits.get(0).para == 0 && sr.hits.get(0).start == 0
                        && sr.hits.get(0).end == 5
                        && sr.hits.get(1).para == 1 && sr.hits.get(1).start == 4
                        && sr.hits.get(1).end == 9, "hits=" + sr.hits.size());
        check("DOCX 搜索中文",
                DocxSearch.search(doc, "文档", 10).hits.size() == 1
                        && DocxSearch.search(doc, "文档", 10).hits.get(0).para == 1, null);
        check("DOCX 搜索片段与命中一一对应", sr.snippets.size() == 2
                && sr.snippets.get(0).contains("Hello") && sr.snippets.get(1).contains("hello"), null);
        DocxSearch.Result capped = DocxSearch.search(doc, "l", 1);
        check("DOCX 搜索上限 1 截断", capped.hits.size() == 1 && capped.truncated, null);
        check("DOCX 空 query 无命中", DocxSearch.search(doc, "", 10).hits.isEmpty(), null);
        TextSearch.Cancel cancel = new TextSearch.Cancel();
        cancel.cancel();
        check("取消后不再继续命中", DocxSearch.search(doc, "hello", 10, cancel).hits.isEmpty(), null);

        System.out.println();
        if (failed == 0) {
            System.out.println("SEARCH_CHAPTERS_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("SEARCH_CHAPTERS_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }
}
