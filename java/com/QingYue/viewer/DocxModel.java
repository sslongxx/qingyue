package com.QingYue.viewer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * docx 的中间模型。
 *
 * 刻意做成「与 Android 框架无关」的纯数据结构：这样解析层可以在
 * app_process 探针里 headless 跑（见 tools/probe/DocxProbe.java），
 * 渲染层只负责把模型画出来。
 *
 * 单位约定：长度一律保留 OOXML 的原始单位（twips = 1/20 pt；EMU = 1/914400 inch），
 * 由渲染层根据视图宽度换算成像素。
 */
public final class DocxModel {

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;
    public static final int ALIGN_JUSTIFY = 3;

    public static final int FMT_DECIMAL = 0;
    public static final int FMT_BULLET = 1;
    public static final int FMT_LOWER_LETTER = 2;
    public static final int FMT_UPPER_LETTER = 3;
    public static final int FMT_LOWER_ROMAN = 4;
    public static final int FMT_UPPER_ROMAN = 5;
    public static final int FMT_NONE = 6;

    // ---------- 页面 ----------
    public int pageW = 11906;
    public int pageH = 16838;
    public int marginL = 1440;
    public int marginR = 1440;
    public int marginT = 1440;
    public int marginB = 1440;

    // ---------- 文档默认 ----------
    public int defaultSizeHalfPt = 21;      // 10.5pt（五号）
    public int defaultColor = 0xFF000000;
    public String defaultFont;

    // ---------- 内容 ----------
    public final List<Block> blocks = new ArrayList<>();
    public final Map<String, Style> styles = new HashMap<>();
    /** numId -> 各层级编号定义 */
    public final Map<Integer, List<NumLevel>> numLevels = new HashMap<>();

    public int contentWidthTw() {
        return Math.max(600, pageW - marginL - marginR);
    }

    /** 按文档顺序把段落摊平（含表格单元格内的段落）。编辑定位与渲染计数共用这个顺序。 */
    public static void flatten(List<Block> blocks, List<Para> out) {
        if (blocks == null) return;
        for (Block b : blocks) {
            if (b instanceof Para) {
                out.add((Para) b);
            } else if (b instanceof Table) {
                Table t = (Table) b;
                for (Row r : t.rows) {
                    for (Cell c : r.cells) flatten(c.blocks, out);
                }
            }
        }
    }

    public List<Para> flattenParas() {
        List<Para> out = new ArrayList<>();
        flatten(blocks, out);
        return out;
    }

    // ---------- 块 ----------
    public abstract static class Block {
        public int beforeTw;
        public int afterTw;
    }

    public static final class Para extends Block {
        public final List<Run> runs = new ArrayList<>();
        public int align = ALIGN_LEFT;
        public int indentLeftTw;
        public int indentRightTw;
        public int firstLineTw;          // 正数首行缩进，负数悬挂缩进
        public int lineTw;               // 行距
        public boolean lineAuto = true;
        public int numId = -1;
        public int ilvl;
        public String styleId;
        public int outline = -1;         // 标题层级（0 起），-1 表示正文
        public boolean pageBreakBefore;
        /** 列表标记（如 "•"、"3."），由解析层按文档顺序算好 */
        public String marker;

        public boolean hasText() {
            for (Run r : runs) {
                if (r.image != null) return true;
                if (r.text != null && r.text.trim().length() > 0) return true;
            }
            return false;
        }
    }

    public static final class Run {
        public String text;
        public boolean bold;
        public boolean italic;
        public boolean underline;
        public boolean strike;
        public int sizeHalfPt = -1;      // -1 继承
        public int color = -1;           // -1 继承
        public int highlight = -1;       // -1 无
        public String font;
        public boolean lineBreak;
        public byte[] image;             // 非 null 表示内嵌图片
        public int imgWEmu;
        public int imgHEmu;
    }

    public static final class Table extends Block {
        public final List<Row> rows = new ArrayList<>();
        public final List<Integer> gridTw = new ArrayList<>();
        public boolean borders = true;
        public int borderColor = 0xFF8EAADB;
    }

    public static final class Row {
        public final List<Cell> cells = new ArrayList<>();
        public boolean header;
    }

    public static final class Cell {
        public final List<Block> blocks = new ArrayList<>();
        public int wTw;
        public int shade = -1;
        public int colSpan = 1;
    }

    /** 段落/字符样式（word/styles.xml）。 */
    public static final class Style {
        public String id;
        public String basedOn;
        public boolean bold;
        public boolean italic;
        public int sizeHalfPt = -1;
        public int color = -1;
        public int outline = -1;
        public int beforeTw = -1;
        public int afterTw = -1;
        public int align = -1;
        public boolean underline;
    }

    /** 编号层级（word/numbering.xml）。 */
    public static final class NumLevel {
        public int numFmt = FMT_DECIMAL;
        public String lvlText = "%1.";
        public int start = 1;
        public int indentLeftTw = 720;
        public int hangingTw = 360;
    }

    // ---------- 工具 ----------

    /** "FF0000" / "auto" -> ARGB。 */
    public static int parseColor(String v) {
        if (v == null) return -1;
        String s = v.trim();
        if (s.isEmpty() || "auto".equalsIgnoreCase(s)) return -1;
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 3) {
            s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
        }
        if (s.length() != 6) return -1;
        try {
            return 0xFF000000 | Integer.parseInt(s, 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static final Map<String, Integer> HIGHLIGHTS = new HashMap<>();

    static {
        HIGHLIGHTS.put("black", 0xFF000000);
        HIGHLIGHTS.put("blue", 0xFF0000FF);
        HIGHLIGHTS.put("cyan", 0xFF00FFFF);
        HIGHLIGHTS.put("darkblue", 0xFF000080);
        HIGHLIGHTS.put("darkcyan", 0xFF008080);
        HIGHLIGHTS.put("darkgray", 0xFF808080);
        HIGHLIGHTS.put("darkgreen", 0xFF008000);
        HIGHLIGHTS.put("darkmagenta", 0xFF800080);
        HIGHLIGHTS.put("darkred", 0xFF800000);
        HIGHLIGHTS.put("darkyellow", 0xFF808000);
        HIGHLIGHTS.put("green", 0xFF00FF00);
        HIGHLIGHTS.put("lightgray", 0xFFC0C0C0);
        HIGHLIGHTS.put("magenta", 0xFFFF00FF);
        HIGHLIGHTS.put("red", 0xFFFF0000);
        HIGHLIGHTS.put("white", 0xFFFFFFFF);
        HIGHLIGHTS.put("yellow", 0xFFFFFF00);
    }

    public static int parseHighlight(String v) {
        if (v == null) return -1;
        Integer c = HIGHLIGHTS.get(v.trim().toLowerCase(Locale.ROOT));
        return c == null ? -1 : c;
    }

    public static int parseNumFmt(String v) {
        if (v == null) return FMT_DECIMAL;
        String s = v.trim().toLowerCase(Locale.ROOT);
        if ("bullet".equals(s)) return FMT_BULLET;
        if ("decimal".equals(s)) return FMT_DECIMAL;
        if ("lowerletter".equals(s)) return FMT_LOWER_LETTER;
        if ("upperletter".equals(s)) return FMT_UPPER_LETTER;
        if ("lowerroman".equals(s)) return FMT_LOWER_ROMAN;
        if ("upperroman".equals(s)) return FMT_UPPER_ROMAN;
        if ("none".equals(s)) return FMT_NONE;
        return FMT_DECIMAL;
    }

    public static int parseAlign(String v) {
        if (v == null) return -1;
        String s = v.trim().toLowerCase(Locale.ROOT);
        if ("center".equals(s)) return ALIGN_CENTER;
        if ("right".equals(s) || "end".equals(s)) return ALIGN_RIGHT;
        if ("both".equals(s) || "distribute".equals(s) || "justify".equals(s)) return ALIGN_JUSTIFY;
        if ("left".equals(s) || "start".equals(s)) return ALIGN_LEFT;
        return -1;
    }

    /** 生成列表标记文本。 */
    /** 只渲染编号本身（十进制 / 字母 / 罗马 / 符号），不含 lvlText 模板。 */
    public static String numberText(int fmt, int index) {
        switch (fmt) {
            case FMT_BULLET:
                return "\u2022";
            case FMT_LOWER_LETTER:
                return String.valueOf((char) ('a' + letterOffset(index)));
            case FMT_UPPER_LETTER:
                return String.valueOf((char) ('A' + letterOffset(index)));
            case FMT_LOWER_ROMAN:
                return roman(index).toLowerCase(Locale.ROOT);
            case FMT_UPPER_ROMAN:
                return roman(index);
            case FMT_NONE:
                return "";
            case FMT_DECIMAL:
            default:
                return String.valueOf(index);
        }
    }

    /**
     * 单级编号的显示文本。只适用于「本级单独成号」的列表（模板里只有 %1）。
     * 多级列表请用带 levels / values 的重载，否则 %2 会被填成本级编号。
     */
    public static String marker(int fmt, int index, String lvlText) {
        return marker(fmt, index, lvlText, null, null);
    }

    /**
     * 多级编号：lvlText 里的 {@code %1..%9} 按各自级别的编号与格式渲染。
     *
     * <p><b>v2.8.4 修的 bug</b>：以前只做 {@code replace("%1", s).replace("%2", s)}，
     * 两个占位都填当前级的编号。二级列表模板 {@code "%1.%2."} 于是显示成 {@code "3.3."}
     * （应为 {@code "1.3."}），三级更乱。Word 里用了「1.1」这类多级样式就能看到。</p>
     *
     * @param levels 各级定义（下标 0 = 第 1 级），可为 null（都按十进制）
     * @param values 各级当前编号（下标 0 = 第 1 级；{@code <= 0} 表示该级还没出现过），可为 null
     */
    public static String marker(int fmt, int index, String lvlText,
                                List<NumLevel> levels, int[] values) {
        String s = numberText(fmt, index);
        // 项目符号和「无编号」不走模板：模板里再套 %1 只会画出多余字符
        if (fmt == FMT_BULLET || fmt == FMT_NONE) return s;
        if (lvlText == null || lvlText.isEmpty()) return s + ".";
        // 单遍扫描而不是连续 replace：replace("%1", …) 会顺带改掉 "%10" 的开头，
        // 而且每替换一级都要重扫一遍整串。这里遇到 %1..%9 就整体吃掉。
        StringBuilder out = new StringBuilder(lvlText.length() + 8);
        for (int i = 0; i < lvlText.length(); i++) {
            char c = lvlText.charAt(i);
            if (c == '%' && i + 1 < lvlText.length()) {
                char d = lvlText.charAt(i + 1);
                if (d >= '1' && d <= '9') {
                    int lv = d - '1';
                    int v = (values != null && lv < values.length) ? values[lv] : 0;
                    if (v > 0) {
                        int f = FMT_DECIMAL;
                        if (levels != null && lv < levels.size() && levels.get(lv) != null) {
                            f = levels.get(lv).numFmt;
                        }
                        out.append(numberText(f, v));
                    } else {
                        // 该级还没有编号（文档结构异常）：退回当前级的值，至少不会留下 "%3" 字样
                        out.append(s);
                    }
                    i++;            // 连后面的数字一起吃掉
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * 字母编号的偏移量：第 1 项是 a/A（偏移 0），第 2 项是 b/B，第 26 项是 z/Z（偏移 25）。
     *
     * v2.8.2 修的 bug：以前写的是 {@code 'a' + (index % 26)}，编号是从 1 开始的，
     * 于是第 1 项算成 'b'、第 26 项绕回 'a'，整个字母序列错位一格。
     * 正确做法是先把编号减 1 再取模。用 {@link Math#floorMod(int, int)} 而不是 {@code %}，
     * 是为了在编号异常（0 或负数，某些文档 start 写错）时也得到非负偏移，不会画出
     * 'a' 之前的字符（` 等）。Math.floorMod 自 API 24 起可用，低于本工程 minSdk 26。
     */
    private static int letterOffset(int index) {
        return Math.floorMod(index - 1, 26);
    }

    private static String roman(int n) {
        if (n <= 0 || n > 3999) return String.valueOf(n);
        int[] vals = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] syms = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < vals.length; i++) {
            while (n >= vals[i]) {
                sb.append(syms[i]);
                n -= vals[i];
            }
        }
        return sb.toString();
    }
}
