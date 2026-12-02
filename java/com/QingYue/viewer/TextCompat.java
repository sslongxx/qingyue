package com.QingYue.viewer;

/**
 * 文本显示兼容：把系统字体画不出来的 emoji / 符号换成空格占位。
 *
 * 为什么只在渲染层做：docx 写回是"外科手术"，解析层必须原样保留字符，
 * 否则用户改一段文字再保存，原文件里的 emoji 就被我们改掉了。
 *
 * v2.2 起的规则：非 BMP 字符（绝大多数 emoji 都是）、变体选择符、ZWJ、keycap 组合符
 * 一律变成空格；BMP 里的普通符号（→ ✓ 等）不动，多数中文字体能画出来。
 */
final class TextCompat {

    private TextCompat() {
    }

    static String sanitize(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int n = Character.charCount(cp);
            if (isUnsupported(cp)) {
                if (sb == null) {
                    sb = new StringBuilder(s.length());
                    sb.append(s, 0, i);
                }
                sb.append(' ');
            } else if (sb != null) {
                sb.appendCodePoint(cp);
            }
            i += n;
        }
        return sb == null ? s : sb.toString();
    }

    private static boolean isUnsupported(int cp) {
        if (cp > 0xFFFF) return true;              // 非 BMP：emoji 主体
        return cp == 0xFE0F || cp == 0xFE0E        // 变体选择符
                || cp == 0x200D                     // 零宽连接符
                || cp == 0x20E3;                    // keycap 组合符
    }
}
