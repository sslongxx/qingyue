package com.QingYue.viewer;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本查找工具（v2.12.0）：阅读页全文搜索共用。
 *
 * <p>不区分大小写；偏移量按原串的 char 下标返回（与 String.length 一致，
 * 不改变代理对 / 组合字符的长度），这样渲染层能直接用同一个下标画高亮。
 * 不依赖 Android，可在纯 JVM 探针中验证。</p>
 */
public final class TextSearch {

    public static final class Result {
        public final int[] starts;
        public final boolean truncated;

        Result(int[] starts, boolean truncated) {
            this.starts = starts;
            this.truncated = truncated;
        }
    }

    private TextSearch() {
    }

    /** 从 from 开始忽略大小写找 query；找不到返回 -1。 */
    public static int indexOfIgnoreCase(String text, String query, int from) {
        if (text == null || query == null) return -1;
        final int n = text.length();
        final int m = query.length();
        if (m == 0 || n - m < 0) return -1;
        int start = Math.max(0, from);
        int last = n - m;
        for (int i = start; i <= last; i++) {
            if (text.regionMatches(true, i, query, 0, m)) return i;
        }
        return -1;
    }

    /** 找出一段文字里的全部命中位置（不重叠，最多 max 个）。 */
    public static Result findAll(String text, String query, int max) {
        if (text == null || query == null || query.length() == 0 || max <= 0) {
            return new Result(new int[0], false);
        }
        List<Integer> list = new ArrayList<Integer>();
        int from = 0;
        boolean truncated = false;
        while (from <= text.length() - query.length()) {
            int pos = indexOfIgnoreCase(text, query, from);
            if (pos < 0) break;
            if (list.size() >= max) {
                truncated = true;
                break;
            }
            list.add(pos);
            from = pos + query.length();
        }
        int[] arr = new int[list.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = list.get(i);
        return new Result(arr, truncated);
    }
}
