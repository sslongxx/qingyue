package com.sslongxxpdf.viewer.probe;

import com.sslongxxpdf.viewer.DocxEditSession;
import com.sslongxxpdf.viewer.DocxLoader;
import com.sslongxxpdf.viewer.DocxModel;
import com.sslongxxpdf.viewer.DocxWriter;

import java.io.File;
import java.util.List;

/**
 * docx 编辑链路探针（headless）：打开 → 改文字 → 改对齐 → 插入段 → 删除段 →
 * 撤销/重做 → 写回新文件 → 回读校验。
 *
 * 这是 v1.3 里唯一可能"把文件写坏"的环节，必须自动验证。
 *
 * 用法： run_probe.sh ...DocxEditProbe <in.docx> <out.docx>
 */
public final class DocxEditProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: DocxEditProbe <in.docx> <out.docx>");
            return;
        }
        File src = new File(args[0]);
        File dst = new File(args[1]);
        if (dst.exists() && !dst.delete()) say("警告：无法删除旧输出");

        DocxModel model = DocxLoader.load(src);
        DocxEditSession s = new DocxEditSession(model);
        int n = s.paragraphCount();
        say("ORIG_PARAS=" + n);
        say("ORIG_P0=\"" + cut(s.originalText(0)) + "\"");

        // 1) 改文字
        s.setText(0, "【编辑探针】改过的第一段");
        // 2) 改对齐：挑一段原本左对齐、且有文字的段落；
        //    校验时按「内容」定位，避免插入/删除造成的索引位移干扰判断
        int alignIdx = -1;
        for (int i = 0; i < n; i++) {
            DocxModel.Para pp = s.originalPara(i);
            String t = s.originalText(i).trim();
            if (pp != null && pp.align == DocxModel.ALIGN_LEFT && t.length() > 0) {
                alignIdx = i;
                break;
            }
        }
        final String alignText = alignIdx >= 0 ? s.originalText(alignIdx).trim() : null;
        if (alignIdx >= 0) {
            s.setAlign(alignIdx, DocxModel.ALIGN_CENTER);
            say("ALIGN_PARA=" + alignIdx + " \"" + cut(alignText) + "\"");
        }
        // 3) 插入一段
        int id = s.insertAfter(0);
        s.setInsertText(id, "探针插入的新段落。");
        // 4) 删除一个顶层段落
        int delIdx = -1;
        for (int i = 2; i < n; i++) {
            if (s.isTopLevel(i)) {
                delIdx = i;
                break;
            }
        }
        if (delIdx > 0) {
            s.setDeleted(delIdx, true);
            say("DELETED_PARA=" + delIdx + " \"" + cut(s.originalText(delIdx)) + "\"");
        } else {
            say("DELETED_PARA=none");
        }
        say("DIRTY=" + s.isDirty());

        // 5) 撤销 / 重做自测
        int before = s.deletedCount();
        boolean u = s.undo();
        boolean r = s.redo();
        say("UNDO=" + u + " REDO=" + r + " deletedCount " + before + " -> " + s.deletedCount());

        // 6) 写回（内部含回读校验）
        long t0 = System.currentTimeMillis();
        String err = DocxWriter.write(src, dst, s);
        long cost = System.currentTimeMillis() - t0;
        if (err != null) {
            say("WRITE_ERROR=" + err);
            say("EDIT_PROBE_RESULT=FAIL");
            System.exit(1);
        }
        say("WRITE_MS=" + cost + " size=" + dst.length());

        // 7) 独立再回读一遍，核对改动确实在文件里
        DocxModel back = DocxLoader.load(dst);
        List<DocxModel.Para> flat = back.flattenParas();
        int expected = n - s.deletedCount() + s.insertCount();
        say("NEW_PARAS=" + flat.size() + " EXPECTED=" + expected);
        String p0 = back.flattenParas().get(0) == null ? "" : text(flat.get(0));
        say("NEW_P0=\"" + cut(p0) + "\"");
        boolean okText = p0.contains("编辑探针");
        boolean okInsert = textOf(flat).contains("探针插入的新段落");
        boolean okAlign = false;
        if (alignText != null) {
            for (DocxModel.Para p : flat) {
                if (text(p).trim().equals(alignText) && p.align == DocxModel.ALIGN_CENTER) {
                    okAlign = true;
                    break;
                }
            }
        }
        boolean okCount = flat.size() == expected;
        say("CHECK text=" + okText + " insert=" + okInsert + " align=" + okAlign + " count=" + okCount);

        boolean pass = okText && okInsert && okAlign && okCount;
        say("EDIT_PROBE_RESULT=" + (pass ? "OK" : "FAIL"));
        if (!pass) System.exit(1);
        System.exit(0);
    }

    private static String text(DocxModel.Para p) {
        StringBuilder sb = new StringBuilder();
        for (DocxModel.Run r : p.runs) {
            if (r.text != null) sb.append(r.text);
        }
        return sb.toString();
    }

    private static String textOf(List<DocxModel.Para> flat) {
        StringBuilder sb = new StringBuilder();
        for (DocxModel.Para p : flat) sb.append(text(p)).append('\n');
        return sb.toString();
    }

    private static String cut(String s) {
        if (s == null) return "";
        String t = s.replace("\n", "\\n");
        return t.length() > 40 ? t.substring(0, 40) + "…" : t;
    }
}
