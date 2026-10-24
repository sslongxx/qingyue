package com.sslongxxpdf.viewer;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * docx 保存管线：备份原文件 → 生成新文件 → 回读校验 → 写到用户选的位置。
 *
 * 抽出来的原因：这些是**与界面无关**的 IO 与校验逻辑，混在 Activity 里既不好读、
 * 也没法单独验证。UI 侧（弹框、菜单）仍然留在 ReaderActivity，它本来就是界面胶水。
 *
 * 安全策略（用户明确选择的）：
 *   · 打开文档时先备份原文件到应用私有目录，改坏了能找回；
 *   · 一律"另存为新文件"，绝不覆盖原文件；
 *   · 先写临时文件，{@link DocxWriter} 内部回读校验通过后，才复制到目标位置。
 */
public final class DocxSaver {

    /** 保存结果回调（主线程）。error 为 null 表示成功。 */
    public interface Callback {
        void onFinished(String error);
    }

    private final Context appContext;
    private final Handler ui = new Handler(Looper.getMainLooper());

    public DocxSaver(Context context) {
        appContext = context.getApplicationContext();
    }

    /** 打开文档时备份原文件。返回备份文件路径；失败返回 null（不打断阅读）。 */
    public File backup(File src, String displayName) {
        try {
            File dir = new File(appContext.getExternalFilesDir(null), "backup");
            if (!dir.exists() && !dir.mkdirs()) return null;
            String base = displayName == null ? "document.docx" : displayName;
            File dst = new File(dir, base.replace('/', '_') + "-"
                    + System.currentTimeMillis() + ".bak.docx");
            copy(new FileInputStream(src), new FileOutputStream(dst));
            return dst;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 生成并保存到 target（后台线程）。
     *
     * 步骤：写临时文件 → {@link DocxWriter#write}（内含回读校验）→ 通过后复制到 target。
     */
    public void saveTo(final File source, final DocxEditSession session, final Uri target,
                       final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final File tmp = new File(appContext.getCacheDir(), "edited.docx");
                final String err = DocxWriter.write(source, tmp, session);
                if (err != null) {
                    post(cb, err);
                    return;
                }
                try {
                    OutputStream out = appContext.getContentResolver().openOutputStream(target);
                    if (out == null) {
                        post(cb, "无法写入所选位置");
                        return;
                    }
                    copy(new FileInputStream(tmp), out);
                    post(cb, null);
                } catch (Exception e) {
                    post(cb, String.valueOf(e));
                }
            }
        }, "docx-save").start();
    }

    /** 另存时建议的文件名。 */
    public static String suggestName(String docName) {
        String name = docName == null ? "document.docx" : docName;
        int dot = name.toLowerCase(Locale.ROOT).lastIndexOf(".docx");
        if (dot > 0) name = name.substring(0, dot);
        return name + "-编辑.docx";
    }

    private void post(final Callback cb, final String error) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                cb.onFinished(error);
            }
        });
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        try {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            try {
                out.close();
            } catch (Exception ignored) {
            }
        }
    }
}
