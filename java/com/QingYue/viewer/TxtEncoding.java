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
}
