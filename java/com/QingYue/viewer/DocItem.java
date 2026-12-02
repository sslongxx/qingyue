package com.QingYue.viewer;

import android.net.Uri;

import java.io.File;
import java.util.Locale;

/**
 * 文件列表中的一项：目录、本地文件，或来自 SAF / 系统分享的内容 URI。
 */
public final class DocItem {

    public static final int TYPE_PDF = 0;
    public static final int TYPE_DOCX = 1;
    public static final int TYPE_DOC = 2;
    public static final int TYPE_OTHER = 3;
    public static final int TYPE_TXT = 4;
    public static final int TYPE_EPUB = 5;
    public static final int TYPE_PPTX = 6;
    public static final int TYPE_PPT = 7;

    public final String name;
    public final File file;
    public final Uri uri;
    public final boolean isDir;
    public final long size;
    public final long modified;
    public final int type;

    private DocItem(String name, File file, Uri uri, boolean isDir,
                    long size, long modified, int type) {
        this.name = name;
        this.file = file;
        this.uri = uri;
        this.isDir = isDir;
        this.size = size;
        this.modified = modified;
        this.type = type;
    }

    public static DocItem dir(File f) {
        return new DocItem(f.getName(), f, null, true, 0L, f.lastModified(), TYPE_OTHER);
    }

    public static DocItem of(File f) {
        return new DocItem(f.getName(), f, null, false, f.length(), f.lastModified(),
                typeOf(f.getName()));
    }

    public static DocItem ofUri(Uri uri, String name, long size) {
        return new DocItem(name, null, uri, false, size, 0L, typeOf(name));
    }

    public static int typeOf(String fileName) {
        String n = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (n.endsWith(".pdf")) return TYPE_PDF;
        if (n.endsWith(".docx")) return TYPE_DOCX;
        if (n.endsWith(".doc")) return TYPE_DOC;
        if (n.endsWith(".txt")) return TYPE_TXT;
        if (n.endsWith(".epub")) return TYPE_EPUB;
        if (n.endsWith(".pptx")) return TYPE_PPTX;
        if (n.endsWith(".ppt")) return TYPE_PPT;
        return TYPE_OTHER;
    }

    /** 是否在文件列表中列出（当前版本：PDF / docx / doc / txt）。 */
    public static boolean isListable(String fileName) {
        int t = typeOf(fileName);
        return t == TYPE_PDF || t == TYPE_DOCX || t == TYPE_DOC || t == TYPE_TXT
                || t == TYPE_EPUB || t == TYPE_PPTX || t == TYPE_PPT;
    }

    /** 「记住上次阅读位置」用的稳定键。 */
    public String key() {
        return file != null ? file.getAbsolutePath() : String.valueOf(uri);
    }

    public String badge() {
        switch (type) {
            case TYPE_PDF: return "PDF";
            case TYPE_DOCX: return "DOCX";
            case TYPE_TXT: return "TXT";
            case TYPE_EPUB: return "EPUB";
            case TYPE_PPTX: return "PPTX";
            case TYPE_PPT: return "PPT";
            case TYPE_DOC: return "DOC";
            default: return "目录";
        }
    }
}
