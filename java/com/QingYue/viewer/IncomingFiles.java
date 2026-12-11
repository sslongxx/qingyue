package com.QingYue.viewer;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 「系统打开方式 / 分享 / SAF 文件选择器」送进来的 {@code content://} URI 的接收工具。
 *
 * <p>从 {@link ReaderActivity} 抽出来（v2.8.2）。此前 openTxtUri / openUri / openPptxUri /
 * openEpubUri / openDocxUri 五个方法各自抄了一遍「复制到缓存再打开」，约 70 行重复代码，
 * 而且它们都只在正常路径的末尾调用 {@code in.close() / out.close()} —— 一旦
 * {@code out.write()} 中途抛异常（存储写满、provider 断开），两个流都不会关闭，句柄泄漏。
 * 这里统一成一份实现，并在 finally 里关闭，行为对所有格式一致。</p>
 *
 * <p>其中 {@link #streamToFile(InputStream, File)} 只依赖 {@code java.io}、不碰 Android 类，
 * 因此可以在纯 JVM 下探针验证（不需要 Android 运行时）。</p>
 */
public final class IncomingFiles {

    private IncomingFiles() {
    }

    /**
     * 把 URI 指向的内容复制到 {@code cacheDir/cacheName}，返回可随机读取的本地文件。
     *
     * @return 成功返回目标文件；URI 为空、流打不开或复制中途失败都返回 {@code null}。
     */
    public static File copyToCache(ContentResolver cr, File cacheDir, Uri uri, String cacheName) {
        if (cr == null || cacheDir == null || uri == null || cacheName == null) return null;
        InputStream in = null;
        try {
            in = cr.openInputStream(uri);
            if (in == null) return null;
            File tmp = new File(cacheDir, cacheName);
            // 注意：输入流由本方法的 finally 统一关闭，输出流在 streamToFile 内关闭。
            if (!streamToFile(in, tmp)) {
                // 写了一半的文件不要留在缓存里：既占空间，又可能被下次同名复制误当成完整文件
                deleteQuietly(tmp);
                return null;
            }
            return tmp;
        } catch (Exception e) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    /**
     * 把输入流写进目标文件（覆盖写）。输出流一定被关闭，输入流的关闭交给调用方。
     *
     * <p>循环条件用 {@code != -1} 而不是 {@code > 0}：{@code InputStream.read} 允许返回 0
     * （非阻塞源、某些 provider 的包装流就会），按 {@code > 0} 判断会把它当成读完，
     * 文件被静默截断却返回 {@code true}，用户拿到的是一个坏掉的副本。</p>
     *
     * <p>先写 {@code 目标.part} 再改名，不直接往目标文件里灌。缓存名是固定的
     * （{@code incoming.pdf} 等），分屏 / 多任务时另一个 ReaderActivity 可能正拿着
     * 同名文件在解析；直接覆盖会把它的内容**当场改掉**，而 rename 之后旧句柄仍然
     * 指向旧 inode（Linux 语义），对面读的还是一份完整的旧文档。</p>
     *
     * @return 完整写完返回 true；中途任何异常都返回 false（此时文件可能不完整，调用方应弃用）。
     */
    public static boolean streamToFile(InputStream in, File out) {
        if (in == null || out == null) return false;
        File part = new File(out.getPath() + ".part");
        OutputStream os = null;
        try {
            os = new FileOutputStream(part);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
            os.flush();
            closeQuietly(os);          // 改名之前必须先关，Windows 上开着的文件不能 rename
            os = null;
            if (!part.renameTo(out)) {
                // 极少数实现 rename 会失败（目标存在且文件系统不支持覆盖改名）：退回直接替换
                deleteQuietly(out);
                if (!part.renameTo(out)) {
                    deleteQuietly(part);
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            closeQuietly(os);
            deleteQuietly(part);
            return false;
        }
    }

    /**
     * 取 URI 的显示文件名：优先查 {@link OpenableColumns#DISPLAY_NAME}，
     * 查不到退回路径最后一段，再不行给一个没有扩展名的占位名。
     *
     * <p>注意：不要在这里写死 {@code .pdf} 后缀——返回的名字会交给
     * {@link DocTypes#resolve(String, String)} 按扩展名判定类型，写死 pdf 会把
     * docx / txt 误判成 PDF。</p>
     */
    public static String displayName(ContentResolver cr, Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = cr == null ? null : cr.query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
            // 有些 provider 不支持 query，忽略后走下面的兜底
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (name == null && uri != null) name = uri.getLastPathSegment();
        return name == null ? "document" : name;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null) {
            try {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            } catch (Exception ignored) {
            }
        }
    }
}
