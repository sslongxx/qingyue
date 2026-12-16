package com.QingYue.viewer;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * docx（OOXML）解析器：把 word/document.xml 等部件解析成 {@link DocxModel}。
 *
 * 只依赖框架自带的 `android.util.Xml`（XmlPullParser）与 `java.util.zip`，
 * 不引入任何第三方库。整个解析过程不需要 Context，因此可以在
 * app_process 探针里 headless 运行与验证。
 */
public final class DocxLoader {

    private static final String NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    private static final String PART_DOC = "word/document.xml";
    private static final String PART_STYLES = "word/styles.xml";
    private static final String PART_NUMBERING = "word/numbering.xml";
    private static final String PART_RELS = "word/_rels/document.xml.rels";

    // 段落属性是否显式出现（用于决定要不要套用样式默认值）
    private static final int F_ALIGN = 1;
    private static final int F_BEFORE = 2;
    private static final int F_AFTER = 4;
    private static final int F_INDENT = 8;

    /** XML 递归下探的上限（drawing / 组合嵌套）。正常文档远小于这个数。 */
    private static final int MAX_XML_DEPTH = 64;

    private interface Child {
        void on(XmlPullParser p, String name) throws Exception;
    }

    /** 解析上下文。 */
    private static final class Ctx {
        DocxModel m;
        ZipFile zip;
        Map<String, String> rels = new HashMap<>();
        Map<String, Integer> counters = new HashMap<>();
    }

    private DocxLoader() {
    }

    public static DocxModel load(File file) throws IOException {
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            Ctx ctx = new Ctx();
            ctx.m = new DocxModel();
            ctx.zip = zip;

            InputStream in = open(zip, PART_STYLES);
            if (in != null) {
                try {
                    readStyles(ctx.m, in);
                } finally {
                    in.close();
                }
            }
            in = open(zip, PART_NUMBERING);
            if (in != null) {
                try {
                    readNumbering(ctx.m, in);
                } finally {
                    in.close();
                }
            }
            in = open(zip, PART_RELS);
            if (in != null) {
                try {
                    readRels(ctx.rels, in);
                } finally {
                    in.close();
                }
            }
            in = open(zip, PART_DOC);
            if (in == null) {
                throw new IOException("缺少 word/document.xml（不是有效的 docx）");
            }
            try {
                readDocument(ctx, in);
            } finally {
                in.close();
            }
            return ctx.m;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("解析 docx 失败: " + e, e);
        } finally {
            if (zip != null) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- 基础工具

    private static XmlPullParser newParser(InputStream in) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        // 编码交给解析器自己判断（BOM + <?xml encoding=?>），不要硬编码 UTF-8。
        // v2.8.4 修的 bug：以前这里写死 "UTF-8"，覆盖掉 XML 声明，凡是声明成
        // GBK / UTF-16 的 docx（部分 WPS、第三方导出工具会这么存）整篇中文都是乱码。
        // EpubLoader / PptxLoader 一直是传 null，只有这里漏了。
        p.setInput(in, null);
        return p;
    }

    private static InputStream open(ZipFile zip, String name) throws IOException {
        ZipEntry e = ZipPaths.find(zip, name);
        return e == null ? null : zip.getInputStream(e);
    }

    private static boolean isW(XmlPullParser p, String name) {
        return NS_W.equals(p.getNamespace()) && name.equals(p.getName());
    }

    /** 忽略前缀，按局部名取属性（OOXML 里属性前缀随文档而变，按局部名最稳）。 */
    private static String attr(XmlPullParser p, String local) {
        String v = p.getAttributeValue(null, local);
        if (v != null) return v;
        for (int i = 0; i < p.getAttributeCount(); i++) {
            if (local.equals(p.getAttributeName(i))) return p.getAttributeValue(i);
        }
        return null;
    }

    private static String attrNs(XmlPullParser p, String ns, String local) {
        String v = p.getAttributeValue(ns, local);
        return v != null ? v : attr(p, local);
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static void skip(XmlPullParser p) throws Exception {
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.END_TAG) depth--;
            else if (ev == XmlPullParser.START_TAG) depth++;
            else if (ev == XmlPullParser.END_DOCUMENT) return;
        }
    }

    /** 遍历当前元素的子元素；返回时游标停在该元素的 END_TAG。处理者必须消费自己的子树。 */
    private static void walk(XmlPullParser p, Child h) throws Exception {
        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_TAG) return;
            if (ev == XmlPullParser.END_DOCUMENT) return;
            if (ev == XmlPullParser.START_TAG) h.on(p, p.getName());
        }
    }

    /** 读取只有 w:val 属性的简单元素。 */
    private static String val(XmlPullParser p) throws Exception {
        String v = attr(p, "val");
        skip(p);
        return v;
    }

    private static String readText(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.END_TAG) {
                depth--;
            } else if (ev == XmlPullParser.START_TAG) {
                depth++;
            } else if (ev == XmlPullParser.TEXT || ev == XmlPullParser.CDSECT
                    || ev == XmlPullParser.ENTITY_REF) {
                String t = p.getText();
                if (t != null) sb.append(t);
            } else if (ev == XmlPullParser.END_DOCUMENT) {
                break;
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- styles.xml

    private static void readStyles(DocxModel m, InputStream in) throws Exception {
        XmlPullParser p = newParser(in);
        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) break;
            if (ev != XmlPullParser.START_TAG) continue;
            if (isW(p, "docDefaults")) {
                walk(p, (pp, name) -> {
                    if ("rPrDefault".equals(name)) {
                        walk(pp, (p3, n3) -> {
                            if ("rPr".equals(n3)) {
                                DocxModel.Run r = new DocxModel.Run();
                                readRunProps(p3, r);
                                if (r.sizeHalfPt > 0) m.defaultSizeHalfPt = r.sizeHalfPt;
                                if (r.color != -1) m.defaultColor = r.color;
                                if (r.font != null) m.defaultFont = r.font;
                            } else skip(p3);
                        });
                    } else if ("pPrDefault".equals(name)) {
                        skip(pp);
                    } else {
                        skip(pp);
                    }
                });
            } else if (isW(p, "style")) {
                String id = attr(p, "styleId");
                String type = attr(p, "type");
                DocxModel.Style s = new DocxModel.Style();
                s.id = id;
                DocxModel.Run sr = new DocxModel.Run();
                DocxModel.Para sp = new DocxModel.Para();
                walk(p, (pp, name) -> {
                    if ("basedOn".equals(name)) {
                        s.basedOn = val(pp);
                    } else if ("rPr".equals(name)) {
                        readRunProps(pp, sr);
                    } else if ("pPr".equals(name)) {
                        readParaProps(pp, sp, null, new int[1]);
                    } else {
                        skip(pp);
                    }
                });
                s.bold = sr.bold;
                s.italic = sr.italic;
                s.underline = sr.underline;
                s.sizeHalfPt = sr.sizeHalfPt;
                s.color = sr.color;
                s.outline = sp.outline;
                s.beforeTw = sp.beforeTw;
                s.afterTw = sp.afterTw;
                s.align = sp.align;
                if (id != null && (type == null || "paragraph".equals(type) || "character".equals(type))) {
                    m.styles.put(id, s);
                }
            }
        }
        // 解析 basedOn 链，合并成最终样式
        for (String id : new ArrayList<>(m.styles.keySet())) {
            m.styles.put(id, resolveStyle(m, id));
        }
    }

    private static DocxModel.Style resolveStyle(DocxModel m, String id) {
        DocxModel.Style s = m.styles.get(id);
        if (s == null || s.basedOn == null) return s;
        List<DocxModel.Style> chain = new ArrayList<>();
        DocxModel.Style cur = s;
        int guard = 0;
        while (cur != null && guard++ < 12) {
            chain.add(0, cur);
            cur = cur.basedOn == null ? null : (m.styles.get(cur.basedOn) == cur ? null : m.styles.get(cur.basedOn));
        }
        DocxModel.Style out = new DocxModel.Style();
        out.id = s.id;
        for (DocxModel.Style st : chain) {
            if (st.bold) out.bold = true;
            if (st.italic) out.italic = true;
            if (st.underline) out.underline = true;
            if (st.sizeHalfPt > 0) out.sizeHalfPt = st.sizeHalfPt;
            if (st.color != -1) out.color = st.color;
            if (st.outline >= 0) out.outline = st.outline;
            if (st.beforeTw >= 0) out.beforeTw = st.beforeTw;
            if (st.afterTw >= 0) out.afterTw = st.afterTw;
            if (st.align >= 0) out.align = st.align;
        }
        return out;
    }

    // ---------------------------------------------------------------- numbering.xml

    private static void readNumbering(DocxModel m, InputStream in) throws Exception {
        XmlPullParser p = newParser(in);
        Map<Integer, List<DocxModel.NumLevel>> abstracts = new HashMap<>();
        Map<Integer, Integer> num2abs = new HashMap<>();

        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) break;
            if (ev != XmlPullParser.START_TAG) continue;
            if (isW(p, "abstractNum")) {
                final int absId = parseInt(attr(p, "abstractNumId"), -1);
                final List<DocxModel.NumLevel> levels = new ArrayList<>();
                walk(p, (pp, name) -> {
                    if ("lvl".equals(name)) {
                        final DocxModel.NumLevel lv = new DocxModel.NumLevel();
                        final int ilvl = parseInt(attr(pp, "ilvl"), 0);
                        walk(pp, (p3, n3) -> {
                            if ("start".equals(n3)) lv.start = parseInt(val(p3), 1);
                            else if ("numFmt".equals(n3)) lv.numFmt = DocxModel.parseNumFmt(val(p3));
                            else if ("lvlText".equals(n3)) lv.lvlText = val(p3);
                            else if ("pPr".equals(n3)) {
                                walk(p3, (p4, n4) -> {
                                    if ("ind".equals(n4)) {
                                        lv.indentLeftTw = parseInt(attr(p4, "left"),
                                                parseInt(attr(p4, "start"), lv.indentLeftTw));
                                        int hanging = parseInt(attr(p4, "hanging"), -1);
                                        if (hanging > 0) lv.hangingTw = hanging;
                                        skip(p4);
                                    } else skip(p4);
                                });
                            } else skip(p3);
                        });
                        while (levels.size() <= ilvl) levels.add(new DocxModel.NumLevel());
                        levels.set(ilvl, lv);
                    } else {
                        skip(pp);
                    }
                });
                if (absId >= 0) abstracts.put(absId, levels);
            } else if (isW(p, "num")) {
                final int numId = parseInt(attr(p, "numId"), -1);
                final int[] abs = {-1};
                walk(p, (pp, name) -> {
                    if ("abstractNumId".equals(name)) abs[0] = parseInt(val(pp), -1);
                    else skip(pp);
                });
                if (numId >= 0) num2abs.put(numId, abs[0]);
            }
        }
        for (Map.Entry<Integer, Integer> e : num2abs.entrySet()) {
            List<DocxModel.NumLevel> lv = abstracts.get(e.getValue());
            if (lv != null) m.numLevels.put(e.getKey(), lv);
        }
    }

    // ---------------------------------------------------------------- rels

    private static void readRels(Map<String, String> out, InputStream in) throws Exception {
        XmlPullParser p = newParser(in);
        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) break;
            if (ev != XmlPullParser.START_TAG) continue;
            if ("Relationship".equals(p.getName())) {
                String id = p.getAttributeValue(null, "Id");
                String target = p.getAttributeValue(null, "Target");
                String mode = p.getAttributeValue(null, "TargetMode");
                if (id != null && target != null && !"External".equalsIgnoreCase(mode)) {
                    out.put(id, target);
                }
            }
        }
    }

    // ---------------------------------------------------------------- document.xml

    private static void readDocument(Ctx ctx, InputStream in) throws Exception {
        XmlPullParser p = newParser(in);
        // 找到 w:body
        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) return;
            if (ev == XmlPullParser.START_TAG && isW(p, "body")) break;
        }
        parseBlocks(ctx, p, ctx.m.blocks);
    }

    private static void parseBlocks(Ctx ctx, XmlPullParser p, List<DocxModel.Block> out) throws Exception {
        walk(p, (pp, name) -> {
            if ("p".equals(name)) {
                out.add(parsePara(ctx, pp));
            } else if ("tbl".equals(name)) {
                out.add(parseTable(ctx, pp));
            } else if ("sectPr".equals(name)) {
                readSectPr(ctx.m, pp);
            } else {
                skip(pp);
            }
        });
    }

    private static void readSectPr(DocxModel m, XmlPullParser p) throws Exception {
        walk(p, (pp, name) -> {
            if ("pgSz".equals(name)) {
                m.pageW = parseInt(attr(pp, "w"), m.pageW);
                m.pageH = parseInt(attr(pp, "h"), m.pageH);
                skip(pp);
            } else if ("pgMar".equals(name)) {
                m.marginL = parseInt(attr(pp, "left"), m.marginL);
                m.marginR = parseInt(attr(pp, "right"), m.marginR);
                m.marginT = parseInt(attr(pp, "top"), m.marginT);
                m.marginB = parseInt(attr(pp, "bottom"), m.marginB);
                skip(pp);
            } else {
                skip(pp);
            }
        });
    }

    private static DocxModel.Para parsePara(Ctx ctx, XmlPullParser p) throws Exception {
        final DocxModel.Para para = new DocxModel.Para();
        final DocxModel.Run pprRun = new DocxModel.Run();
        final int[] flags = new int[1];

        walk(p, (pp, name) -> {
            if ("pPr".equals(name)) {
                readParaProps(pp, para, pprRun, flags);
            } else if ("r".equals(name)) {
                DocxModel.Run r = parseRun(ctx, pp);
                if (r != null) para.runs.add(r);
            } else if ("hyperlink".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("r".equals(n3)) {
                        DocxModel.Run r = parseRun(ctx, p3);
                        if (r != null) para.runs.add(r);
                    } else {
                        skip(p3);
                    }
                });
            } else {
                skip(pp);
            }
        });

        // 套用段落样式（样式先生效，pPr 已显式给出的更优先）
        DocxModel.Run base = new DocxModel.Run();
        if (para.styleId != null) {
            DocxModel.Style st = ctx.m.styles.get(para.styleId);
            if (st != null) {
                if ((flags[0] & F_ALIGN) == 0 && st.align >= 0) para.align = st.align;
                if ((flags[0] & F_BEFORE) == 0 && st.beforeTw >= 0) para.beforeTw = st.beforeTw;
                if ((flags[0] & F_AFTER) == 0 && st.afterTw >= 0) para.afterTw = st.afterTw;
                if (st.outline >= 0) para.outline = st.outline;
                DocxModel.Run sr = new DocxModel.Run();
                sr.bold = st.bold;
                sr.italic = st.italic;
                sr.underline = st.underline;
                sr.sizeHalfPt = st.sizeHalfPt;
                sr.color = st.color;
                mergeRun(base, sr);
            }
        }
        mergeRun(base, pprRun);

        // 列表标记
        if (para.numId >= 0) {
            List<DocxModel.NumLevel> levels = ctx.m.numLevels.get(para.numId);
            DocxModel.NumLevel lv = (levels != null && para.ilvl < levels.size()) ? levels.get(para.ilvl) : null;
            if (lv != null) {
                para.marker = nextMarker(ctx, para.numId, para.ilvl, lv);
                if ((flags[0] & F_INDENT) == 0) {
                    para.indentLeftTw = lv.indentLeftTw;
                    para.firstLineTw = -Math.max(0, lv.hangingTw);
                }
            }
        }

        for (DocxModel.Run r : para.runs) mergeRun(r, base);
        return para;
    }

    private static String nextMarker(Ctx ctx, int numId, int ilvl, DocxModel.NumLevel lv) {
        String key = numId + ":" + ilvl;
        Integer cur = ctx.counters.get(key);
        int idx = (cur == null) ? lv.start : cur + 1;
        ctx.counters.put(key, idx);
        // 更深的级别重新计数（Word 的行为：父级进一格，子级回到起始值）
        Iterator<Map.Entry<String, Integer>> it = ctx.counters.entrySet().iterator();
        while (it.hasNext()) {
            String k = it.next().getKey();
            if (k.startsWith(numId + ":") && !k.equals(key)) {
                int l = parseInt(k.substring(k.indexOf(':') + 1), 0);
                if (l > ilvl) it.remove();
            }
        }
        // 取各级当前值，交给 marker 填 %1..%9：多级列表的 "1.3." 靠这个才对
        int[] values = new int[ilvl + 1];
        for (int i = 0; i <= ilvl; i++) {
            Integer v = ctx.counters.get(numId + ":" + i);
            values[i] = v == null ? 0 : v;
        }
        return DocxModel.marker(lv.numFmt, idx, lv.lvlText,
                ctx.m.numLevels.get(numId), values);
    }

    private static void readParaProps(XmlPullParser p, final DocxModel.Para para,
                                      final DocxModel.Run pprRun, final int[] flags) throws Exception {
        walk(p, (pp, name) -> {
            if ("pStyle".equals(name)) {
                para.styleId = val(pp);
            } else if ("numPr".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("ilvl".equals(n3)) para.ilvl = parseInt(val(p3), 0);
                    else if ("numId".equals(n3)) para.numId = parseInt(val(p3), -1);
                    else skip(p3);
                });
            } else if ("jc".equals(name)) {
                int a = DocxModel.parseAlign(val(pp));
                if (a >= 0) {
                    para.align = a;
                    if (flags != null) flags[0] |= F_ALIGN;
                }
            } else if ("outlineLvl".equals(name)) {
                para.outline = parseInt(val(pp), para.outline);
            } else if ("pageBreakBefore".equals(name)) {
                String v = val(pp);
                para.pageBreakBefore = v == null || "1".equals(v) || "true".equalsIgnoreCase(v);
            } else if ("ind".equals(name)) {
                para.indentLeftTw = parseInt(attr(pp, "left"), parseInt(attr(pp, "start"), para.indentLeftTw));
                para.indentRightTw = parseInt(attr(pp, "right"), parseInt(attr(pp, "end"), para.indentRightTw));
                int fl = parseInt(attr(pp, "firstLine"), Integer.MIN_VALUE);
                if (fl != Integer.MIN_VALUE) para.firstLineTw = fl;
                int hg = parseInt(attr(pp, "hanging"), Integer.MIN_VALUE);
                if (hg != Integer.MIN_VALUE) para.firstLineTw = -hg;
                if (flags != null) flags[0] |= F_INDENT;
                skip(pp);
            } else if ("spacing".equals(name)) {
                int before = parseInt(attr(pp, "before"), Integer.MIN_VALUE);
                if (before != Integer.MIN_VALUE) {
                    para.beforeTw = before;
                    if (flags != null) flags[0] |= F_BEFORE;
                }
                int after = parseInt(attr(pp, "after"), Integer.MIN_VALUE);
                if (after != Integer.MIN_VALUE) {
                    para.afterTw = after;
                    if (flags != null) flags[0] |= F_AFTER;
                }
                para.lineTw = parseInt(attr(pp, "line"), para.lineTw);
                String rule = attr(pp, "lineRule");
                para.lineAuto = rule == null || "auto".equals(rule);
                skip(pp);
            } else if ("rPr".equals(name)) {
                if (pprRun != null) readRunProps(pp, pprRun);
                else skip(pp);
            } else {
                skip(pp);
            }
        });
    }

    private static DocxModel.Run parseRun(Ctx ctx, XmlPullParser p) throws Exception {
        final DocxModel.Run run = new DocxModel.Run();
        final boolean[] hasContent = {false};
        walk(p, (pp, name) -> {
            if ("rPr".equals(name)) {
                readRunProps(pp, run);
            } else if ("t".equals(name)) {
                String t = readText(pp);
                if (run.text == null) run.text = t;
                else run.text += t;
                hasContent[0] = true;
            } else if ("tab".equals(name)) {
                run.text = (run.text == null ? "" : run.text) + "    ";
                hasContent[0] = true;
                skip(pp);
            } else if ("br".equals(name) || "cr".equals(name)) {
                run.lineBreak = true;
                hasContent[0] = true;
                skip(pp);
            } else if ("noBreakHyphen".equals(name)) {
                run.text = (run.text == null ? "" : run.text) + "-";
                hasContent[0] = true;
                skip(pp);
            } else if ("drawing".equals(name)) {
                DocxModel.Run img = parseDrawing(ctx, pp);
                if (img != null) {
                    run.image = img.image;
                    run.imgWEmu = img.imgWEmu;
                    run.imgHEmu = img.imgHEmu;
                    hasContent[0] = true;
                }
            } else if ("pict".equals(name)) {
                skip(pp);   // VML 旧式图形：MVP 不处理
            } else {
                skip(pp);
            }
        });
        if (!hasContent[0] && run.image == null) return null;
        return run;
    }

    private static void readRunProps(XmlPullParser p, final DocxModel.Run r) throws Exception {
        walk(p, (pp, name) -> {
            if ("b".equals(name)) {
                String v = val(pp);
                r.bold = v == null || "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
            } else if ("i".equals(name)) {
                String v = val(pp);
                r.italic = v == null || "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
            } else if ("u".equals(name)) {
                String v = val(pp);
                r.underline = v == null || !"none".equalsIgnoreCase(v);
            } else if ("strike".equals(name) || "dstrike".equals(name)) {
                String v = val(pp);
                r.strike = v == null || "1".equals(v) || "true".equalsIgnoreCase(v);
            } else if ("sz".equals(name)) {
                int v = parseInt(val(pp), -1);
                if (v > 0) r.sizeHalfPt = v;
            } else if ("color".equals(name)) {
                String v = val(pp);
                int c = DocxModel.parseColor(v);
                if (c != -1) r.color = c;
            } else if ("highlight".equals(name)) {
                String v = val(pp);
                int c = DocxModel.parseHighlight(v);
                if (c != -1) r.highlight = c;
            } else if ("rFonts".equals(name)) {
                String f = attr(pp, "eastAsia");
                if (f == null) f = attr(pp, "ascii");
                if (f == null) f = attr(pp, "hAnsi");
                if (f != null) r.font = f;
                skip(pp);
            } else {
                skip(pp);
            }
        });
    }

    private static DocxModel.Run parseDrawing(Ctx ctx, XmlPullParser p) throws Exception {
        final String[] embed = new String[1];
        final int[] ext = new int[2];
        findDrawingBits(p, embed, ext);
        if (embed[0] == null) return null;
        String target = ctx.rels.get(embed[0]);
        if (target == null) return null;
        if (target.startsWith("/")) target = target.substring(1);
        else target = "word/" + target;
        target = normalize(target);
        byte[] data = readEntry(ctx.zip, target);
        if (data == null) return null;
        DocxModel.Run r = new DocxModel.Run();
        r.image = data;
        r.imgWEmu = ext[0] > 0 ? ext[0] : 914400;
        r.imgHEmu = ext[1] > 0 ? ext[1] : 914400;
        return r;
    }

    /**
     * 递归下探整个 drawing 子树找 wp:extent 与 a:blip（它们藏在 inline/anchor 里面）。
     *
     * <p>递归深度设上限：正常 docx 的 drawing 嵌套不到 20 层，但畸形/恶意文件可以写出
     * 上万层，StackOverflowError 是 {@link Error} 而不是 {@code Exception}，
     * {@link #load} 的 {@code catch (Exception)} 接不住，整个进程会直接崩。
     * 「坏文件给提示、不崩」是这个产品的底线，所以宁可放弃这张图。</p>
     */
    private static void findDrawingBits(XmlPullParser p, final String[] embed, final int[] ext)
            throws Exception {
        findDrawingBits(p, embed, ext, 0);
    }

    private static void findDrawingBits(XmlPullParser p, final String[] embed, final int[] ext,
                                        final int nest) throws Exception {
        if (nest > MAX_XML_DEPTH) {
            skip(p);
            return;
        }
        walk(p, (pp, name) -> {
            if ("extent".equals(name)) {
                ext[0] = parseInt(attr(pp, "cx"), 0);
                ext[1] = parseInt(attr(pp, "cy"), 0);
                skip(pp);
            } else if ("blip".equals(name)) {
                String e = attrNs(pp, NS_R, "embed");
                if (e == null) e = attr(pp, "embed");
                if (e != null) embed[0] = e;
                skip(pp);
            } else {
                findDrawingBits(pp, embed, ext, nest + 1);
            }
        });
    }

    private static String normalize(String path) {
        String[] parts = path.split("/");
        List<String> out = new ArrayList<>();
        for (String s : parts) {
            if (s.isEmpty() || ".".equals(s)) continue;
            if ("..".equals(s)) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
            } else {
                out.add(s);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    private static byte[] readEntry(ZipFile zip, String path) throws IOException {
        // 关系文件里的 Target 是 URL，图片名可能是 "image%201.png"
        return ZipPaths.readBytes(zip, path, ZipPaths.MAX_IMAGE_BYTES);
    }

    private static DocxModel.Table parseTable(Ctx ctx, XmlPullParser p) throws Exception {
        final DocxModel.Table t = new DocxModel.Table();
        walk(p, (pp, name) -> {
            if ("tblGrid".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("gridCol".equals(n3)) {
                        t.gridTw.add(parseInt(attr(p3, "w"), 0));
                        skip(p3);
                    } else {
                        skip(p3);
                    }
                });
            } else if ("tblPr".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("tblBorders".equals(n3)) {
                        final boolean[] any = {false};
                        walk(p3, (p4, n4) -> {
                            String v = attr(p4, "val");
                            if (v != null && !"none".equalsIgnoreCase(v) && !"nil".equalsIgnoreCase(v)) {
                                any[0] = true;
                                int c = DocxModel.parseColor(attr(p4, "color"));
                                if (c != -1) t.borderColor = c;
                            }
                            skip(p4);
                        });
                        t.borders = any[0];
                    } else {
                        skip(p3);
                    }
                });
            } else if ("tr".equals(name)) {
                t.rows.add(parseRow(ctx, pp, t));
            } else {
                skip(pp);
            }
        });
        return t;
    }

    private static DocxModel.Row parseRow(Ctx ctx, XmlPullParser p, final DocxModel.Table table) throws Exception {
        final DocxModel.Row row = new DocxModel.Row();
        walk(p, (pp, name) -> {
            if ("trPr".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("tblHeader".equals(n3)) {
                        String v = val(p3);
                        row.header = v == null || "1".equals(v) || "true".equalsIgnoreCase(v);
                    } else {
                        skip(p3);
                    }
                });
            } else if ("tc".equals(name)) {
                row.cells.add(parseCell(ctx, pp, table, row));
            } else {
                skip(pp);
            }
        });
        return row;
    }

    private static DocxModel.Cell parseCell(Ctx ctx, XmlPullParser p, DocxModel.Table table,
                                            DocxModel.Row row) throws Exception {
        final DocxModel.Cell c = new DocxModel.Cell();
        final List<DocxModel.Block> blocks = c.blocks;
        walk(p, (pp, name) -> {
            if ("tcPr".equals(name)) {
                walk(pp, (p3, n3) -> {
                    if ("tcW".equals(n3)) {
                        String type = attr(p3, "type");
                        if (type == null || "dxa".equals(type)) {
                            c.wTw = parseInt(attr(p3, "w"), c.wTw);
                        }
                        skip(p3);
                    } else if ("gridSpan".equals(n3)) {
                        c.colSpan = Math.max(1, parseInt(val(p3), 1));
                    } else if ("shd".equals(n3)) {
                        String fill = attr(p3, "fill");
                        if (fill != null && !"auto".equalsIgnoreCase(fill)) {
                            int col = DocxModel.parseColor(fill);
                            if (col != -1) c.shade = 0xFF000000 | (col & 0xFFFFFF);
                        }
                        skip(p3);
                    } else {
                        skip(p3);
                    }
                });
            } else if ("p".equals(name)) {
                blocks.add(parsePara(ctx, pp));
            } else if ("tbl".equals(name)) {
                blocks.add(parseTable(ctx, pp));
            } else {
                skip(pp);
            }
        });
        if (c.wTw <= 0) {
            int idx = row.cells.size();
            if (idx < table.gridTw.size()) c.wTw = table.gridTw.get(idx);
        }
        return c;
    }

    /** 把 src 里已设置的属性并入 dst（dst 已有值不被覆盖）。 */
    private static void mergeRun(DocxModel.Run dst, DocxModel.Run src) {
        if (src == null) return;
        if (!dst.bold && src.bold) dst.bold = true;
        if (!dst.italic && src.italic) dst.italic = true;
        if (!dst.underline && src.underline) dst.underline = true;
        if (!dst.strike && src.strike) dst.strike = true;
        if (dst.sizeHalfPt < 0 && src.sizeHalfPt > 0) dst.sizeHalfPt = src.sizeHalfPt;
        if (dst.color == -1 && src.color != -1) dst.color = src.color;
        if (dst.highlight == -1 && src.highlight != -1) dst.highlight = src.highlight;
        if (dst.font == null && src.font != null) dst.font = src.font;
    }
}
