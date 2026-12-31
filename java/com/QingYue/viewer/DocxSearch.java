package com.QingYue.viewer;

import java.util.ArrayList;
import java.util.List;

/**
 * DOCX 全文搜索（v2.12.0）。
 *
 * <p>搜索文本与 DocxView 实际画出来的文字保持一致：
 * 列表标记 + 两个空格、run 文本经过 {@link TextCompat#sanitize} 且 tab 转空格、
 * 图片跳过、lineBreak 转换行。命中位置是「该段显示文本」里的 char 下标，
 * 渲染层直接拿它加 BackgroundColorSpan 即可，不需要再做坐标换算。</p>
 */
public final class DocxSearch {

    public static final class Hit {
        public final int para;
        public final int start;
        public final int end;

        public Hit(int para, int start, int end) {
            this.para = para;
            this.start = start;
            this.end = end;
        }
    }

    public static final class Result {
        public final List<Hit> hits;
        /** 与 hits 一一对应的上下文片段（结果列表用）。 */
        public final List<String> snippets;
        public final boolean truncated;

        Result(List<Hit> hits, List<String> snippets, boolean truncated) {
            this.hits = hits;
            this.snippets = snippets;
            this.truncated = truncated;
        }
    }

    private DocxSearch() {
    }

    /** 一段在阅读视图里实际显示的文字（不含样式 span）。 */
    public static String paraDisplayText(DocxModel.Para p) {
        if (p == null) return "";
        StringBuilder sb = new StringBuilder();
        if (p.marker != null && p.marker.length() > 0) {
            sb.append(p.marker).append("  ");
        }
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) continue;
            if (r.text != null && r.text.length() > 0) {
                sb.append(TextCompat.sanitize(r.text).replace('\t', ' '));
            }
            if (r.lineBreak) sb.append('\n');
        }
        return sb.toString();
    }

    /** 在整篇文档里搜索，最多 max 个命中；按段落顺序返回。 */
    public static Result search(DocxModel doc, String query, int max) {
        return search(doc, query, max, null);
    }

    public static Result search(DocxModel doc, String query, int max, TextSearch.Cancel cancel) {
        List<Hit> hits = new ArrayList<Hit>();
        List<String> snippets = new ArrayList<String>();
        if (doc == null || query == null || query.length() == 0 || max <= 0) {
            return new Result(hits, snippets, false);
        }
        List<DocxModel.Para> paras = doc.flattenParas();
        boolean truncated = false;
        for (int i = 0; i < paras.size(); i++) {
            if (cancel != null && cancel.isCancelled()) break;
            String text = paraDisplayText(paras.get(i));
            if (text.length() < query.length()) continue;
            TextSearch.Result r = TextSearch.findAll(text, query,
                    Math.max(0, max - hits.size()));
            for (int k = 0; k < r.starts.length; k++) {
                int s = r.starts[k];
                hits.add(new Hit(i, s, s + query.length()));
                snippets.add(TextSearch.snippet(text, s, s + query.length(), 22));
            }
            if (hits.size() >= max) {
                truncated = r.truncated;
                if (!truncated) {
                    // 当前段正好用完上限：再看后面是否还有命中，避免刚好 max 个也显示成 max+
                    for (int j = i + 1; j < paras.size(); j++) {
                        if (cancel != null && cancel.isCancelled()) break;
                        String rest = paraDisplayText(paras.get(j));
                        if (TextSearch.indexOfIgnoreCase(rest, query, 0) >= 0) {
                            truncated = true;
                            break;
                        }
                    }
                }
                break;
            }
        }
        return new Result(hits, snippets, truncated);
    }
}
