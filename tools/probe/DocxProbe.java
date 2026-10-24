package com.sslongxxpdf.viewer.probe;

import com.sslongxxpdf.viewer.DocxLoader;
import com.sslongxxpdf.viewer.DocxModel;

import java.io.File;
import java.util.List;

/**
 * docx 解析探针（headless，不需要 Context / 安装 / 权限）：
 * 解析 .docx 并把中间模型打印出来，用于验证 OOXML 解析层。
 */
public final class DocxProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: DocxProbe <file.docx>");
            return;
        }
        File f = new File(args[0]);
        say("DOCX=" + f.getAbsolutePath() + " size=" + f.length());

        long t0 = System.currentTimeMillis();
        DocxModel m = DocxLoader.load(f);
        long t1 = System.currentTimeMillis();

        say("PARSE_MS=" + (t1 - t0));
        say("PAGE=" + m.pageW + "x" + m.pageH + "tw  margins L/R/T/B="
                + m.marginL + "/" + m.marginR + "/" + m.marginT + "/" + m.marginB);
        say("DEFAULT_SIZE_HALFPT=" + m.defaultSizeHalfPt + " DEFAULT_COLOR="
                + Integer.toHexString(m.defaultColor));
        say("STYLES=" + m.styles.keySet());
        for (String id : m.styles.keySet()) {
            DocxModel.Style s = m.styles.get(id);
            say("  style " + id + " bold=" + s.bold + " size=" + s.sizeHalfPt
                    + " color=" + (s.color == -1 ? "-" : Integer.toHexString(s.color))
                    + " outline=" + s.outline + " before=" + s.beforeTw + " after=" + s.afterTw
                    + " align=" + s.align);
        }
        say("NUM_IDS=" + m.numLevels.keySet());
        for (Integer id : m.numLevels.keySet()) {
            List<DocxModel.NumLevel> lv = m.numLevels.get(id);
            for (int i = 0; i < lv.size(); i++) {
                DocxModel.NumLevel l = lv.get(i);
                say("  num " + id + " lvl " + i + " fmt=" + l.numFmt + " text=" + l.lvlText
                        + " start=" + l.start + " ind=" + l.indentLeftTw + " hang=" + l.hangingTw);
            }
        }
        say("TOP_BLOCKS=" + m.blocks.size());
        dump(m.blocks, 1);
        say("DOCX_PROBE_RESULT=OK");
    }

    private static void dump(List<DocxModel.Block> blocks, int depth) {
        String ind = repeat("  ", depth);
        if (blocks == null) return;
        for (DocxModel.Block b : blocks) {
            if (b instanceof DocxModel.Para) {
                DocxModel.Para p = (DocxModel.Para) b;
                say(ind + "P align=" + p.align + " style=" + p.styleId + " outline=" + p.outline
                        + " before=" + p.beforeTw + " after=" + p.afterTw
                        + " indL=" + p.indentLeftTw + " first=" + p.firstLineTw
                        + " marker=" + p.marker + " runs=" + p.runs.size());
                for (DocxModel.Run r : p.runs) {
                    String desc = r.image != null
                            ? "[IMAGE " + r.image.length + "B " + r.imgWEmu + "x" + r.imgHEmu + "emu]"
                            : "\"" + shorten(r.text) + "\"";
                    say(ind + "   run " + desc
                            + (r.bold ? " B" : "") + (r.italic ? " I" : "")
                            + (r.underline ? " U" : "") + (r.strike ? " S" : "")
                            + (r.sizeHalfPt > 0 ? " sz=" + r.sizeHalfPt : "")
                            + (r.color != -1 ? " color=" + Integer.toHexString(r.color) : "")
                            + (r.highlight != -1 ? " hl=" + Integer.toHexString(r.highlight) : "")
                            + (r.lineBreak ? " BR" : ""));
                }
            } else if (b instanceof DocxModel.Table) {
                DocxModel.Table t = (DocxModel.Table) b;
                say(ind + "TABLE rows=" + t.rows.size() + " grid=" + t.gridTw
                        + " borders=" + t.borders + " color=" + Integer.toHexString(t.borderColor));
                for (DocxModel.Row row : t.rows) {
                    say(ind + "  ROW header=" + row.header + " cells=" + row.cells.size());
                    for (DocxModel.Cell c : row.cells) {
                        say(ind + "    CELL w=" + c.wTw + " span=" + c.colSpan
                                + " shade=" + (c.shade == -1 ? "-" : Integer.toHexString(c.shade))
                                + " blocks=" + c.blocks.size());
                        dump(c.blocks, depth + 3);
                    }
                }
            }
        }
    }

    private static String shorten(String s) {
        if (s == null) return "null";
        String t = s.replace("\n", "\\n");
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }
}
