package com.QingYue.viewer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 书签：按文档键存「页码 + 名称」，只存本机（{@link Prefs}），不写磁盘文件、不上传。
 *
 * <p>存储格式刻意用最土的一行一条：{@code 页码<TAB>名称}，多条用 {@code \n} 分隔。
 * 不用 JSON 是因为这个项目零第三方库，手写 JSON 解析只会多出一处可能出错的地方；
 * 而书签只有两个字段，用分隔符足够，且**坏了也只是这一条丢掉**，不会让整个列表读不出来。</p>
 *
 * <p>{@link #encode} / {@link #decode} 是纯函数，可以在 JVM 上测
 * （tools/probe/BookmarkProbe）。</p>
 */
public final class Bookmarks {

    /** 一条书签。页码 0 起（和 PdfPageView 一致）。 */
    public static final class Mark {
        public final int page;
        public final String name;

        public Mark(int page, String name) {
            this.page = page;
            this.name = name == null ? "" : name;
        }
    }

    private static final String LINE = "\n";
    private static final String TAB = "\t";

    private Bookmarks() {
    }

    // ---------------------------------------------------------------- 存取（依赖 Prefs）

    public static List<Mark> load(Prefs p, String key) {
        if (p == null || key == null || key.isEmpty()) return new ArrayList<>();
        try {
            return decode(p.bookmarks(key));
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    public static void save(Prefs p, String key, List<Mark> marks) {
        if (p == null || key == null || key.isEmpty()) return;
        try {
            p.setBookmarks(key, encode(marks));
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 纯逻辑

    /** 页码升序、同一页只留一条。 */
    public static void add(List<Mark> marks, int page, String name) {
        if (marks == null) return;
        remove(marks, page);
        marks.add(new Mark(page, name));
        Collections.sort(marks, new Comparator<Mark>() {
            @Override
            public int compare(Mark a, Mark b) {
                return Integer.compare(a.page, b.page);
            }
        });
    }

    public static boolean remove(List<Mark> marks, int page) {
        if (marks == null) return false;
        for (int i = 0; i < marks.size(); i++) {
            if (marks.get(i).page == page) {
                marks.remove(i);
                return true;
            }
        }
        return false;
    }

    public static boolean has(List<Mark> marks, int page) {
        if (marks == null) return false;
        for (Mark m : marks) if (m.page == page) return true;
        return false;
    }

    public static Mark find(List<Mark> marks, int page) {
        if (marks == null) return null;
        for (Mark m : marks) if (m.page == page) return m;
        return null;
    }

    /** 序列化。名称里的制表符和换行会被压成空格，否则会把一条拆成两条。 */
    public static String encode(List<Mark> marks) {
        if (marks == null || marks.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Mark m : marks) {
            if (m == null || m.page < 0) continue;
            if (sb.length() > 0) sb.append(LINE);
            sb.append(m.page).append(TAB).append(sanitize(m.name));
        }
        return sb.toString();
    }

    /**
     * 反序列化。任何一行损坏只丢那一行，不整份失败——
     * 用户宁可少一个书签，也不想"升级后书签全没了"。
     */
    public static List<Mark> decode(String s) {
        List<Mark> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String line : s.split(LINE)) {
            if (line.isEmpty()) continue;
            int tab = line.indexOf(TAB);
            if (tab <= 0) continue;
            int page;
            try {
                page = Integer.parseInt(line.substring(0, tab).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (page < 0) continue;
            String name = line.substring(tab + 1).trim();
            if (!has(out, page)) out.add(new Mark(page, name));
        }
        Collections.sort(out, new Comparator<Mark>() {
            @Override
            public int compare(Mark a, Mark b) {
                return Integer.compare(a.page, b.page);
            }
        });
        return out;
    }

    private static String sanitize(String name) {
        if (name == null) return "";
        String s = name.replace(TAB, " ").replace(LINE, " ").replace("\r", " ").trim();
        if (s.length() > 80) s = s.substring(0, 80);   // 别让一条书签把设置撑爆
        return s;
    }
}
