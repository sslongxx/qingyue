package com.QingYue.viewer.probe;

import com.QingYue.viewer.TxtEncoding;

import java.io.File;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 分块解码的一致性 + 收益探针（本轮性能整理）。
 *
 * 背景：TxtDocument 以前对每一块调用 {@code new String(block, charset)}，等于每块
 * 新建一次 CharsetDecoder。改成复用解码器后，**输出必须逐字符一致**——这是硬条件，
 * 快 15% 但偶尔多一个替换字符是不能接受的。
 *
 * 这里按 TxtDocument 的真实切块方式（192 KB、切在换行之后）切样本，逐块比对：
 *   new String(...)  vs  TxtEncoding.decodeBlock(..., 复用 decoder)
 * 同时报两种做法的耗时。UTF-16LE 用样本内容现场构造（仓库里没有现成的 UTF-16 样本）。
 *
 * 用法： bash tools/bench/run_pure.sh [样本目录]
 * 末行输出 TXT_DECODE_RESULT=OK / MISMATCH。
 */
public final class TxtDecodeProbe {

    private static final int CHUNK = 192 * 1024;
    private static int failed;

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "build/bench-samples");
        List<File> files = new ArrayList<>();
        collect(dir, files);

        int cases = 0;
        for (File f : files) {
            String n = f.getName().toLowerCase();
            if (!n.endsWith(".txt") && n.indexOf('.') >= 0) continue;
            byte[] data = Files.readAllBytes(f.toPath());
            if (data.length == 0) continue;
            String lower = f.getName().toLowerCase();
            Charset cs = lower.contains("gb18030") ? Charset.forName("GB18030") : StandardCharsets.UTF_8;

            cases += check(f.getName(), data, cs);
            // UTF-16LE：用同一份内容现场编码，覆盖双字节换行的切块分支
            if (data.length < 2_000_000) {
                byte[] u16 = new String(data, cs).getBytes(StandardCharsets.UTF_16LE);
                cases += check(f.getName() + "(utf16le)", u16, StandardCharsets.UTF_16LE);
            }
        }
        System.out.println("TXT_DECODE_CASES=" + cases + " MISMATCH=" + failed);
        System.out.println("TXT_DECODE_RESULT=" + (failed == 0 ? "OK" : "MISMATCH"));
        System.exit(failed == 0 ? 0 : 1);
    }

    /** 按 TxtDocument 的方式切块（UTF-16 按 2 字节对齐找换行），逐块比对并计时。 */
    private static int check(String name, byte[] data, Charset cs) {
        List<int[]> blocks = split(data, cs.equals(StandardCharsets.UTF_16LE));
        CharsetDecoder dec = TxtEncoding.newBlockDecoder(cs);
        CharBuffer buf = CharBuffer.allocate(CHUNK * 2 + 16);

        // 1) 一致性：任何一块不同就报出来
        int bad = 0;
        long sum = 0;
        for (int i = 0; i < blocks.size(); i++) {
            int[] b = blocks.get(i);
            String expect = new String(data, b[0], b[1] - b[0], cs);
            String actual = TxtEncoding.decodeBlock(data, b[0], b[1] - b[0], cs, dec, buf);
            sum += expect.length();
            if (!expect.equals(actual)) {
                if (bad < 3) {
                    System.out.println("  FAIL  " + name + " block#" + i
                            + " expectLen=" + expect.length() + " actualLen=" + actual.length());
                }
                bad++;
            }
        }
        int wholeLen = new String(data, cs).length();
        if (sum != wholeLen) {
            System.out.println("  FAIL  " + name + " 分块解码总字符数=" + sum + " 整段=" + wholeLen
                    + "（切点切坏了字符，会多出替换符）");
            failed++;
        }
        if (bad > 0) {
            failed++;
            return blocks.size();
        }

        // 2) 耗时：同一批块，各跑 5 轮取最好
        double oldMs = best(data, blocks, cs, false);
        double newMs = best(data, blocks, cs, true);
        System.out.printf("  OK    %-28s blocks=%-4d newString=%.1fms reuse=%.1fms%n",
                trim(name, 28), blocks.size(), oldMs, newMs);
        return blocks.size();
    }

    private static double best(byte[] data, List<int[]> blocks, Charset cs, boolean reuse) {
        double best = -1;
        for (int r = 0; r < 5; r++) {
            CharsetDecoder d = reuse ? TxtEncoding.newBlockDecoder(cs) : null;
            CharBuffer buf = reuse ? CharBuffer.allocate(CHUNK * 2 + 16) : null;
            long t0 = System.nanoTime();
            long chars = 0;
            for (int[] b : blocks) {
                chars += TxtEncoding.decodeBlock(data, b[0], b[1] - b[0], cs, d, buf).length();
            }
            double ms = (System.nanoTime() - t0) / 1e6;
            if (chars < 0) throw new IllegalStateException();   // 防 JIT 把整段消掉
            if (best < 0 || ms < best) best = ms;
        }
        return best;
    }

    private static List<int[]> split(byte[] data, boolean utf16) {
        List<int[]> out = new ArrayList<>();
        int start = 0;
        while (start < data.length) {
            int end = Math.min(data.length, start + CHUNK);
            int cut = end;
            if (utf16) {
                for (int i = end - 2; i > start; i -= 2) {
                    if (data[i] == 0x0A || data[i + 1] == 0x0A) {
                        cut = i + 2;
                        break;
                    }
                }
            } else {
                for (int i = end - 1; i > start; i--) {
                    if (data[i] == 0x0A) {
                        cut = i + 1;
                        break;
                    }
                }
            }
            if (cut <= start) cut = end;
            // 与 TxtDocument.safeCut 共用同一个纯函数，避免"探针自己切得比 App 好"
            if (cut == end && !utf16) {
                int sc = TxtEncoding.safeUtf8Cut(data, end);
                if (sc > start) cut = sc;
            }
            out.add(new int[]{start, cut});
            start = cut;
        }
        return out;
    }

    private static String trim(String s, int w) {
        return s.length() <= w ? s : "…" + s.substring(s.length() - w + 1);
    }

    private static void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else out.add(f);
        }
    }
}
