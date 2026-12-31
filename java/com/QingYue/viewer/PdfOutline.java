package com.QingYue.viewer;

import java.io.File;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从 PDF 里读取文档内置大纲（书签 / 目录）。
 *
 * <p>{@code PdfRenderer} 只渲染页面位图，不暴露文档书签；这里复用 {@link PdfObjects}：
 * Catalog → /Outlines → /First /Next 遍历条目，/Title 解码（UTF‑16BE BOM 或
 * PDFDocEncoding 兼容的 Latin-1），/Dest 或 /A /GoTo /D 解析为 0 起的页码。
 * 同时支持页树 /Pages 的页号映射、Catalog /Dests 字典与 /Names /Dests 名字树。</p>
 *
 * <p>和 {@link PdfLinks} 一样：解析失败、加密、没有大纲都返回空列表，绝不抛异常，
 * 不能因为大纲影响文档正常打开。</p>
 */
public final class PdfOutline {

    public static final class Entry {
        public final String title;
        /** 0 为顶层，子条目 +1。 */
        public final int depth;
        /** 目标页（0 起）；解析不出目标页为 -1。 */
        public final int page;

        public Entry(String title, int depth, int page) {
            this.title = title;
            this.depth = depth;
            this.page = page;
        }
    }

    private static final int MAX_DEPTH = 32;
    private static final int MAX_ENTRIES = 2000;
    private static final int MAX_TREE_DEPTH = 64;

    private final PdfObjects o;
    private final Map<Integer, Integer> pageIndex = new HashMap<Integer, Integer>();
    private final Map<String, Object> namedDests = new HashMap<String, Object>();
    private final List<Entry> entries = new ArrayList<Entry>();

    private PdfOutline(PdfObjects o) {
        this.o = o;
    }

    /** 读取内置大纲；没有大纲或解析不了返回空列表（不会是 null）。 */
    public static List<Entry> load(File f) {
        PdfObjects o = PdfObjects.open(f);
        if (o == null) return new ArrayList<Entry>();
        try {
            PdfOutline p = new PdfOutline(o);
            p.parse();
            return p.entries;
        } catch (Throwable t) {
            return new ArrayList<Entry>();
        } finally {
            o.close();
        }
    }

    private void parse() {
        Map<String, Object> trailer = o.trailer();
        if (trailer == null) return;
        Map<String, Object> root = o.dict(trailer.get("Root"));
        if (root == null) return;

        collectPages(root.get("Pages"), 0);
        if (pageIndex.isEmpty()) return;
        collectNamedDestinations(root);

        Map<String, Object> outlines = o.dict(root.get("Outlines"));
        if (outlines == null) return;
        Object first = outlines.get("First");
        if (first == null) return;
        walk(first, 0, new HashSet<Integer>(), 0);
    }

    /** 页树展开：页对象号 → 0 起的页序号。 */
    private void collectPages(Object node, int depth) {
        if (node == null || depth > MAX_TREE_DEPTH) return;
        Map<String, Object> d = o.dict(node);
        if (d == null) return;
        List<Object> kids = o.array(d.get("Kids"));
        String type = o.name(d.get("Type"));
        if (kids != null && !"Page".equals(type)) {
            for (Object k : kids) collectPages(k, depth + 1);
            return;
        }
        if (node instanceof PdfObjects.Ref) {
            int num = ((PdfObjects.Ref) node).num;
            if (!pageIndex.containsKey(num)) {
                pageIndex.put(num, pageIndex.size());
            }
        }
    }

    /** Catalog /Dests 字典 + /Names /Dests 名字树里的命名目标。 */
    private void collectNamedDestinations(Map<String, Object> root) {
        Map<String, Object> dests = o.dict(root.get("Dests"));
        if (dests != null) {
            for (Map.Entry<String, Object> e : dests.entrySet()) {
                namedDests.put(e.getKey(), e.getValue());
            }
        }
        Map<String, Object> names = o.dict(root.get("Names"));
        if (names != null) {
            Object destTree = names.get("Dests");
            if (destTree != null) collectNameTree(destTree, 0);
        }
    }

    private void collectNameTree(Object node, int depth) {
        if (node == null || depth > MAX_TREE_DEPTH) return;
        Map<String, Object> d = o.dict(node);
        if (d == null) return;
        List<Object> names = o.array(d.get("Names"));
        if (names != null) {
            for (int i = 0; i + 1 < names.size(); i += 2) {
                String key = stringKey(names.get(i));
                if (key != null) namedDests.put(key, names.get(i + 1));
            }
        }
        List<Object> kids = o.array(d.get("Kids"));
        if (kids != null) {
            for (Object k : kids) collectNameTree(k, depth + 1);
        }
    }

    private void walk(Object first, int depth, Set<Integer> visited, int count) {
        if (first == null || depth > 16 || entries.size() >= MAX_ENTRIES) return;
        Object cur = first;
        int guard = 0;
        while (cur != null && guard++ < MAX_ENTRIES && entries.size() < MAX_ENTRIES) {
            if (cur instanceof PdfObjects.Ref) {
                int num = ((PdfObjects.Ref) cur).num;
                if (!visited.add(num)) break;       // 畸形 /Next 环路
            }
            Map<String, Object> d = o.dict(cur);
            if (d == null) break;
            String title = titleOf(d.get("Title"));
            if (title.length() > 0) {
                int page = destPage(d.get("Dest"));
                if (page < 0) {
                    Map<String, Object> act = o.dict(d.get("A"));
                    if (act != null && "GoTo".equals(o.name(act.get("S")))) {
                        page = destPage(act.get("D"));
                    }
                }
                if (page >= pageIndex.size()) page = -1;
                entries.add(new Entry(title, depth, page));
            }
            Object child = d.get("First");
            if (child != null) walk(child, depth + 1, visited, count + 1);
            cur = d.get("Next");
        }
    }

    @SuppressWarnings("unchecked")
    private int destPage(Object dest) {
        if (dest == null) return -1;
        Object d = o.resolve(dest);
        if (d instanceof List) return destPageArray(o, (List<Object>) d);
        if (d instanceof PdfObjects.PStr || d instanceof PdfObjects.Name) {
            String key = stringKey(dest);
            if (key == null) return -1;
            Object v = namedDests.get(key);
            if (v == null) return -1;
            return destValue(v);
        }
        if (d instanceof Map) {
            Map<String, Object> m = o.dict(d);
            if (m != null && m.get("D") != null) return destValue(m.get("D"));
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private int destValue(Object v) {
        if (v == null) return -1;
        Object r = o.resolve(v);
        if (r instanceof List) return destPageArray(o, (List<Object>) r);
        if (r instanceof Map) {
            Map<String, Object> m = o.dict(r);
            if (m != null && m.get("D") != null) return destValue(m.get("D"));
        }
        return -1;
    }

    private int destPageArray(PdfObjects o, List<Object> arr) {
        if (arr == null || arr.isEmpty()) return -1;
        Object first = arr.get(0);
        if (first instanceof PdfObjects.Ref) {
            Integer idx = pageIndex.get(((PdfObjects.Ref) first).num);
            return idx == null ? -1 : idx;
        }
        Object r = o.resolve(first);
        if (r instanceof Long) {
            long p = (Long) r;
            return (p >= 0 && p < pageIndex.size()) ? (int) p : -1;
        }
        return -1;
    }

    private String stringKey(Object v) {
        Object r = o.resolve(v);
        if (r instanceof PdfObjects.Name) return ((PdfObjects.Name) r).v;
        if (r instanceof PdfObjects.PStr) {
            byte[] b = ((PdfObjects.PStr) r).b;
            if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
                return new String(b, 2, b.length - 2, utf16be());
            }
            return new String(b, iso8859());
        }
        return null;
    }

    private String titleOf(Object v) {
        Object r = o.resolve(v);
        if (!(r instanceof PdfObjects.PStr)) return "";
        byte[] b = ((PdfObjects.PStr) r).b;
        if (b == null || b.length == 0) return "";
        String s;
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            s = new String(b, 2, b.length - 2, utf16be());
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            s = new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        } else {
            s = new String(b, iso8859());
        }
        // PDF 书签标题里常见 CR/LF 折叠为空格
        s = s.replace('\r', ' ').replace('\n', ' ').trim();
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private static Charset utf16be() {
        return Charset.forName("UTF-16BE");
    }

    private static Charset iso8859() {
        return Charset.forName("ISO-8859-1");
    }
}
