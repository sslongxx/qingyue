package com.QingYue.viewer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 在 zip 里按「相对路径」找条目。
 *
 * <p>EPUB / docx / pptx 内部都是用 URL 形式写的相对路径：OPF 的 {@code href}、
 * {@code container.xml} 的 {@code full-path}、OOXML 关系文件的 {@code Target}。
 * 这些路径里的空格、中文、括号经常是百分号转义的（{@code chapter%201.xhtml}、
 * {@code %E5%BA%8F%E7%AB%A0.xhtml}），而 zip 条目名是解码后的真名
 * （{@code chapter 1.xhtml}、{@code 序章.xhtml}）。直接 {@code zip.getEntry(path)}
 * 会找不到条目 —— EPUB 表现为「整章空白 / 目录页点了没反应」，docx 表现为「图片全丢」。</p>
 *
 * <p>查找顺序：原样 → 补/去前导斜杠 → 百分号解码后再试 → 按文件名兜底。
 * 最后一步只比文件名，可能命中别的目录下的同名文件，属于「总比什么都没有好」的兜底。</p>
 *
 * <p>只依赖 {@code java.util.zip}，可以在普通 JVM 上直接测（tools/probe/ZipPathsProbe）。</p>
 */
public final class ZipPaths {

    private ZipPaths() {
    }

    /** 单个正文类条目（XML / XHTML 等）的解压上限：64 MB。 */
    public static final int MAX_TEXT_BYTES = 64 * 1024 * 1024;

    /** 单张图片条目的解压上限：16 MB。超过按坏图跳过，不让一个 zip bomb 把内存撑爆。 */
    public static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;

    /**
     * 找条目；找不到返回 null。
     *
     * @param path 相对 zip 根的路径，允许带前导 {@code /}、含 {@code ../} 已由调用方 normalize
     */
    public static ZipEntry find(ZipFile zip, String path) {
        if (zip == null || path == null || path.isEmpty()) return null;

        ZipEntry e = exact(zip, path);
        if (e != null) return e;

        // 有些包在写的时候没转义，有些工具又转义了两次，这里两种形式都试
        String decoded = percentDecode(path);
        if (!decoded.equals(path)) {
            e = exact(zip, decoded);
            if (e != null) return e;
        }

        // 最后兜底：只比文件名。避开「路径里的 ../ 算错了」这种情况
        String base = basename(decoded);
        if (base.isEmpty()) return null;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry x = en.nextElement();
            String name = x.getName();
            if (name.equals(base) || name.endsWith("/" + base)) return x;
        }
        return null;
    }

    /** 原样、去前导斜杠、加前导斜杠三种形式各试一次。 */
    private static ZipEntry exact(ZipFile zip, String path) {
        ZipEntry e = zip.getEntry(path);
        if (e != null) return e;
        if (path.startsWith("/")) return zip.getEntry(path.substring(1));
        return zip.getEntry("/" + path);
    }

    /** 读取整个条目（正文默认上限）；找不到、读失败或超过上限返回 null。 */
    public static byte[] readBytes(ZipFile zip, String path) {
        return readBytes(zip, path, MAX_TEXT_BYTES);
    }

    /**
     * 读取整个条目，最多接受 {@code maxBytes} 字节。
     *
     * <p>zip 的条目声明大小可以是假的（或者干脆是 -1），所以先看 {@code getSize()} 提前拒绝，
     * 读取过程中再按实际解压出的字节数兜底；超过上限直接返回 null，让调用方按
     * 「空章节 / 坏图」降级，而不是继续分配直到 OOM（P1，v2.9.8）。</p>
     */
    public static byte[] readBytes(ZipFile zip, String path, int maxBytes) {
        ZipEntry e = find(zip, path);
        if (e == null) return null;
        try {
            long size = e.getSize();
            if (maxBytes > 0 && size > maxBytes) return null;
            try (InputStream in = zip.getInputStream(e)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(
                        (int) Math.max(1024, size > 0 ? Math.min(size, 1 << 22) : 8192));
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (maxBytes > 0 && (long) bos.size() + n > maxBytes) return null;
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Exception e2) {
            return null;
        }
    }

    /**
     * 还原 {@code %XX} 转义。
     *
     * <p>不能直接 {@link URLDecoder#decode(String, String)}：那是 form 的规则，
     * 会把 {@code +} 也当成空格，而路径里的 {@code +} 就是一个加号。
     * 先把 {@code +} 转义掉再解码，等价于「只解 %XX」。</p>
     *
     * <p>{@code %} 后面不是合法十六进制时（文件名里真的带 %），解码会抛异常，
     * 此时原样返回，交给调用方的精确匹配。</p>
     */
    public static String percentDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    private static String basename(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }
}
