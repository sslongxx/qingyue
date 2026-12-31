package com.QingYue.viewer;

import java.io.File;

/**
 * 应用私有缓存目录的统计与清理（v2.13.0）。
 *
 * <p>只操作调用方给的目录（设置页传 {@code getCacheDir()}），不碰外部存储，
 * 也不碰 SharedPreferences；纯 java.io，可在 JVM 中验证。</p>
 */
public final class StorageCleanup {

    private StorageCleanup() {
    }

    /** 目录（或文件）占用的字节数；不存在 / 读不到返回 0。 */
    public static long sizeBytes(File f) {
        if (f == null || !f.exists()) return 0;
        try {
            if (f.isFile()) return f.length();
            File[] children = f.listFiles();
            if (children == null) return 0;
            long total = 0;
            for (File c : children) total += sizeBytes(c);
            return total;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 清空目录内容（保留目录本身）；符号链接按文件删除，不跟随。 */
    public static void clearContents(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        try {
            File[] children = dir.listFiles();
            if (children == null) return;
            for (File c : children) deleteRecursively(c);
        } catch (Throwable ignored) {
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null) return;
        try {
            if (f.isDirectory() && !isSymlink(f)) {
                File[] children = f.listFiles();
                if (children != null) {
                    for (File c : children) deleteRecursively(c);
                }
            }
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    private static boolean isSymlink(File f) {
        try {
            File parent = f.getParentFile();
            if (parent == null) return false;
            File canon = new File(parent.getCanonicalFile(), f.getName());
            return !canon.getCanonicalPath().equals(canon.getAbsolutePath());
        } catch (Throwable t) {
            return false;
        }
    }
}
