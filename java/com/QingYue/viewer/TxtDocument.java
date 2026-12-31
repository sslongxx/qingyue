package com.QingYue.viewer;

import android.graphics.Paint;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.util.ArrayList;
import java.util.List;

/**
 * TXT 文档：分块读取 + 按宽度自动换行，只为「行」建索引，不把全文留在内存里。
 *
 * 结构：
 *   · {@code lineStart/lineEnd}：每个显示行的字符区间（相对「解码后的字符流」的全局偏移）；
 *   · {@code chunk*}：每块字节区间的起始字符偏移，行文本按需回读该块并解码；
 *   · 块边界只落在换行之后，所以任何一块都能独立解码，不会切坏多字节字符。
 *
 * 这样打开 100 MB 的 txt 也只会占「行索引 + 少量块缓存」的内存；
 * 换字号 / 转屏需要重新排版时，重扫一遍文件即可（后台线程，可取消）。
 */
final class TxtDocument {

    interface Progress {
        void onProgress(int percent);
    }

    /** 每次读文件的字节数；块边界会往后挪到最近一个换行之后。 */
    private static final int CHUNK_BYTES = 192 * 1024;
    /** 行索引上限：再多就停下来（宁可只显示前一部分，也不能把内存吃光）。 */
    private static final int MAX_LINES = 2_000_000;
    /** 一整行超过这个字节数还没遇到换行时，强行切开（防止单行文件把缓冲撑爆）。 */
    private static final int MAX_CARRY = 4 * 1024 * 1024;

    private final File file;
    private long length;
    private Charset charset = Charset.forName("UTF-8");
    private boolean utf16;
    private long dataStart;               // 跳过 BOM 后的数据起点

    private int[] lineStart = new int[2048];
    private int[] lineEnd = new int[2048];
    private int lineCount;
    private int totalChars;

    private int[] chunkChar = new int[256];
    private long[] chunkByteStart = new long[256];
    private long[] chunkByteEnd = new long[256];
    private int chunkCount;

    private int cachedChunk = -1;
    private String cachedChunkText;
    private int prevChunk = -1;
    private String prevChunkText;

    /** 分块解码的复用件（本轮性能整理）：每块 new 一个 CharsetDecoder 是固定开销。 */
    private CharsetDecoder blockDecoder;
    private CharBuffer blockChars;

    volatile boolean cancelled;
    /** 文件太长，只索引了前 MAX_LINES 行。 */
    private boolean truncated;

    TxtDocument(File f) {
        file = f;
        length = f.length();
    }

    boolean isReady() {
        return lineCount > 0;
    }

    int lineCount() {
        return lineCount;
    }

    boolean isTruncated() {
        return truncated;
    }

    File file() {
        return file;
    }

    long byteLength() {
        return length;
    }

    /** 探测编码：BOM > UTF-8 合法性检测 > GB18030。 */
    private void detectCharset(RandomAccessFile raf) throws IOException {
        byte[] head = new byte[(int) Math.min(64 * 1024, length)];
        raf.seek(0);
        raf.readFully(head);
        int n = head.length;
        dataStart = 0;
        if (n >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB
                && (head[2] & 0xFF) == 0xBF) {
            charset = Charset.forName("UTF-8");
            dataStart = 3;
            return;
        }
        if (n >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE) {
            charset = Charset.forName("UTF-16LE");
            utf16 = true;
            dataStart = 2;
            return;
        }
        if (n >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF) {
            charset = Charset.forName("UTF-16BE");
            utf16 = true;
            dataStart = 2;
            return;
        }
        // 无 BOM：先按 UTF-8 试解码，不合法就当 GB18030（兼容 GBK/GB2312）。
        // ⚠️ head 是按字节截断的 64 KB，末尾很可能正好切在一个多字节字符中间。
        // 这时必须用 endOfInput=false（"前半段合法、尾巴不完整"算通过），
        // 否则会把合法 UTF-8 误判成 GB18030 —— 整本书变成乱码（v2.8.1 修）。
        if (TxtEncoding.validUtf8Prefix(head, 0, head.length)) {
            charset = Charset.forName("UTF-8");
        } else if (TxtEncoding.looksLikeUtf16(head, 0, head.length)) {
            // 含大量 0 字节、且长度是偶数 → 多半是没有 BOM 的 UTF-16
            charset = Charset.forName("UTF-16LE");
            utf16 = true;
        } else {
            charset = Charset.forName("GB18030");
        }
    }

    /**
     * 建立行索引。{@code width} 是排版宽度（px），{@code paint} 的 textSize 已设为字号。
     *
     * @return false 表示中途被取消（调用方应丢弃结果）
     */
    boolean build(Paint paint, float width, Progress progress) {
        cancelled = false;
        truncated = false;
        if (width < 1f) width = 1f;
        lineCount = 0;
        totalChars = 0;
        chunkCount = 0;
        cachedChunk = -1;
        cachedChunkText = null;
        prevChunk = -1;
        prevChunkText = null;

        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "r");
            detectCharset(raf);
            length = raf.length();
            blockDecoder = TxtEncoding.newBlockDecoder(charset);
            // 常规块 192 KB，carry 拼起来的块最多两倍；更大的超长单行块在
            // decodeBlock 里自动退回 new String，结果不变、只是不复用缓冲。
            // 小文件按实际长度分配，不为一个 1 KB 的 txt 占 768 KB。
            int cap = (int) Math.min(Math.max(length, 1L), (long) CHUNK_BYTES * 2) + 16;
            blockChars = CharBuffer.allocate(cap);

            byte[] buf = new byte[CHUNK_BYTES];
            java.io.ByteArrayOutputStream carry = new java.io.ByteArrayOutputStream();
            long cursor = dataStart;
            long chunkStartByte = dataStart;
            int lastPercent = -1;

            while (cursor < length) {
                if (cancelled) return false;
                int want = (int) Math.min(CHUNK_BYTES, length - cursor);
                raf.seek(cursor);
                raf.readFully(buf, 0, want);
                cursor += want;

                // 找出「最后一个完整换行之后」的位置：块边界只落在换行后，
                // 这样每一块都能独立解码，不会把多字节字符切成两半。
                int cut = lastNewlineEnd(buf, want);

                if (cut > 0) {
                    if (carry.size() > 0) {
                        carry.write(buf, 0, cut);
                        byte[] block = carry.toByteArray();
                        carry.reset();
                        carry.write(buf, cut, want - cut);
                        if (!consumeBlock(block, chunkStartByte, cursor - carry.size(),
                                paint, width)) {
                            return false;
                        }
                    } else {
                        byte[] block = new byte[cut];
                        System.arraycopy(buf, 0, block, 0, cut);
                        carry.write(buf, cut, want - cut);
                        if (!consumeBlock(block, chunkStartByte, cursor - carry.size(),
                                paint, width)) {
                            return false;
                        }
                    }
                    chunkStartByte = cursor - carry.size();
                } else {
                    // 这一段里没有换行：先攒着，攒到上限再强行切
                    carry.write(buf, 0, want);
                    if (carry.size() >= MAX_CARRY) {
                        byte[] grown = carry.toByteArray();
                        int safe = safeCut(grown, grown.length);
                        if (safe <= 0) safe = grown.length;
                        byte[] block = new byte[safe];
                        System.arraycopy(grown, 0, block, 0, safe);
                        carry.reset();
                        carry.write(grown, safe, grown.length - safe);
                        if (!consumeBlock(block, chunkStartByte, cursor - carry.size(),
                                paint, width)) {
                            return false;
                        }
                        chunkStartByte = cursor - carry.size();
                    }
                }

                if (progress != null) {
                    int pct = (int) Math.min(100,
                            (cursor - dataStart) * 100 / Math.max(1, length - dataStart));
                    if (pct != lastPercent) {
                        lastPercent = pct;
                        progress.onProgress(pct);
                    }
                }
                if (lineCount >= MAX_LINES) {
                    truncated = cursor < length;
                    break;
                }
            }

            if (!cancelled && carry.size() > 0) {
                consumeBlock(carry.toByteArray(), chunkStartByte, length, paint, width);
            }
            if (lineCount == 0) {
                // 空文件也要有一行，否则什么都不显示
                addLine(0, 0);
            }
            return !cancelled;
        } catch (Throwable t) {
            // 一个字符都没读出来就失败了（文件被拔掉、权限没了、编码损坏到读不下去）：
            // 返回 false 让界面报「无法读取」，而不是塞一行空行假装打开成功、留一个白屏。
            // 已经读到一部分时仍然按成功处理，能看多少看多少。
            return !cancelled && lineCount > 0;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 最后一个换行符之后的位置（UTF-16 时连同换行符的第二个字节一起切）。 */
    private int lastNewlineEnd(byte[] b, int n) {
        if (utf16) {
            // 起点必须先对齐到偶数字节。文件被截断成奇数长度时 n-2 是奇数，
            // 从那里往下每步减 2 会一直错位，b[i] / b[i+1] 跨在两个 UTF-16 单元之间，
            // 既可能漏掉真换行，也可能把某个字的低字节 0x0A 当成换行、从半个字符处切开。
            for (int i = (n - 2) & ~1; i >= 0; i -= 2) {
                if (b[i] == 0x0A || b[i + 1] == 0x0A) return i + 2;
            }
            return 0;
        }
        for (int i = n - 1; i >= 0; i--) {
            if (b[i] == 0x0A) return i + 1;
        }
        return 0;
    }

    /** 没有换行时找一个不会切坏多字节字符的位置。 */
    private int safeCut(byte[] b, int n) {
        if (utf16) return n & ~1;
        return TxtEncoding.safeUtf8Cut(b, n);
    }

    private boolean consumeBlock(byte[] block, long byteStart, long byteEnd,
                                 Paint paint, float width) {
        if (cancelled) return false;
        String text = TxtEncoding.decodeBlock(block, 0, block.length, charset, blockDecoder, blockChars);
        if (text.isEmpty()) return true;

        // 记录块：渲染时按字符偏移回读这一块
        if (chunkCount == chunkChar.length) {
            chunkChar = grow(chunkChar);
            chunkByteStart = grow(chunkByteStart);
            chunkByteEnd = grow(chunkByteEnd);
        }
        chunkChar[chunkCount] = totalChars;
        chunkByteStart[chunkCount] = byteStart;
        chunkByteEnd[chunkCount] = byteEnd;
        chunkCount++;

        int base = totalChars;
        int n = text.length();
        int i = 0;
        while (i < n) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? n : nl;
            int segEnd = end;
            if (segEnd > i && text.charAt(segEnd - 1) == '\r') segEnd--;
            wrapParagraph(text, i, segEnd, base, paint, width);
            if (nl < 0) break;
            i = nl + 1;
            if (lineCount >= MAX_LINES) {
                truncated = true;
                break;
            }
        }
        totalChars += n;
        return !cancelled;
    }

    /** 把一段（不含换行）按宽度折成若干显示行。 */
    private void wrapParagraph(String text, int start, int end, int base,
                               Paint paint, float width) {
        if (start >= end) {
            addLine(base + start, base + start);
            return;
        }
        int p = start;
        // 每次只量一小段：直接对整段 breakText 是 O(n²)，几万行的长段会卡死。
        // 256 字对正常字号足够放一行；放不下说明字号极小，再扩到 4096 重试。
        final int window = 256;
        while (p < end && lineCount < MAX_LINES) {
            int limit = Math.min(end, p + window);
            int fit = paint.breakText(text, p, limit, true, width, null);
            if (fit == limit - p && limit < end) {
                limit = Math.min(end, p + 4096);
                fit = paint.breakText(text, p, limit, true, width, null);
            }
            if (fit <= 0) fit = 1;
            if (fit > end - p) fit = end - p;

            int cut = p + fit;
            // 不要在英文单词中间断行：往回退到最近的空白。
            // 注意：退不到空白时必须保持原 cut —— 这里曾经因为把「扫到的最小位置」
            // 当成断点，导致没有空格的整段中文每行只出一个字。
            if (cut < end && isWordChar(text.charAt(cut - 1)) && isWordChar(text.charAt(cut))) {
                int wordStart = cut - 1;
                while (wordStart > p && isWordChar(text.charAt(wordStart - 1))) wordStart--;
                int back = wordStart - 1;
                int min = Math.max(p + 1, cut - 200);
                boolean foundSpace = false;
                while (back >= min) {
                    char c = text.charAt(back);
                    if (c == ' ' || c == '\t') {
                        foundSpace = true;
                        break;
                    }
                    back--;
                }
                if (foundSpace && back > p) {
                    cut = back;                 // 退到单词之间
                } else if (wordStart > p) {
                    cut = wordStart;            // 整个单词挪到下一行
                }
            }
            // 中文标点不落行首：能塞进去就塞进上一行
            if (cut < end && isNoLineStart(text.charAt(cut))) {
                float used = paint.measureText(text, p, cut);
                if (used + paint.measureText(text, cut, cut + 1) <= width * 1.02f) cut++;
            }
            // 不要把 emoji 之类的代理对劈成两半：断点若落在高代理之后就退回它前面
            if (cut < end && Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
            // 兜底必须前进，且前进的是「一个完整码点」而不是一个 char（v2.8.2）。
            // 否则当一行只放得下 emoji 的一半时，cut=p+1 会把代理对从中间劈开，
            // 两行各留半个代理、显示成乱码。codePointAt 对孤立代理返回 1，安全。
            if (cut <= p) cut = p + Character.charCount(text.codePointAt(p));

            addLine(base + p, base + cut);
            p = cut;
        }
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isNoLineStart(char c) {
        return "，。、；：！？)]}）”’》」』】…—".indexOf(c) >= 0;
    }

    private void addLine(int start, int end) {
        if (lineCount == lineStart.length) {
            lineStart = grow(lineStart);
            lineEnd = grow(lineEnd);
        }
        lineStart[lineCount] = start;
        lineEnd[lineCount] = end;
        lineCount++;
    }

    private static int[] grow(int[] a) {
        int[] b = new int[a.length * 2];
        System.arraycopy(a, 0, b, 0, a.length);
        return b;
    }

    private static long[] grow(long[] a) {
        long[] b = new long[a.length * 2];
        System.arraycopy(a, 0, b, 0, a.length);
        return b;
    }

    // ------------------------------------------------------------ 按需取文本

    /** 第 index 行（0 起）的文本；跨块时拼接。 */
    String lineText(int index) {
        if (index < 0 || index >= lineCount) return "";
        int s = lineStart[index];
        int e = lineEnd[index];
        if (s >= e) return "";
        int c = chunkOf(s);
        if (c < 0) return "";
        String t = chunkText(c);
        int from = s - chunkChar[c];
        int to = e - chunkChar[c];
        if (from < 0 || from >= t.length()) return "";
        if (to <= t.length()) return t.substring(from, to);

        StringBuilder sb = new StringBuilder(t.length() - from + 64);
        sb.append(t, from, t.length());
        int need = to - t.length();
        for (int k = c + 1; k < chunkCount && need > 0; k++) {
            String u = chunkText(k);
            int take = Math.min(need, u.length());
            sb.append(u, 0, take);
            need -= take;
        }
        return sb.toString();
    }

    /** 第 index 行的全局起始字符偏移（搜索高亮 / 章节定位用）。 */
    int lineStartChar(int index) {
        if (index < 0 || index >= lineCount) return 0;
        return lineStart[index];
    }

    /** 第 index 行的全局结束字符偏移（不含换行）。 */
    int lineEndChar(int index) {
        if (index < 0 || index >= lineCount) return 0;
        return lineEnd[index];
    }

    private interface ChunkVisitor {
        boolean visit(int index, String text);
    }

    /**
     * 顺序读取每个解码块，用独立的解码器与临时缓冲，不碰 lineText 的共享缓存
     * （可以在后台搜索线程调用，不会和主线程绘制互相踩）。
     */
    private void scanChunks(ChunkVisitor visitor) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "r");
            for (int i = 0; i < chunkCount; i++) {
                long start = chunkByteStart[i];
                long end = chunkByteEnd[i];
                int len = (int) Math.max(0, Math.min(Integer.MAX_VALUE, end - start));
                if (len <= 0) continue;
                byte[] data = new byte[len];
                raf.seek(start);
                raf.readFully(data);
                String text = new String(data, charset);
                if (!visitor.visit(i, text)) break;
            }
        } catch (Throwable ignored) {
            // 读取失败就返回已收集到的部分，与 lineText 的兜底一致
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static final class SearchOutcome {
        final int[] starts;
        final String[] snippets;
        final boolean truncated;

        SearchOutcome(int[] starts, String[] snippets, boolean truncated) {
            this.starts = starts;
            this.snippets = snippets;
            this.truncated = truncated;
        }
    }

    /** 全文搜索：返回命中绝对偏移 + 附近片段（后台线程可调用，支持取消）。 */
    SearchOutcome findMatches(final String query, final int max, final TextSearch.Cancel cancel) {
        if (query == null || query.length() == 0 || max <= 0) {
            return new SearchOutcome(new int[0], new String[0], false);
        }
        final int[] found = new int[max];
        final String[] foundSnippets = new String[max];
        final int[] count = new int[]{0};
        final boolean[] truncated = new boolean[]{false};
        scanChunks(new ChunkVisitor() {
            @Override
            public boolean visit(int index, String text) {
                if (cancel != null && cancel.isCancelled()) return false;
                int from = 0;
                while (from <= text.length() - query.length()) {
                    if (cancel != null && cancel.isCancelled()) return false;
                    int pos = TextSearch.indexOfIgnoreCase(text, query, from);
                    if (pos < 0) break;
                    if (count[0] >= max) {
                        truncated[0] = true;
                        return false;
                    }
                    found[count[0]] = chunkChar[index] + pos;
                    foundSnippets[count[0]] = TextSearch.snippet(text, pos,
                            pos + query.length(), 22);
                    count[0]++;
                    from = pos + query.length();
                }
                return true;
            }
        });
        int n = count[0];
        int[] out = new int[n];
        String[] snippets = new String[n];
        System.arraycopy(found, 0, out, 0, n);
        System.arraycopy(foundSnippets, 0, snippets, 0, n);
        return new SearchOutcome(out, snippets, truncated[0]);
    }

    /** 识别 TXT 章节标题（后台线程可调用）；按文档顺序返回。 */
    List<TxtChapters.Chapter> detectChapters() {
        final List<TxtChapters.Chapter> out = new ArrayList<TxtChapters.Chapter>();
        final int maxChapters = 5000;
        scanChunks(new ChunkVisitor() {
            @Override
            public boolean visit(int index, String text) {
                int start = 0;
                int len = text.length();
                while (start <= len) {
                    int nl = text.indexOf('\n', start);
                    int end = nl < 0 ? len : nl;
                    if (end > start && text.charAt(end - 1) == '\r') end--;
                    if (end > start) {
                        String line = text.substring(start, end);
                        TxtChapters.Chapter c = TxtChapters.matchLine(line,
                                chunkChar[index] + start);
                        if (c != null) {
                            out.add(c);
                            if (out.size() >= maxChapters) return false;
                        }
                    }
                    if (nl < 0) break;
                    start = nl + 1;
                }
                return true;
            }
        });
        return out;
    }

    /** 字符偏移所在的行号（没有的取最近的前一行）。 */
    int lineAtChar(int charOffset) {
        if (lineCount == 0) return 0;
        int lo = 0;
        int hi = lineCount - 1;
        int best = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lineStart[mid] <= charOffset) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /** 字符偏移落在哪一块（二分；块按字符偏移单调递增）。 */
    private int chunkOf(int charPos) {
        int lo = 0;
        int hi = chunkCount - 1;
        int best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (chunkChar[mid] <= charPos) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /** 最近用过的块做单块缓存：顺序阅读时每次翻页通常只碰 1–2 块。 */
    private String chunkText(int index) {
        if (index == cachedChunk && cachedChunkText != null) return cachedChunkText;
        if (index == prevChunk && prevChunkText != null) {
            // 视口跨两块时会在两块之间来回取，留两个槽省掉反复开文件
            int c = cachedChunk;
            String t = cachedChunkText;
            cachedChunk = index;
            cachedChunkText = prevChunkText;
            prevChunk = c;
            prevChunkText = t;
            return cachedChunkText;
        }
        byte[] data = new byte[(int) Math.max(0, chunkByteEnd[index] - chunkByteStart[index])];
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(file, "r");
            raf.seek(chunkByteStart[index]);
            raf.readFully(data);
            prevChunk = cachedChunk;
            prevChunkText = cachedChunkText;
            cachedChunk = index;
            cachedChunkText = new String(data, charset);
            return cachedChunkText;
        } catch (Throwable t) {
            return "";
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
