package com.QingYue.viewer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * 最小 PDF 对象读取器 —— 只为「取页面链接」这一件事服务。
 *
 * <p>为什么需要它：{@code PdfRenderer} 只把页面画成位图，不暴露任何结构信息，
 * 想知道「这一页哪些矩形是链接、点了该去第几页」，只能自己去文件里读。
 * 于是这里实现了一条只读、够用就好的路径：</p>
 *
 * <pre>
 *   文件尾 startxref → xref 表 / xref stream → trailer → /Root
 *   → 对象（含 /ObjStm 对象流、FlateDecode 解压）→ 字典 / 数组 / 引用
 * </pre>
 *
 * <p><b>设计原则：任何异常都不允许冒泡。</b>{@link #open} 失败返回 null，
 * {@link #get} 失败返回 null。调用方的用法必须是「拿不到就不显示链接」，
 * 而不是「解析失败就报错」——{@code PdfRenderer} 能打开的文件，这里未必能解析
 * （对象流、增量更新、轻微损坏都可能），不能因为一个锦上添花的链接功能把文档打开搞坏。</p>
 *
 * <p>不支持的（遇到就退化成 null，不影响其它功能）：加密文件（trailer 有 /Encrypt
 * 直接放弃）、LZW/DCT 等其它过滤器（只解 FlateDecode）、损坏到找不到 startxref 的文件。</p>
 *
 * <p>纯 {@code java.*}，可以在普通 JVM 上测（tools/probe/PdfParseProbe）。</p>
 */
public final class PdfObjects {

    // ---------------------------------------------------------------- 值类型
    // PDF 的基本类型用 Java 的现成类型表示，需要区分的包一层：
    //   字典 → Map<String,Object>（键是去掉前导 / 的名字）
    //   数组 → List<Object>
    //   整数 → Long，实数 → Double，布尔 → Boolean，null → null
    //   名字 → Name，字符串 → PStr，间接引用 → Ref，流 → Stream

    /** 名字对象 {@code /Foo}。 */
    public static final class Name {
        public final String v;

        Name(String v) {
            this.v = v;
        }

        @Override
        public String toString() {
            return "/" + v;
        }
    }

    /** 字符串对象（原样保留字节，PDF 字符串不一定是 UTF-8）。 */
    public static final class PStr {
        public final byte[] b;

        PStr(byte[] b) {
            this.b = b;
        }

        @Override
        public String toString() {
            return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }

    /** 间接引用 {@code n g R}。 */
    public static final class Ref {
        public final int num;
        public final int gen;

        Ref(int num, int gen) {
            this.num = num;
            this.gen = gen;
        }

        @Override
        public String toString() {
            return num + " " + gen + " R";
        }
    }

    /** 流对象：字典 + 原始（未解码）字节。 */
    public static final class Stream {
        public final Map<String, Object> dict;
        public final byte[] raw;

        Stream(Map<String, Object> dict, byte[] raw) {
            this.dict = dict;
            this.raw = raw;
        }
    }

    // ---------------------------------------------------------------- 状态

    private static final int MAX_XREF_DEPTH = 32;      // 增量更新的 /Prev 链
    /** 数组/字典的嵌套上限：畸形文件能写出几万层 "[[[[…]]]]"，递归下去就是 StackOverflowError。 */
    private static final int MAX_PARSE_DEPTH = 64;
    private static final int MAX_STREAM_BYTES = 32 << 20; // 解压后上限，防 zip bomb
    /**
     * /Length 缺失时，向后扫描 endstream 的最大范围。
     *
     * <p>原来是 32 MB，但 /Length 写成间接引用（{@code /Length 12 0 R}）在真实 PDF 里
     * 并不罕见，这种流每个都会走到扫描路径。一次分配 32 MB，几百个流下来就是几个 GB，
     * 低端机直接 OOM。压到 4 MB 仍然覆盖绝大多数流，超出的直接放弃——链接不在流里，
     * 丢一个流不影响功能。</p>
     */
    private static final int SCAN_MAX_BYTES = 4 << 20;

    private final RandomAccessFile raf;
    private final long fileLen;
    /** 对象号 → 文件偏移（传统 xref 或 xref stream 的 type=1）。 */
    private final Map<Integer, Long> offsets = new HashMap<>();
    /** 对象号 → {对象流号, 流内序号}（xref stream 的 type=2）。 */
    private final Map<Integer, int[]> compressed = new HashMap<>();
    /** 解析过的对象缓存。 */
    private final Map<Integer, Object> cache = new HashMap<>();
    /** 对象流解出来的东西：objstm 号 → {对象号数组, 对象数组}。 */
    private final Map<Integer, Object[]> objStmCache = new HashMap<>();
    private Map<String, Object> trailer;
    private String unsupported;

    private PdfObjects(RandomAccessFile raf, long len) {
        this.raf = raf;
        this.fileLen = len;
    }

    /**
     * 打开并读 xref / trailer。
     *
     * @return 解析不了（损坏、加密、找不到 startxref）时返回 null
     */
    public static PdfObjects open(File f) {
        if (f == null || !f.isFile()) return null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            if (len < 64) {
                close(raf);
                return null;
            }
            PdfObjects p = new PdfObjects(raf, len);
            long sx = p.findStartXref();
            if (sx < 0) {
                close(raf);
                return null;
            }
            p.readXrefChain(sx);
            if (p.trailer == null || p.unsupported != null) {
                close(raf);
                return null;
            }
            // 加密文件：解不开，直接放弃（PdfRenderer 那边也会拒绝，我们只是别浪费力气）
            if (p.trailer.get("Encrypt") != null) {
                close(raf);
                return null;
            }
            return p;
        } catch (Throwable t) {
            close(raf);
            return null;
        }
    }

    private static void close(RandomAccessFile r) {
        if (r != null) {
            try {
                r.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void close() {
        close(raf);
        cache.clear();
        objStmCache.clear();
    }

    public Map<String, Object> trailer() {
        return trailer;
    }

    // ---------------------------------------------------------------- 公共取值

    /** 取间接引用的目标；取不到返回 null。 */
    public Object get(int num) {
        if (num < 0) return null;
        if (cache.containsKey(num)) return cache.get(num);
        Object v = null;
        try {
            Long off = offsets.get(num);
            if (off != null) {
                v = parseAt(off, num);
            } else {
                int[] c = compressed.get(num);
                if (c != null) v = fromObjStm(c[0], c[1]);
            }
        } catch (Throwable t) {
            v = null;
        }
        cache.put(num, v);
        return v;
    }

    /** 如果 v 是引用就解一层，否则原样返回。 */
    public Object resolve(Object v) {
        return v instanceof Ref ? get(((Ref) v).num) : v;
    }

    /** v 解析后是字典则返回，否则 null。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dict(Object v) {
        Object o = resolve(v);
        if (o instanceof Map) return (Map<String, Object>) o;
        if (o instanceof Stream) return ((Stream) o).dict;
        return null;
    }

    @SuppressWarnings("unchecked")
    public List<Object> array(Object v) {
        Object o = resolve(v);
        return o instanceof List ? (List<Object>) o : null;
    }

    /** 取名字的值（不带前导 /）；不是名字返回 null。 */
    public String name(Object v) {
        Object o = resolve(v);
        return o instanceof Name ? ((Name) o).v : null;
    }

    /** 取数字；不是数字或取不到返回 def。 */
    public double number(Object v, double def) {
        Object o = resolve(v);
        if (o instanceof Long) return (Long) o;
        if (o instanceof Double) return (Double) o;
        return def;
    }

    /** 取数字数组（如 /Rect、/MediaBox）；长度不足或不是数组返回 null。 */
    public double[] numbers(Object v, int minLen) {
        List<Object> a = array(v);
        if (a == null || a.size() < minLen) return null;
        double[] out = new double[a.size()];
        for (int i = 0; i < a.size(); i++) {
            Object o = resolve(a.get(i));
            if (!(o instanceof Long) && !(o instanceof Double)) return null;
            out[i] = o instanceof Long ? (Long) o : (Double) o;
        }
        return out;
    }

    /**
     * 解出流的数据（目前只支持 FlateDecode，即 zip 压缩；这是 PDF 里最常见的）。
     *
     * @return 解不开返回 null
     */
    public byte[] decodeStream(Stream s) {
        if (s == null) return null;
        try {
            Object filter = resolve(s.dict.get("Filter"));
            List<Object> fs = new ArrayList<>();
            if (filter instanceof List) {
                for (Object o : (List<?>) filter) fs.add(resolve(o));
            } else if (filter != null) {
                fs.add(filter);
            }
            byte[] data = s.raw;
            for (Object fo : fs) {
                String fn = fo instanceof Name ? ((Name) fo).v : null;
                if (fn == null) return null;
                if ("FlateDecode".equals(fn) || "Fl".equals(fn)) {
                    data = inflate(data);
                    if (data == null) return null;
                } else {
                    // ASCIIHex 偶见于小对象，顺手支持；其它（LZW/DCT/JBIG2…）放弃
                    if ("ASCIIHexDecode".equals(fn) || "AHx".equals(fn)) {
                        data = asciiHex(data);
                        if (data == null) return null;
                    } else {
                        return null;
                    }
                }
            }
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] inflate(byte[] raw) {
        if (raw == null || raw.length == 0) return new byte[0];
        Inflater inf = new Inflater();
        try {
            inf.setInput(raw);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length * 3));
            byte[] buf = new byte[16384];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n <= 0) break;      // 0 表示还要更多输入或已结束，继续调只会空转
                out.write(buf, 0, n);
                if (out.size() > MAX_STREAM_BYTES) return null;
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            inf.end();
        }
    }

    private static byte[] asciiHex(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 2 + 1);
        int hi = -1;
        for (byte b : raw) {
            int c = b & 0xFF;
            if (c == '>') break;
            int d;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') d = c - 'A' + 10;
            else continue;                       // 空白等忽略
            if (hi < 0) hi = d;
            else {
                out.write((hi << 4) | d);
                hi = -1;
            }
        }
        if (hi >= 0) out.write(hi << 4);          // 奇数个字符时补 0
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- 文件读取

    private byte[] readAt(long off, int len) throws IOException {
        if (off < 0 || off >= fileLen || len <= 0) return new byte[0];
        int n = (int) Math.min(len, fileLen - off);
        byte[] b = new byte[n];
        raf.seek(off);
        raf.readFully(b, 0, n);
        return b;
    }

    private String latin1(byte[] b) {
        return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** 从尾部找 {@code startxref} 后面的偏移。 */
    private long findStartXref() throws IOException {
        int n = (int) Math.min(4096, fileLen);
        String tail = latin1(readAt(fileLen - n, n));
        int i = tail.lastIndexOf("startxref");
        if (i < 0) return -1;
        return readLongFrom(tail, i + "startxref".length(), -1);
    }

    /** 从字符串 pos 开始跳过空白读一个整数；读不到返回 def。 */
    private static long readLongFrom(String s, int pos, long def) {
        int i = pos;
        while (i < s.length() && isWhite(s.charAt(i))) i++;
        int start = i;
        if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        if (i == start) return def;
        try {
            return Long.parseLong(s.substring(start, i));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean isWhite(char c) {
        return c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0;
    }

    // ---------------------------------------------------------------- xref

    /** 递归读 xref 段；先读到的（新的）优先，旧版本只补缺失的对象。 */
    private void readXrefChain(long offset) {
        readXrefChain(offset, 0);
    }

    private void readXrefChain(long offset, int depth) {
        if (depth > MAX_XREF_DEPTH || offset < 0 || offset >= fileLen) return;
        Map<String, Object> local = null;
        try {
            byte[] head = readAt(offset, 8192);
            String s = latin1(head);
            if (s.startsWith("xref")) {
                local = readClassicXref(offset);
            } else {
                local = readXrefStream(offset);
            }
        } catch (Throwable t) {
            return;
        }
        if (local == null) return;
        if (trailer == null) trailer = local;
        Object prev = local.get("Prev");
        if (prev instanceof Long) readXrefChain((Long) prev, depth + 1);
        else if (prev instanceof Double) readXrefChain((long) (double) (Double) prev, depth + 1);
    }

    /** 传统 xref 表：条目 20 字节一行，后面跟 trailer 字典。 */
    private Map<String, Object> readClassicXref(long offset) throws IOException {
        int span = (int) Math.min(1 << 20, fileLen - offset);   // 1 MB 够放几万条
        String s = latin1(readAt(offset, span));
        if (!s.startsWith("xref")) return null;
        int p = 4;
        do {
            while (p < s.length() && isWhite(s.charAt(p))) p++;
            int lineEnd = s.indexOf('\n', p);
            if (lineEnd < 0) return null;
            String line = s.substring(p, lineEnd).trim();
            if (line.isEmpty()) {                 // 子段之间的空行
                p = lineEnd + 1;
                continue;
            }
            if (line.startsWith("trailer")) break;
            String[] parts = line.split("\\s+");
            if (parts.length < 2) return null;
            int start, count;
            try {
                start = Integer.parseInt(parts[0]);
                count = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            p = lineEnd + 1;
            for (int i = 0; i < count; i++) {
                int e = s.indexOf('\n', p);
                if (e < 0) break;
                String entry = s.substring(p, e);
                p = e + 1;
                if (entry.length() < 17) continue;
                int num = start + i;
                char type = entry.charAt(17);
                long off = readLongFrom(entry, 0, -1);
                long gen = readLongFrom(entry, 11, 0);
                if (type == 'n' && off > 0) {
                    if (!offsets.containsKey(num)) offsets.put(num, off);
                }
            }
        } while (true);

        int t = s.indexOf("trailer", p);
        if (t < 0) return null;
        Parser par = new Parser(s, t + "trailer".length());
        Object o = par.parse();
        return o instanceof Map ? castMap(o) : null;
    }

    /** PDF 1.5+ 的 xref stream：一个 /Type /XRef 的流对象，条目是二进制。 */
    private Map<String, Object> readXrefStream(long offset) throws IOException {
        Object o = parseAt(offset, -1);
        if (!(o instanceof Stream)) return null;
        Stream st = (Stream) o;
        String type = name(st.dict.get("Type"));
        if (!"XRef".equals(type)) return null;
        double[] w = numbers(st.dict.get("W"), 3);
        if (w == null) return null;
        int w0 = (int) w[0], w1 = (int) w[1], w2 = (int) w[2];
        if (w0 < 0 || w1 < 0 || w2 < 0 || w0 + w1 + w2 == 0 || w0 > 8 || w1 > 8 || w2 > 8) return null;

        byte[] data = decodeStream(st);
        if (data == null) return null;

        double[] index = numbers(st.dict.get("Index"), 2);
        if (index == null) {
            double size = number(st.dict.get("Size"), 0);
            index = new double[]{0, size};
        }
        int rec = w0 + w1 + w2;
        if (rec <= 0) return null;
        int pos = 0;
        for (int k = 0; k + 1 < index.length; k += 2) {
            int start = (int) index[k];
            int count = (int) index[k + 1];
            for (int i = 0; i < count; i++) {
                if (pos + rec > data.length) break;
                // 字段宽度为 0 时按规范取默认值：type 默认 1
                long kind = w0 == 0 ? 1 : readField(data, pos, w0);
                long f2 = readField(data, pos + w0, w1);
                long f3 = readField(data, pos + w0 + w1, w2);
                pos += rec;
                int num = start + i;
                if (kind == 1 && f2 > 0) {
                    if (!offsets.containsKey(num)) offsets.put(num, f2);
                } else if (kind == 2 && f2 >= 0) {
                    if (!compressed.containsKey(num)) compressed.put(num, new int[]{(int) f2, (int) f3});
                }
            }
        }
        return castMap(st.dict);
    }

    private static long readField(byte[] d, int off, int width) {
        long v = 0;
        for (int i = 0; i < width; i++) {
            v = (v << 8) | (d[off + i] & 0xFF);
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    // ---------------------------------------------------------------- 对象解析

    /**
     * 解析 offset 处的间接对象，校验对象号一致（不一致说明 xref 坏了，丢掉）。
     *
     * <p>只先读 64 KB 的「对象头」：绝大多数对象（含链接注解）都在这个范围内。
     * 如果它是流且 /Length 更大，再按绝对偏移单独读那一段，避免每个对象都读 1 MB。</p>
     */
    private Object parseAt(long offset, int expectNum) {
        try {
            // 16 KB 足够放下绝大多数对象的字典；更大的内容是流数据，按 /Length 单独读，
            // 不必每个对象都分配 64 KB（500 页的文档就是几十 MB 的垃圾）
            int headLen = (int) Math.min(16384L, fileLen - offset);
            if (headLen <= 0) return null;
            byte[] head = readAt(offset, headLen);
            if (head.length == 0) return null;
            String s = latin1(head);
            Parser p = new Parser(s, 0);
            p.skipWhite();
            long num = p.readLong(-1);
            long gen = p.readLong(-1);
            if (num < 0 || gen < 0) return null;
            if (expectNum >= 0 && num != expectNum) return null;
            if (!p.expect("obj")) return null;
            Object v = p.parse();
            if (p.tooDeep) return null;
            if (!(v instanceof Map)) return v;
            if (!p.tryKeyword("stream")) return v;

            Map<String, Object> d = castMap(v);
            // stream 关键字后面跟 EOL（规范是 CRLF / LF，实际也有只写 CR 的）
            int at = p.pos;
            if (at < head.length && head[at] == '\r') at++;
            if (at < head.length && head[at] == '\n') at++;
            long dataStart = offset + at;

            long len = -1;
            Object lo = d.get("Length");
            if (lo instanceof Long) len = (Long) lo;
            else if (lo instanceof Double) len = (long) (double) (Double) lo;

            byte[] raw;
            if (len >= 0 && len <= MAX_STREAM_BYTES && dataStart + len <= fileLen) {
                raw = readAt(dataStart, (int) len);
            } else {
                raw = scanToEndstream(dataStart, head, at);
            }
            if (raw == null) return v;
            return new Stream(d, raw);
        } catch (Throwable t) {
            return null;
        }
    }

    /** /Length 缺失或不可信时，从流起点开始找 endstream（最多 {@link #SCAN_MAX_BYTES}）。 */
    private byte[] scanToEndstream(long dataStart, byte[] head, int atInHead) {
        try {
            long avail = fileLen - dataStart;
            if (avail <= 0) return new byte[0];
            int want = (int) Math.min(SCAN_MAX_BYTES, avail);
            byte[] all = (atInHead + want <= head.length) ? head : readAt(dataStart, want);
            int from = (all == head) ? atInHead : 0;
            int es = indexOf(all, "endstream", from);
            if (es < 0) return null;
            int end = es;
            if (end > from && all[end - 1] == '\n') end--;
            if (end > from && all[end - 1] == '\r') end--;
            if (end <= from) return new byte[0];
            byte[] out = new byte[end - from];
            System.arraycopy(all, from, out, 0, out.length);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int indexOf(byte[] h, String needle, int from) {
        byte[] n = needle.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        outer:
        for (int i = Math.max(0, from); i + n.length <= h.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (h[i + j] != n[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** 从对象流里取第 index 个对象。 */
    private Object fromObjStm(int stmNum, int index) {
        try {
            Object[] packed = objStmCache.get(stmNum);
            if (packed == null) {
                Object o = get(stmNum);
                if (!(o instanceof Stream)) return null;
                Stream st = (Stream) o;
                byte[] data = decodeStream(st);
                if (data == null) return null;
                int n = (int) number(st.dict.get("N"), 0);
                int first = (int) number(st.dict.get("First"), -1);
                if (n <= 0 || first < 0 || first > data.length) return null;
                String s = latin1(data);
                Parser p = new Parser(s, 0);
                int[] nums = new int[n];
                int[] offs = new int[n];
                for (int i = 0; i < n; i++) {
                    nums[i] = (int) p.readLong(-1);
                    offs[i] = (int) p.readLong(-1);
                    if (nums[i] < 0 || offs[i] < 0) {
                        // 头部对不齐就放弃整个流
                        return null;
                    }
                }
                packed = new Object[]{nums, offs, s, first};
                objStmCache.put(stmNum, packed);
            }
            int[] nums = (int[]) packed[0];
            int[] offs = (int[]) packed[1];
            String s = (String) packed[2];
            int first = (Integer) packed[3];
            if (index < 0 || index >= nums.length) return null;
            int at = first + offs[index];
            if (at < 0 || at >= s.length()) return null;
            Parser p = new Parser(s, at);
            return p.parse();
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 词法 / 语法

    /** 在字符串上解析 PDF 对象。字符串用 ISO-8859-1 表示，一个字符 == 一个字节。 */
    private static final class Parser {
        private final String s;
        private int pos;
        /** 嵌套超过上限时置位：调用方据此丢弃整个对象，而不是拿着半截结构继续用。 */
        private boolean tooDeep;

        Parser(String s, int pos) {
            this.s = s;
            this.pos = Math.max(0, Math.min(pos, s.length()));
        }

        void skipWhite() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (isWhite(c)) {
                    pos++;
                } else if (c == '%') {
                    // 注释到行尾
                    while (pos < s.length() && s.charAt(pos) != '\n' && s.charAt(pos) != '\r') pos++;
                } else {
                    break;
                }
            }
        }

        long readLong(long def) {
            skipWhite();
            int before = pos;
            int start = pos;
            if (pos < s.length() && (s.charAt(pos) == '-' || s.charAt(pos) == '+')) pos++;
            int digits = pos;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            if (pos == digits) {
                // 只有一个孤立的 '-' 或 '+'：指针必须退回去，否则后面的 keyword
                // （true/false/null）会从一个被吃掉符号的位置开始比对，整段错乱
                pos = before;
                return def;
            }
            try {
                return Long.parseLong(s.substring(start, pos));
            } catch (NumberFormatException e) {
                return def;
            }
        }

        boolean expect(String kw) {
            skipWhite();
            if (s.startsWith(kw, pos)) {
                int after = pos + kw.length();
                // 关键字后面必须是分隔符，防止 "endobj" 被当成 "end"
                if (after >= s.length() || isDelim(s.charAt(after)) || isWhite(s.charAt(after))) {
                    pos = after;
                    return true;
                }
            }
            return false;
        }

        boolean tryKeyword(String kw) {
            int save = pos;
            if (expect(kw)) return true;
            pos = save;
            return false;
        }

        /** 解析一个值；遇到无法识别的内容返回 null。 */
        Object parse() {
            return parse(0);
        }

        /**
         * @param depth 数组/字典的嵌套层数。超过 {@link #MAX_PARSE_DEPTH} 就置
         *              {@link #tooDeep} 并返回 null —— 递归深度是畸形文件最容易打爆的地方，
         *              而 StackOverflowError 在 {@code catch (Throwable)} 里虽然接得住，
         *              栈解开的过程中再分配内存未必安全，不如一开始就不让它发生。
         */
        Object parse(int depth) {
            if (depth > MAX_PARSE_DEPTH) {
                tooDeep = true;
                return null;
            }
            skipWhite();
            if (pos >= s.length()) return null;
            char c = s.charAt(pos);
            if (c == '<') {
                if (pos + 1 < s.length() && s.charAt(pos + 1) == '<') return parseDict(depth + 1);
                return parseHexString();
            }
            if (c == '(') return parseLiteralString();
            if (c == '[') return parseArray(depth + 1);
            if (c == '/') return new Name(readName());
            if (c == ']' || c == '>' || c == '}') return null;

            // 数字 / 引用 / 关键字
            int save = pos;
            long a = readLong(Long.MIN_VALUE);
            if (a != Long.MIN_VALUE) {
                // 可能是实数
                if (pos < s.length() && s.charAt(pos) == '.') {
                    pos = save;
                    return readReal();
                }
                // 可能是 "n g R"
                int save2 = pos;
                long b = readLong(Long.MIN_VALUE);
                if (b != Long.MIN_VALUE) {
                    if (tryKeyword("R")) return new Ref((int) a, (int) b);
                }
                pos = save2;
                return a;
            }
            if (s.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            // 不认识的关键字（obj/endobj/stream…）：吞掉一个词，返回 null
            while (pos < s.length() && !isDelim(s.charAt(pos)) && !isWhite(s.charAt(pos))) pos++;
            return null;
        }

        private Double readReal() {
            int start = pos;
            if (pos < s.length() && (s.charAt(pos) == '-' || s.charAt(pos) == '+')) pos++;
            while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) pos++;
            try {
                return Double.parseDouble(s.substring(start, pos));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private String readName() {
            // 已在 '/' 上
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (isWhite(c) || isDelim(c)) break;
                if (c == '#') {
                    // #XX 转义
                    if (pos + 2 < s.length()) {
                        int hi = Character.digit(s.charAt(pos + 1), 16);
                        int lo = Character.digit(s.charAt(pos + 2), 16);
                        if (hi >= 0 && lo >= 0) {
                            sb.append((char) ((hi << 4) | lo));
                            pos += 3;
                            continue;
                        }
                    }
                }
                sb.append(c);
                pos++;
            }
            return sb.toString();
        }

        private Map<String, Object> parseDict(int depth) {
            pos += 2;   // <<
            Map<String, Object> m = new LinkedHashMap<>();
            while (true) {
                skipWhite();
                if (pos + 1 < s.length() && s.charAt(pos) == '>' && s.charAt(pos + 1) == '>') {
                    pos += 2;
                    break;
                }
                if (pos >= s.length()) break;
                if (s.charAt(pos) != '/') {
                    // 键不是名字（损坏的字典）：跳过一个值。必须保证 pos 前进，否则死循环
                    int before = pos;
                    parse(depth);
                    if (pos == before) pos++;
                    continue;
                }
                String key = readName();
                Object val = parse(depth);
                m.put(key, val);
            }
            return m;
        }

        private List<Object> parseArray(int depth) {
            pos++;      // [
            List<Object> a = new ArrayList<>();
            while (true) {
                skipWhite();
                if (pos >= s.length()) break;
                if (s.charAt(pos) == ']') {
                    pos++;
                    break;
                }
                int before = pos;
                Object v = parse(depth);
                if (pos == before) break;      // 没有进展，避免死循环
                a.add(v);
            }
            return a;
        }

        private PStr parseHexString() {
            pos++;      // <
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int hi = -1;
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '>') break;
                int d = Character.digit(c, 16);
                if (d < 0) continue;
                if (hi < 0) hi = d;
                else {
                    out.write((hi << 4) | d);
                    hi = -1;
                }
            }
            if (hi >= 0) out.write(hi << 4);
            return new PStr(out.toByteArray());
        }

        private PStr parseLiteralString() {
            pos++;      // (
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int depth = 1;
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case 'n': out.write('\n'); break;
                        case 'r': out.write('\r'); break;
                        case 't': out.write('\t'); break;
                        case 'b': out.write('\b'); break;
                        case 'f': out.write('\f'); break;
                        case '(': out.write('('); break;
                        case ')': out.write(')'); break;
                        case '\\': out.write('\\'); break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int k = 0; k < 2 && pos < s.length(); k++) {
                                    char o = s.charAt(pos);
                                    if (o < '0' || o > '7') break;
                                    v = v * 8 + (o - '0');
                                    pos++;
                                }
                                out.write(v & 0xFF);
                            } else {
                                out.write(e);
                            }
                    }
                } else if (c == '(') {
                    depth++;
                    out.write('(');
                } else if (c == ')') {
                    if (--depth == 0) break;
                    out.write(')');
                } else {
                    out.write(c & 0xFF);
                }
            }
            return new PStr(out.toByteArray());
        }

        private static boolean isDelim(char c) {
            return c == '(' || c == ')' || c == '<' || c == '>' || c == '['
                    || c == ']' || c == '{' || c == '}' || c == '/' || c == '%';
        }
    }

    /** 调试用：把值转成可读字符串（探针里打印）。 */
    public static String describe(Object v) {
        if (v == null) return "null";
        if (v instanceof Name) return ((Name) v).toString();
        if (v instanceof PStr) return "(" + v + ")";
        if (v instanceof Ref) return v.toString();
        if (v instanceof Stream) return "stream(" + ((Stream) v).raw.length + "B)";
        if (v instanceof Map) return "dict(" + ((Map<?, ?>) v).size() + ")";
        if (v instanceof List) return "array(" + ((List<?>) v).size() + ")";
        return String.valueOf(v);
    }

    /** 名字比较的小工具（PDF 名字区分大小写，这里只是避免到处写 equals）。 */
    static boolean sameName(Object v, String name) {
        return v instanceof Name && name.equals(((Name) v).v);
    }

    static String lower(Object v) {
        return v instanceof Name ? ((Name) v).v.toLowerCase(Locale.ROOT) : "";
    }
}
