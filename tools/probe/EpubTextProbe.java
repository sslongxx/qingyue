package com.QingYue.viewer.probe;

import com.QingYue.viewer.EpubLoader;
import com.QingYue.viewer.TxtEncoding;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.Arrays;

/**
 * EPUB 抽取 + 编码判定的探针（headless，纯 IO，不需要 View）。
 *
 * 背景（v2.8.1）：EPUB 抽成 UTF-8 的 txt 后交给 TxtDocument，而 TxtDocument 只读前 64 KB
 * 做"是不是 UTF-8"的校验。64 KB 是按字节截断的，边界正好切在汉字中间时，
 * 旧写法（endOfInput=true）会判成非法 → 整本书按 GB18030 解码 → 满屏乱码。
 *
 * 这个探针钉三件事：
 *  1. 抽取出的 txt 全文是合法 UTF-8；
 *  2. 64 KB 处的截断不会让 TxtEncoding.validUtf8Prefix 判错；
 *  3. 真正的 GBK 字节仍会被拒（不能为了修 2 把 3 弄坏）。
 *
 * 用法： run_probe.sh ...EpubTextProbe <in.epub> <out.txt>
 */
public final class EpubTextProbe {

    private static int failed;

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    private static void check(String name, boolean ok, String detail) {
        if (!ok) failed++;
        say("  " + (ok ? "PASS" : "FAIL") + " " + name + (detail == null ? "" : "  (" + detail + ")"));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: EpubTextProbe <in.epub> <out.txt>");
            return;
        }
        File epub = new File(args[0]);
        File txt = new File(args[1]);
        if (txt.exists()) txt.delete();

        EpubLoader.Result r = EpubLoader.load(epub, txt);
        say("TITLE=" + r.title);
        say("CHAPTERS=" + r.chapterCount + " CHARS=" + r.charCount);
        say("TOT=" + txt.length() + " bytes");
        for (int i = 0; i < Math.min(r.toc.size(), 6); i++) {
            EpubLoader.Toc t = r.toc.get(i);
            say("TOC " + i + " offset=" + t.charOffset + " " + t.label);
        }

        byte[] data = readAll(txt);
        int headLen = Math.min(65536, data.length);
        say("HEAD_64K_LEN=" + headLen + " split=" + splitsChar(data, headLen));

        check("抽取结果全文是合法 UTF-8", utf8Valid(data, data.length), "");
        check("64 KB 截断处不误判（v2.8.1 修复点）",
                TxtEncoding.validUtf8Prefix(data, 0, headLen), "");
        check("旧的严格校验确实会误判（说明这个文件真能触发 bug）",
                headLen < data.length && !strictDecode(data, headLen), "");

        // 真 GBK 仍必须被拒
        byte[] gbk = "中文测试，这一行是 GBK 编码。".getBytes("GBK");
        check("GBK 字节被判为非 UTF-8", !TxtEncoding.validUtf8Prefix(gbk, 0, gbk.length), "");

        // 末尾被切掉半个汉字（3 字节字符只剩 2 字节）也要放行
        byte[] utf8 = "中文".getBytes("UTF-8");
        byte[] cut = Arrays.copyOf(utf8, utf8.length - 1);
        check("末尾半个汉字不误判", TxtEncoding.validUtf8Prefix(cut, 0, cut.length), "");

        // 4 字节 emoji 被切掉 1~3 字节同样放行
        byte[] emoji = "a😀".getBytes("UTF-8");
        check("末尾半个 emoji 不误判",
                TxtEncoding.validUtf8Prefix(emoji, 0, emoji.length - 1), "");

        // 中间有非法字节仍然要拒
        byte[] broken = new byte[]{'a', (byte) 0xE4, (byte) 0xB8, 'b'};
        check("中间截断的汉字仍判非法", !TxtEncoding.validUtf8Prefix(broken, 0, broken.length), "");

        say("EPUB_TEXT_PROBE " + (failed == 0 ? "OK" : "FAILED=" + failed));
        if (failed > 0) System.exit(1);
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return b;
        } finally {
            in.close();
        }
    }

    /** 只校验前 len 字节是合法 UTF-8；len 处允许切在多字节字符中间。 */
    private static boolean utf8Valid(byte[] b, int len) {
        int i = 0;
        while (i < len) {
            int c = b[i] & 0xFF;
            int need;
            if (c < 0x80) need = 0;
            else if ((c & 0xE0) == 0xC0) need = 1;
            else if ((c & 0xF0) == 0xE0) need = 2;
            else if ((c & 0xF8) == 0xF0) need = 3;
            else return false;
            if (i + need >= len) return true;   // 末尾不完整 = 被截断，不算错
            for (int k = 1; k <= need; k++) {
                if ((b[i + k] & 0xC0) != 0x80) return false;
            }
            i += need + 1;
        }
        return true;
    }

    private static boolean splitsChar(byte[] b, int len) {
        if (len <= 0 || len >= b.length) return false;
        return (b[len] & 0xC0) == 0x80;
    }

    /** 复刻 v2.8.1 之前的写法：把截断的 buffer 直接 decode（endOfInput=true）。 */
    private static boolean strictDecode(byte[] b, int len) {
        CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            dec.decode(ByteBuffer.wrap(b, 0, len));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }
}
