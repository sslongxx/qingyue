package com.QingYue.viewer;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;

/**
 * 编码判定的纯函数（v2.8.1 从 {@link TxtDocument} 抽出来）。
 *
 * 抽出来的原因很实际：这段逻辑只能靠"给一段字节、看它判成什么"来验证，
 * 而 TxtDocument 的入口要建行索引、要 Paint，跑不了 headless 探针。
 * 现在 {@code tools/probe/EpubTextProbe} 可以直接调它。
 *
 * ## 为什么要允许"末尾不完整"
 *
 * 检测时只读文件前 64 KB，这是**按字节**截断的 —— 边界很可能正好落在
 * 一个 3 字节汉字或 4 字节 emoji 中间。用 {@code CharsetDecoder.decode(ByteBuffer)}
 * （endOfInput=true）去校验，会把这种"前半段完全合法、只是尾巴缺字节"的文件
 * 判成非法 UTF-8，于是整本书被当成 GB18030 解码，显示成乱码（v2.8.1 修的 bug）。
 */
public final class TxtEncoding {

    private TxtEncoding() {
    }

    /**
     * 这段字节"去掉末尾可能被截断的半个字符"后是否全是合法 UTF-8。
     *
     * 中间出现非法序列 → false（该退回 GB18030）；末尾缺字节 → true。
     */
    public static boolean validUtf8Prefix(byte[] b, int offset, int length) {
        if (b == null || length <= 0) return true;
        CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer in = ByteBuffer.wrap(b, offset, length);
        CharBuffer out = CharBuffer.allocate(1024);
        while (true) {
            // endOfInput=false：不够一个完整字符的尾巴直接当作 underflow 放行
            CoderResult cr = dec.decode(in, out, false);
            if (cr.isUnderflow()) return true;
            if (cr.isOverflow()) {
                out.clear();
                continue;
            }
            return false;
        }
    }

    /**
     * 是否像没有 BOM 的 UTF-16：偶数位上的 0 字节超过四分之一。
     *
     * 只有 UTF-8 校验失败时才会走到这里（UTF-16 的 ASCII 部分天然是 0x00 间隔）。
     */
    public static boolean looksLikeUtf16(byte[] b, int offset, int length) {
        if (b == null || length < 16) return false;
        int zeros = 0;
        int limit = offset + length;
        for (int i = offset + 1; i < limit; i += 2) {
            if (b[i] == 0) zeros++;
        }
        return zeros > length / 4;
    }

    // ------------------------------------------------------------ 分块解码（本轮性能整理）

    /**
     * 建一个「宽容」的解码器：非法字节替换成 U+FFFD，而不是抛异常。
     *
     * 和 {@code new String(bytes, charset)} 的默认行为一致，区别是这个可以跨块复用。
     * 一本 9 MB 的书按 192 KB 切块要解 50 次，每次 {@code new String} 都新建一次
     * CharsetDecoder —— 实测这一步占打开 GB18030 大文件解码时间的 13% 左右。
     */
    public static CharsetDecoder newBlockDecoder(Charset cs) {
        return cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
    }

    /**
     * 解一块字节，输出与 {@code new String(b, off, len, cs)} 逐字符一致。
     *
     * 任何异常或缓冲不够都退回 {@code new String}：这条路径是"优化"，不能成为
     * "新的失败点"。{@code buf} 由调用方持有，容量按常见块大小分配；
     * 超长单行块（最大 4 MB）会自然走到回退分支，结果仍然正确。
     */
    public static String decodeBlock(byte[] b, int off, int len, Charset cs,
                                     CharsetDecoder dec, CharBuffer buf) {
        if (dec == null || buf == null || len <= 0 || buf.capacity() < len + 16) {
            return new String(b, off, len, cs);
        }
        try {
            buf.clear();
            dec.reset();
            CoderResult cr = dec.decode(ByteBuffer.wrap(b, off, len), buf, true);
            if (cr.isOverflow()) return new String(b, off, len, cs);
            dec.flush(buf);
            buf.flip();
            return buf.toString();
        } catch (Throwable t) {
            return new String(b, off, len, cs);
        } finally {
            try {
                dec.reset();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 在 UTF-8 字节里找一个"不会把字符切开"的切点 ≤ n（本轮修）。
     *
     * 以前 TxtDocument 的判断只回退末尾的续字节：{@code while (b[n-1] 是续字节) n--}。
     * 这漏掉了"切点正好落在字符首字节之后"的情况 —— 此时 b[n-1] 是首字节、不是续字节，
     * 于是原样切下去，两半各解出一个 U+FFFD。4 MB 单行 TXT 会走到这条强制切分路径，
     * 每切一次就多两个替换符（基线里 1.58 MB 单行样本多出 18 个字符就是这么来的）。
     *
     * 正确做法：先找到末尾那个字符的首字节，再按首字节算出它需要几字节；
     * 放得下就保留 n，放不下就退到首字节之前。
     *
     * @return 切点，可能为 0（整块都放不下一个完整字符）；调用方需自行兜底
     */
    public static int safeUtf8Cut(byte[] b, int n) {
        if (b == null || n <= 0) return 0;
        if (n > b.length) n = b.length;
        int i = n;
        while (i > 0 && (b[i - 1] & 0xC0) == 0x80) i--;   // i = 末尾字符的首字节位置 + 1
        if (i == 0) return n;                             // 全是续字节：异常数据，原样交给解码器
        int lead = b[i - 1] & 0xFF;
        int need = utf8Length(lead);
        return (i - 1 + need <= n) ? n : i - 1;
    }

    /** 按 UTF-8 首字节判断该字符占几字节；非法首字节按 1 字节算，由解码器替换。 */
    private static int utf8Length(int lead) {
        if ((lead & 0x80) == 0) return 1;
        if ((lead & 0xE0) == 0xC0) return 2;
        if ((lead & 0xF0) == 0xE0) return 3;
        if ((lead & 0xF8) == 0xF0) return 4;
        return 1;
    }
}
