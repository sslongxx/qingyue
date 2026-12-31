package com.QingYue.viewer;

import java.util.regex.Pattern;

/**
 * TXT 章节标题识别（v2.12.0）。
 *
 * <p>纯函数，不依赖 Android：TxtDocument 按行扫描后把每行交给 {@link #matchLine}，
 * 命中就记录标题与字符偏移，供"章节目录"跳转。规则刻意保守——
 * 只认常见的小说/文档标题（第 N 章/回/卷/节…、序章/楔子/尾声、Chapter N），
 * 且排除以句末标点结尾的长句，避免把正文误识别成章节。</p>
 */
public final class TxtChapters {

    public static final class Chapter {
        public final String title;
        public final int charOffset;

        public Chapter(String title, int charOffset) {
            this.title = title;
            this.charOffset = charOffset;
        }
    }

    private static final Pattern CN_NUM = Pattern.compile(
            "^第\\s*[0-9０-９零〇一二两三四五六七八九十百千万]+\\s*[章节回卷部篇集].*$");
    private static final Pattern VOL = Pattern.compile(
            "^卷\\s*[0-9０-９零〇一二两三四五六七八九十百千万]+.*$");
    private static final Pattern SPECIAL = Pattern.compile(
            "^(?:序章|序言|楔子|引子|前言|后记|尾声|终章|终曲|番外(?:篇)?(?:[0-9０-９一二三四五六七八九十]*)?)"
                    + "(?:[\\s：:、.．·\\-].*)?$");
    private static final Pattern EN = Pattern.compile(
            "^(?i:chapter)\\s+[0-9]+(?:\\s*[:：.\\-].*)?$");
    private static final Pattern DOT_LEADER = Pattern.compile("[.．·…]{4,}");

    private TxtChapters() {
    }

    /** 判断一行（已含或未含缩进均可）是否是章节标题；是则返回记录，否则 null。 */
    public static Chapter matchLine(String rawLine, int charOffset) {
        if (rawLine == null) return null;
        String s = rawLine.trim();
        if (s.length() == 0 || s.length() > 60) return null;
        if (s.endsWith("。") || s.endsWith("；") || s.endsWith("，")
                || s.endsWith(";") || s.endsWith(",")) {
            return null;
        }
        if (DOT_LEADER.matcher(s).find()) return null;
        if (CN_NUM.matcher(s).matches()
                || VOL.matcher(s).matches()
                || SPECIAL.matcher(s).matches()
                || EN.matcher(s).matches()) {
            return new Chapter(s, charOffset);
        }
        return null;
    }
}
