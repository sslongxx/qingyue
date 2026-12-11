package com.QingYue.viewer.probe;

import com.QingYue.viewer.Keys;

import java.util.HashSet;
import java.util.Set;

/**
 * 文档键摘要的回归探针（v2.8.4）。
 *
 * <p>钉住的 bug：阅读位置和 EPUB 缓存文件名原来用 {@code Integer.toHexString(key.hashCode())}，
 * 只有 32 位。两本书撞上之后，阅读位置会串到另一本书；EPUB 更糟——缓存 txt 同名，
 * 打开 A 书显示 B 书的内容。这里换成 FNV-1a 64 位（16 位十六进制）。</p>
 *
 * <p>探针要证明三件事：同一输入永远同值（跨进程稳定，否则重启后读不到上次的位置）、
 * 定长（能安全拼进文件名）、已知会撞 hashCode 的输入不再撞。</p>
 *
 * <p>纯 {@code java.*}，普通 JVM 直接跑。</p>
 */
public final class KeysProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        // ---- 1. 稳定性与格式
        check("同一输入两次结果相同",
                Keys.digest("/sdcard/Download/a.pdf").equals(Keys.digest("/sdcard/Download/a.pdf")), null);
        check("定长 16 位字符", Keys.digest("").length() == 16, "len=" + Keys.digest("").length());
        check("只含小写十六进制",
                Keys.digest("/sdcard/x.pdf").matches("[0-9a-f]{16}"), Keys.digest("/sdcard/x.pdf"));
        check("空串有确定值（不是空字符串）", !Keys.digest("").isEmpty(), Keys.digest(""));
        check("null 等同空串", Keys.digest(null).equals(Keys.digest("")), null);

        // ---- 2. 已知会撞 hashCode 的输入
        // "Aa" 与 "BB" 的 String.hashCode 都是 2112，旧实现给它们同一个键
        check("前提：Aa 与 BB 的 hashCode 确实相同",
                "Aa".hashCode() == "BB".hashCode(), "hc=" + "Aa".hashCode());
        check("Aa 与 BB 摘要不同（旧实现会串位置）",
                !Keys.digest("Aa").equals(Keys.digest("BB")),
                Keys.digest("Aa") + " vs " + Keys.digest("BB"));

        // ---- 3. 中文 / 长路径
        check("中文路径可用", Keys.digest("/sdcard/\u4e66/\u7b2c\u4e00\u7ae0.pdf").matches("[0-9a-f]{16}"),
                Keys.digest("/sdcard/\u4e66/\u7b2c\u4e00\u7ae0.pdf"));
        check("相似中文名不同摘要",
                !Keys.digest("/sdcard/\u4e66 A.pdf").equals(Keys.digest("/sdcard/\u4e66 B.pdf")), null);
        check("只差一个字符也不同",
                !Keys.digest("/sdcard/a.pdf").equals(Keys.digest("/sdcard/b.pdf")), null);

        // ---- 4. 规模：10 万条路径不允许碰撞（64 位理论期望 ~2.7e-10 次）
        Set<String> seen = new HashSet<>();
        int dup = 0;
        for (int i = 0; i < 100_000; i++) {
            String key = "/storage/emulated/0/Documents/dir" + (i % 97) + "/book-" + i + ".pdf";
            if (!seen.add(Keys.digest(key))) dup++;
        }
        check("10 万条路径无碰撞", dup == 0, "dup=" + dup + " / unique=" + seen.size());

        // ---- 5. content:// 形式（SAF / 分享进来）
        check("content URI 可用",
                Keys.digest("content://com.android.providers.downloads.documents/document/1234")
                        .matches("[0-9a-f]{16}"), null);

        System.out.println(failed == 0 ? "KEYS_RESULT=OK" : "KEYS_RESULT=FAIL(" + failed + ")");
        if (failed != 0) System.exit(1);
    }
}
