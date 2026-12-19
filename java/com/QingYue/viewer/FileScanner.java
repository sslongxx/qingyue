package com.QingYue.viewer;

import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 目录列举：只列子目录与受支持的文档，支持按名称 / 修改时间排序。 */
public final class FileScanner {

    /** 排序方式：名称升序。 */
    public static final int SORT_NAME = 0;
    /** 排序方式：修改时间降序（最新在前）。 */
    public static final int SORT_TIME = 1;
    /** 排序方式：查看时间降序（最近看过的在前，没看过的按名称排在后面）。 */
    public static final int SORT_VIEWED = 2;

    private FileScanner() {
    }

    public static File root() {
        return Environment.getExternalStorageDirectory();
    }

    /** 列举一个目录，按名称排序（默认）。 */
    public static List<DocItem> list(File dir) {
        return list(dir, SORT_NAME, null);
    }

    /** 按 sortMode 列举一个目录（无需查看时间时 prefs 可为 null）。 */
    public static List<DocItem> list(File dir, int sortMode) {
        return list(dir, sortMode, null);
    }

    /**
     * 按 sortMode 列举一个目录（不递归，避免扫描整盘）。读取失败时返回空列表。
     * 按查看时间排序时需要 prefs 提供每份文档的查看时间。
     */
    public static List<DocItem> list(File dir, final int sortMode, final Prefs prefs) {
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
        // 查看时间在后台线程一次性取好，避免比较器里反复读 SharedPreferences
        final Map<String, Long> viewed = new HashMap<>();
        if (sortMode == SORT_VIEWED && prefs != null) {
            for (DocItem it : dirs) viewed.put(it.key(), prefs.viewedAt(it.key()));
            for (DocItem it : files) viewed.put(it.key(), prefs.viewedAt(it.key()));
        }
        Comparator<DocItem> order = new Comparator<DocItem>() {
            @Override
            public int compare(DocItem a, DocItem b) {
                if (sortMode == SORT_TIME) {
                    if (b.modified > a.modified) return 1;
                    if (b.modified < a.modified) return -1;
                } else if (sortMode == SORT_VIEWED) {
                    long va = viewed.containsKey(a.key()) ? viewed.get(a.key()) : 0L;
                    long vb = viewed.containsKey(b.key()) ? viewed.get(b.key()) : 0L;
                    if (vb > va) return 1;
                    if (vb < va) return -1;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        };
        Collections.sort(dirs, order);
        Collections.sort(files, order);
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
