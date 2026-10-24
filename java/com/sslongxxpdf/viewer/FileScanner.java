package com.sslongxxpdf.viewer;

import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 目录列举：只列子目录与受支持的文档，按名称排序。 */
public final class FileScanner {

    private FileScanner() {
    }

    public static File root() {
        return Environment.getExternalStorageDirectory();
    }

    /** 列举一个目录（不递归，避免扫描整盘）。读取失败时返回空列表。 */
    public static List<DocItem> list(File dir) {
        List<DocItem> out = new ArrayList<>();
        if (dir == null) return out;
        File[] children = dir.listFiles();
        if (children == null) return out;

        List<DocItem> dirs = new ArrayList<>();
        List<DocItem> files = new ArrayList<>();
        for (File f : children) {
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                dirs.add(DocItem.dir(f));
            } else if (f.isFile() && DocItem.isListable(name)) {
                files.add(DocItem.of(f));
            }
        }
        Comparator<DocItem> byName = new Comparator<DocItem>() {
            @Override
            public int compare(DocItem a, DocItem b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        };
        Collections.sort(dirs, byName);
        Collections.sort(files, byName);
        out.addAll(dirs);
        out.addAll(files);
        return out;
    }

    public static int countDocs(List<DocItem> items) {
        int n = 0;
        for (DocItem it : items) if (!it.isDir) n++;
        return n;
    }
}
