package com.QingYue.viewer;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * EPUB 极简解析：只做「目录 + 正文纯文本」。
 *
 * 有意偷懒的地方（本项目里 EPUB 不是重点，够看就行）：
 *   · 不渲染图片、CSS、表格布局，XHTML 一律转纯文本；
 *   · 目录拍平（不保留层级缩进），EPUB3 的 nav 与 EPUB2 的 NCX 都支持；
 *   · 不处理脚注弹窗、链接跳转、DRM（加密的 EPUB 直接报错）。
 *
 * 产物是一个 UTF-8 的 .txt，直接交给 {@link TxtView} 显示——分块读取、字号调节、
 * 夜间模式、滚动都是现成的，不必再写一套渲染。
 *
 * 解析在后台线程做；纯 IO + 正则，可 headless 验证（tools/probe/EpubProbe）。
 */
public final class EpubLoader {

    public static final class Toc {
        public final String label;
        public final String href;      // 相对 OPF 的路径（已去掉 #fragment）
        public int charOffset;         // 在生成 txt 里的字符偏移

        Toc(String label, String href) {
            this.label = label;
            this.href = href;
        }
    }

    public static final class Result {
        public final List<Toc> toc = new ArrayList<>();
        public String title = "";
        public int chapterCount;
        public int charCount;
    }

    private EpubLoader() {
    }

    // ------------------------------------------------------------ 预编译正则（v2.8.2）
    // 这些模式在解析一本 EPUB 时会被调用成几十上百次（每章一次 htmlToText / decodeEntities /
    // detectCharset）。String.replaceAll 每次都会重新 Pattern.compile，纯属浪费；
    // 全部预编译成 static final，行为不变，只省 CPU。
    private static final Pattern RE_XML_ENCODING = Pattern.compile("(?i)encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']");
    private static final Pattern RE_META_CHARSET = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)");
    private static final Pattern RE_NCX_ITEM = Pattern.compile(
            "(?is)<text[^>]*>(.*?)</text>.*?<content[^>]*src\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern RE_NAV_BLOCK = Pattern.compile("(?is)<nav\\b[^>]*>(.*?)</nav>");
    private static final Pattern RE_NAV_A = Pattern.compile(
            "(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>");
    private static final Pattern RE_NUM_ENTITY = Pattern.compile("&#(x?)([0-9a-fA-F]+);");
    private static final Pattern RE_STRIP_TAGS = Pattern.compile("(?is)<[^>]+>");
    private static final Pattern RE_WS_RUN = Pattern.compile("\\s+");
    // htmlToText 用
    private static final Pattern RE_SCRIPT = Pattern.compile("(?is)<(script|style|head|title)\\b.*?</\\1\\s*>");
    private static final Pattern RE_COMMENT = Pattern.compile("(?is)<!--.*?-->");
    private static final Pattern RE_BR = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern RE_BLOCK_END = Pattern.compile("(?i)</(p|div|h[1-6]|li|tr|blockquote|section|article|figcaption)\\s*>");
    private static final Pattern RE_HR = Pattern.compile("(?i)<(hr|/tr)\\s*/?>");
    private static final Pattern RE_TD = Pattern.compile("(?i)</t[dh]\\s*>");
    private static final Pattern RE_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern RE_SPACES = Pattern.compile("[ \\t\\x0B\\f\\r]+");
    private static final Pattern RE_NL_PAD = Pattern.compile(" *\\n *");
    private static final Pattern RE_NL_MANY = Pattern.compile("\\n{3,}");

    /** 解析 epub，把正文按 spine 顺序写成 UTF-8 文本；目录里的 charOffset 指向对应章节开头。 */
    public static Result load(File epub, File outTxt) throws Exception {
        ZipFile zip = new ZipFile(epub);
        try {
            String opfPath = findOpf(zip);
            String opfDir = dirOf(opfPath);
            Opf opf = parseOpf(zip, opfPath, opfDir);
            if (opf.spine.isEmpty()) throw new IOException("EPUB 没有可读的章节（spine 为空）");

            // 先抓目录（此时还不知道偏移），再按 spine 抽文本，最后把 href 映射成偏移
            List<Toc> toc = parseToc(zip, opf);

            Result r = new Result();
            r.title = opf.title;
            // 章节 → 文本偏移
            int[] start = new int[opf.spine.size()];
            charCountAndWrite(zip, opf, outTxt, start, r);

            for (Toc t : toc) {
                int idx = opf.spineIndex(t.href);
                t.charOffset = idx >= 0 ? start[idx] : 0;
                r.toc.add(t);
            }
            r.chapterCount = opf.spine.size();
            return r;
        } finally {
            try {
                zip.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------ OPF

    private static final class Item {
        String id;
        String href;        // 相对 OPF 的路径
        String mediaType;
        String properties;
    }

    private static final class Opf {
        String dir;
        String title = "";
        final LinkedHashMap<String, Item> items = new LinkedHashMap<>();
        final List<String> spine = new ArrayList<>();      // 已解析成 href
        String ncxHref;

        int spineIndex(String href) {
            for (int i = 0; i < spine.size(); i++) {
                if (samePath(spine.get(i), href)) return i;
            }
            return -1;
        }
    }

    private static Opf parseOpf(ZipFile zip, String opfPath, String opfDir) throws Exception {
        Opf opf = new Opf();
        opf.dir = opfDir;
        InputStream in = open(zip, opfPath);
        if (in == null) throw new IOException("找不到 OPF：" + opfPath);
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setInput(in, null);
            String pendingIdref = null;
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String name = p.getName();
                    if ("item".equals(name)) {
                        Item it = new Item();
                        it.id = attr(p, "id");
                        it.href = resolve(opfDir, attr(p, "href"));
                        it.mediaType = attr(p, "media-type");
                        it.properties = attr(p, "properties");
                        if (it.id != null && it.href != null) opf.items.put(it.id, it);
                    } else if ("spine".equals(name)) {
                        String tocId = attr(p, "toc");
                        if (tocId != null) {
                            Item ncx = opf.items.get(tocId);
                            if (ncx != null) opf.ncxHref = ncx.href;
                        }
                    } else if ("itemref".equals(name)) {
                        pendingIdref = attr(p, "idref");
                        if (pendingIdref != null) {
                            Item it = opf.items.get(pendingIdref);
                            if (it != null && it.href != null) opf.spine.add(it.href);
                        }
                    } else if ("title".equals(name) && opf.title.isEmpty()) {
                        opf.title = textOf(p);
                    }
                }
                ev = p.next();
            }
        } catch (Throwable t) {
            // OPF 不合法时不至于整本失败：尽量用已解析到的部分
            if (opf.items.isEmpty()) throw new IOException("EPUB 的 OPF 解析失败: " + t.getMessage());
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return opf;
    }

    private static String findOpf(ZipFile zip) throws Exception {
        InputStream in = open(zip, "META-INF/container.xml");
        if (in != null) {
            try {
                XmlPullParser p = Xml.newPullParser();
                p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
                p.setInput(in, null);
                int ev = p.getEventType();
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG && "rootfile".equals(p.getName())) {
                        String path = attr(p, "full-path");
                        if (path != null) return path;
                    }
                    ev = p.next();
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
        // 兜底：zip 里第一个 .opf
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (n.toLowerCase().endsWith(".opf")) return n;
        }
        throw new IOException("不是有效的 EPUB（找不到 OPF）");
    }

    // ------------------------------------------------------------ 目录

    private static List<Toc> parseToc(ZipFile zip, Opf opf) {
        List<Toc> out = new ArrayList<>();
        // EPUB3：manifest 里 properties 含 nav 的 XHTML
        for (Item it : opf.items.values()) {
            if (it.properties != null && it.properties.contains("nav")) {
                parseNavXhtml(zip, it.href, out);
                if (!out.isEmpty()) return out;
            }
        }
        // EPUB2：NCX
        if (opf.ncxHref != null) parseNcx(zip, opf.ncxHref, out);
        if (!out.isEmpty()) return out;
        // 兜底：所有 xhtml 按文件名当目录
        for (String href : opf.spine) {
            String base = href.substring(href.lastIndexOf('/') + 1);
            out.add(new Toc(base, href));
        }
        return out;
    }

    /** NCX：按文档顺序把 <text>标签</text> 与 <content src> 配对。 */
    private static void parseNcx(ZipFile zip, String href, List<Toc> out) {
        String s = readText(zip, href, null);
        if (s == null) return;
        // 只取 <navMap> 里的条目：<docTitle> 里也有 <text>，不限定范围会把书名当成第一章
        int map = s.toLowerCase().indexOf("<navmap");
        if (map >= 0) {
            int end = s.toLowerCase().lastIndexOf("</navmap>");
            s = end > map ? s.substring(map, end) : s.substring(map);
        }
        Matcher m = RE_NCX_ITEM.matcher(s);
        while (m.find()) {
            String label = cleanLabel(m.group(1));
            String src = resolve(dirOf(href), stripFragment(m.group(2)));
            if (!label.isEmpty()) out.add(new Toc(label, src));
        }
    }

    /** nav.xhtml：取类型为 toc 的 nav（找不到就用第一个 nav）里的 <a href>。 */
    private static void parseNavXhtml(ZipFile zip, String href, List<Toc> out) {
        String s = readText(zip, href, null);
        if (s == null) return;
        String section = s;
        Matcher nav = RE_NAV_BLOCK.matcher(s);
        String tocNav = null;
        while (nav.find()) {
            String block = nav.group();
            if (block.toLowerCase().contains("toc")) {
                tocNav = block;
                break;
            }
            if (tocNav == null) tocNav = block;
        }
        if (tocNav != null) section = tocNav;
        Matcher a = RE_NAV_A.matcher(section);
        while (a.find()) {
            String label = cleanLabel(a.group(2));
            if (label.isEmpty()) continue;
            out.add(new Toc(label, resolve(dirOf(href), stripFragment(a.group(1)))));
        }
    }

    private static String cleanLabel(String raw) {
        String s = RE_STRIP_TAGS.matcher(raw).replaceAll(" ");
        s = decodeEntities(s);
        return RE_WS_RUN.matcher(s).replaceAll(" ").trim();
    }

    // ------------------------------------------------------------ 正文

    private static void charCountAndWrite(ZipFile zip, Opf opf, File outTxt,
                                          int[] start, Result r) throws IOException {
        Writer w = new OutputStreamWriter(new FileOutputStream(outTxt), Charset.forName("UTF-8"));
        int pos = 0;
        int written = 0;
        try {
            for (int i = 0; i < opf.spine.size(); i++) {
                String href = opf.spine.get(i);
                String body = readText(zip, href, null);
                if (body == null) continue;
                String text = htmlToText(body).trim();
                if (text.isEmpty()) continue;
                if (written > 0) {
                    w.write("\n\n");
                    pos += 2;
                }
                // 偏移必须记在分隔空行之后，否则目录跳转会落在章节标题的上一行
                start[i] = pos;
                // 章节之间插一条分隔线，长书里能看出换章了
                w.write(text);
                pos += text.length();
                written++;
            }
            if (written == 0) {
                w.write("（这个 EPUB 没有可显示的文本内容）");
                pos = 17;
            }
            r.charCount = pos;
        } finally {
            w.close();
        }
    }

    /** XHTML → 纯文本：去脚本/样式/标签，块级标签转换行，解实体。 */
    public static String htmlToText(String html) {
        String s = html;
        s = RE_SCRIPT.matcher(s).replaceAll(" ");
        s = RE_COMMENT.matcher(s).replaceAll(" ");
        s = RE_BR.matcher(s).replaceAll("\n");
        s = RE_BLOCK_END.matcher(s).replaceAll("\n");
        s = RE_HR.matcher(s).replaceAll("\n");
        s = RE_TD.matcher(s).replaceAll(" ");
        s = RE_TAG.matcher(s).replaceAll("");
        s = decodeEntities(s);
        s = RE_SPACES.matcher(s).replaceAll(" ");
        s = RE_NL_PAD.matcher(s).replaceAll("\n");
        s = RE_NL_MANY.matcher(s).replaceAll("\n\n");
        return s.trim();
    }

    public static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) return s;
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
                .replace("&ldquo;", "“").replace("&rdquo;", "”")
                .replace("&lsquo;", "‘").replace("&rsquo;", "’").replace("&middot;", "·");
        Matcher m = RE_NUM_ENTITY.matcher(s);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(s, last, m.start());
            try {
                int cp = Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16);
                sb.appendCodePoint(normalizeCodePoint(cp));
            } catch (Exception e) {
                sb.append(m.group());
            }
            last = m.end();
        }
        sb.append(s, last, s.length());
        return sb.toString();
    }

    /**
     * HTML5「数字字符引用结束状态」规定的码点规范化（v2.8.2）。
     *
     * 浏览器对 {@code &#0;}、{@code &#xD800;}、{@code &#151;} 这类写法并不是原样输出码点：
     *  - 0 → U+FFFD。原样输出会在正文里夹一个 NUL，TextView 画出方块，写进缓存 txt 也脏；
     *  - 0xD800~0xDFFF（孤立代理）→ U+FFFD。appendCodePoint 会把半个代理塞进字符串，
     *    UTF-8 编码时被替换成 '?'，整段文字就坏了；
     *  - 0x80~0x9F → 按 Windows-1252 对照表换成可打印字符。Word 另存的 HTML 里
     *    {@code &#151;}（—）、{@code &#133;}（…）很常见，原样输出是看不见的 C1 控制码。
     * 其余码点（含 0x10FFFF 以内的非字符）按规范原样保留，不擅自替换。
     */
    private static int normalizeCodePoint(int cp) {
        if (cp == 0 || (cp >= 0xD800 && cp <= 0xDFFF)) return 0xFFFD;
        if (cp >= 0x80 && cp <= 0x9F) {
            int mapped = CP1252[cp - 0x80];
            return mapped == 0 ? cp : mapped;
        }
        return cp;
    }

    /** 0x80~0x9F → Unicode 对照表，0 表示该位置无映射（保留原控制码）。 */
    private static final int[] CP1252 = {
            0x20AC, 0,      0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021,
            0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0,      0x017D, 0,
            0,      0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
            0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0,      0x017E, 0x0178
    };

    // ------------------------------------------------------------ 工具

    private static String attr(XmlPullParser p, String name) {
        return p.getAttributeValue(null, name);
    }

    private static String textOf(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) depth++;
            else if (ev == XmlPullParser.END_TAG) depth--;
            else if (ev == XmlPullParser.TEXT) sb.append(p.getText());
        }
        return sb.toString().trim();
    }

    private static String readText(ZipFile zip, String path, String fallbackCharset) {
        byte[] data = readBytes(zip, path);
        if (data == null) return null;
        String enc = detectCharset(data);
        if (enc == null) enc = fallbackCharset != null ? fallbackCharset : "UTF-8";
        try {
            return new String(data, Charset.forName(enc));
        } catch (Exception e) {
            try {
                return new String(data, Charset.forName(fallbackCharset != null
                        ? fallbackCharset : "UTF-8"));
            } catch (Exception e2) {
                return new String(data);
            }
        }
    }

    /** 从 XML 声明 / meta charset 猜编码；猜不到返回 null。 */
    private static String detectCharset(byte[] data) {
        int n = Math.min(data.length, 2048);
        String head;
        try {
            head = new String(data, 0, n, "ISO-8859-1");
        } catch (Exception e) {
            return null;
        }
        if (head.startsWith("\u00EF\u00BB\u00BF")) return "UTF-8";
        Matcher m = RE_XML_ENCODING.matcher(head);
        if (m.find()) return m.group(1);
        m = RE_META_CHARSET.matcher(head);
        if (m.find()) return m.group(1);
        return null;
    }

    static byte[] readBytes(ZipFile zip, String path) {
        ZipEntry e = zip.getEntry(path);
        if (e == null) e = zip.getEntry(path.startsWith("/") ? path.substring(1) : "/" + path);
        if (e == null) {
            String base = path.substring(path.lastIndexOf('/') + 1);
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry x = en.nextElement();
                if (x.getName().endsWith("/" + base) || x.getName().equals(base)) {
                    e = x;
                    break;
                }
            }
        }
        if (e == null) return null;
        try (InputStream in = zip.getInputStream(e)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                    (int) Math.max(1024, e.getSize()));
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        } catch (IOException e2) {
            return null;
        }
    }

    static InputStream openStream(ZipFile zip, String path) throws IOException {
        return open(zip, path);
    }

    private static InputStream open(ZipFile zip, String path) throws IOException {
        ZipEntry e = zip.getEntry(path);
        if (e == null) e = zip.getEntry("/" + path);
        if (e == null) {
            String base = path.substring(path.lastIndexOf('/') + 1);
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry x = en.nextElement();
                if (x.getName().endsWith("/" + base) || x.getName().equals(base)) {
                    e = x;
                    break;
                }
            }
        }
        return e == null ? null : zip.getInputStream(e);
    }

    private static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    private static String stripFragment(String href) {
        int i = href.indexOf('#');
        return i < 0 ? href : href.substring(0, i);
    }

    /** 以 base 目录为基准解析相对路径，并消掉 "." / ".."。 */
    static String resolve(String base, String href) {
        if (href == null) return null;
        href = stripFragment(href);
        if (href.startsWith("/")) return href.substring(1);
        String path = base == null || base.isEmpty() ? href : base + "/" + href;
        String[] parts = path.split("/");
        ArrayList<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
            } else {
                out.add(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String part : out) {
            if (sb.length() > 0) sb.append('/');
            sb.append(part);
        }
        return sb.toString();
    }

    private static boolean samePath(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.startsWith("./") ? a.substring(2) : a;
        String y = b.startsWith("./") ? b.substring(2) : b;
        try {
            return java.net.URLDecoder.decode(x, "UTF-8")
                    .equalsIgnoreCase(java.net.URLDecoder.decode(y, "UTF-8"));
        } catch (Exception e) {
            return x.equalsIgnoreCase(y);
        }
    }
}
