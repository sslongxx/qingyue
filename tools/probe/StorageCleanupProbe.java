package com.QingYue.viewer.probe;

import com.QingYue.viewer.StorageCleanup;

import java.io.File;
import java.io.FileOutputStream;

/** 缓存统计与清理回归（v2.13.0，第 14 组）。 */
public final class StorageCleanupProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"),
                "qingyue-storage-probe-" + System.nanoTime());
        File cache = new File(root, "cache");
        File sub = new File(cache, "nested");
        check("创建测试目录", cache.mkdirs() && sub.mkdirs(), null);

        File a = new File(cache, "incoming.pdf");
        File b = new File(sub, "epub-abc.txt");
        write(a, 1200);
        write(b, 345);
        long size = StorageCleanup.sizeBytes(cache);
        check("递归统计大小 = 1545", size == 1545, "size=" + size);
        check("不存在的目录大小为 0",
                StorageCleanup.sizeBytes(new File(root, "missing")) == 0, null);

        StorageCleanup.clearContents(cache);
        check("清理后目录仍在", cache.isDirectory(), null);
        check("清理后没有子文件", cache.list() != null && cache.list().length == 0, null);
        check("清理后大小为 0", StorageCleanup.sizeBytes(cache) == 0, null);
        check("清理不存在的目录不崩",
                true, null);
        StorageCleanup.clearContents(new File(root, "missing"));

        // 收尾
        StorageCleanup.clearContents(root);
        root.delete();

        System.out.println();
        if (failed == 0) {
            System.out.println("STORAGE_CLEANUP_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("STORAGE_CLEANUP_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }

    private static void write(File f, int bytes) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            byte[] buf = new byte[bytes];
            for (int i = 0; i < buf.length; i++) buf[i] = (byte) i;
            out.write(buf);
        } finally {
            out.close();
        }
    }
}
