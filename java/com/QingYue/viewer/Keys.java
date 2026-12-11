package com.QingYue.viewer;

/**
 * 文档标识的稳定短摘要。
 *
 * <p>把「文件绝对路径 / content URI」压成一个固定长度的字符串，用作
 * {@link Prefs} 的键后缀和 EPUB 缓存文件名。</p>
 *
 * <p><b>为什么不用 {@code String.hashCode()}</b>：它只有 32 位，几百本书里两本撞上
 * 虽然概率不高（n=200 时约 5e-6），后果却很难看——阅读位置会串到另一本书；
 * EPUB 的缓存 txt 用 hashCode 命名，撞上就是「打开 A 书看到 B 书的内容」。
 * 这里用 FNV-1a 64 位，n=1000 时碰撞概率约 3e-14，可以当不会发生。</p>
 *
 * <p>纯 {@code java.*}，任何 JVM 上都能测（tools/probe/KeysProbe）。</p>
 */
public final class Keys {

    /** FNV-1a 64 位偏移基数。 */
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    /** FNV-1a 64 位质数。 */
    private static final long FNV_PRIME = 0x100000001b3L;

    private Keys() {
    }

    /** FNV-1a 64 位哈希；对同一字符串永远返回同一值，且跨进程稳定。 */
    public static long fnv1a64(String s) {
        if (s == null) s = "";
        long h = FNV_OFFSET;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);        // 按 UTF-16 code unit 混入，中文路径也稳定
            h *= FNV_PRIME;
        }
        return h;
    }

    /** 16 位小写十六进制摘要（定长，可直接拼进文件名和 SharedPreferences 键）。 */
    public static String digest(String s) {
        long h = fnv1a64(s);
        char[] buf = new char[16];
        for (int i = 15; i >= 0; i--) {
            int d = (int) (h & 0xF);
            buf[i] = (char) (d < 10 ? '0' + d : 'a' + d - 10);
            h >>>= 4;
        }
        return new String(buf);
    }
}
