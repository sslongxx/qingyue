package com.QingYue.viewer;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

/**
 * PPTX 极简解析：把每页的文字、图片、表格按顺序抽出来，转成 {@link DocxModel} 交给 DocxView 显示。
 *
 * 这是第一版（v1.10）的取舍：**不做版式**。PPT 是绝对定位的，要还原得做坐标/组合/主题/
 * 占位符继承，成本是 docx 的 1.5–2 倍。这一版只保证"能读到内容"：
 *   · 按幻灯片顺序输出，每页前面加一条"第 N 页 + 标题"；
 *   · 文本框里的段落、加粗/斜体/字号/颜色、项目符号保留；
 *   · 图片按原始尺寸比例插入（过大/过多会省略，避免 OOM）；
 *   · 表格拍平成文本行；
 *   · 图表、SmartArt、动画、备注页、母版/主题继承一律不做。
 *
 * 解析层纯 IO + XmlPullParser，可 headless 验证（tools/probe/PptxProbe）。
 */
public final class PptxLoader {

    private static final String NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    /** 单张图片超过这个像素数就省略（DocxView 会整张解码，低配机器受不了）。 */
    private static final long MAX_IMG_PIXELS = 2_500_000L;
    /** 单张图片原始字节上限。 */
    private static final int MAX_IMG_BYTES = 4 * 1024 * 1024;
    /** 整个 PPT 最多插这么多图。 */
    private static final int MAX_IMAGES = 40;
    /** 图片原始字节总量上限。 */
    private static final int MAX_IMG_TOTAL = 16 * 1024 * 1024;
    /** 组合（grpSp）嵌套上限：正常 PPT 不会超过 10 层，超了按畸形文件处理，避免递归打爆栈。 */
    private static final int MAX_GROUP_DEPTH = 32;

    private PptxLoader() {
    }

    public static DocxModel load(File file) throws Exception {
        ZipFile zip = new ZipFile(file);
        try {
            Ctx ctx = new Ctx(zip);
            DocxModel m = new DocxModel();
            m.pageW = 11906;          // A4 宽；DocxView 只用它算字号换算
            m.pageH = 16838;
            m.marginL = 720;
            m.marginR = 720;
            m.marginT = 720;
            m.marginB = 720;
            m.defaultSizeHalfPt = 36; // 18pt

            List<String> slides = slidePaths(zip);
            if (slides.isEmpty()) throw new Exception("没有找到幻灯片（不是有效的 PPTX？）");

            int n = 0;
            for (String path : slides) {
                n++;
                Map<String, String> rels = parseRels(zip, dirOf(path) + "/_rels/"
                        + baseOf(path) + ".rels");
                List<DocxModel.Block> blocks = new ArrayList<>();
                String title = parseSlide(zip, path, rels, blocks, ctx);
                addSlideHeader(m, n, title);
                if (blocks.isEmpty()) {
                    addNote(m, "（这一页没有可显示的文字）");
                } else {
                    m.blocks.addAll(blocks);
                }
                // 页间留白
                DocxModel.Para gap = new DocxModel.Para();
                gap.afterTw = 240;
                m.blocks.add(gap);
            }
            if (ctx.imagesSkipped > 0) {
                addNote(m, "（有 " + ctx.imagesSkipped + " 张图片因过大或过多未显示）");
            }
            return m;
        } finally {
            try {
                zip.close();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 结构

    private static final class Ctx {
        final ZipFile zip;
        int images;
        int imageBytes;
        int imagesSkipped;

        Ctx(ZipFile z) {
            zip = z;
        }
    }

    private static List<String> slidePaths(ZipFile zip) throws Exception {
        LinkedHashMap<String, String> rels = parseRels(zip, "ppt/_rels/presentation.xml.rels");
        List<String> out = new ArrayList<>();
        InputStream in = open(zip, "ppt/presentation.xml");
        if (in == null) return out;
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setInput(in, null);
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "sldId".equals(p.getName())) {
                    String rid = p.getAttributeValue(NS_R, "id");
                    String target = rid == null ? null : rels.get(rid);
                    if (target != null) out.add(resolve("ppt", target));
                }
                ev = p.next();
            }
        } finally {
            close(in);
        }
        return out;
    }

    /** 解析 .rels，返回 id -> target（相对关系文件所在目录）。 */
    private static LinkedHashMap<String, String> parseRels(ZipFile zip, String path) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        InputStream in = null;
        try {
            in = open(zip, path);
            if (in == null) return map;
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setInput(in, null);
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "Relationship".equals(p.getName())) {
                    String id = p.getAttributeValue(null, "Id");
                    String target = p.getAttributeValue(null, "Target");
                    if (id != null && target != null) {
                        // target 相对于 rels 所在目录的上一级
                        String base = dirOf(path);
                        if (base.endsWith("_rels")) base = dirOf(base);
                        map.put(id, resolve(base, target));
                    }
                }
                ev = p.next();
            }
        } catch (Throwable ignored) {
        } finally {
            close(in);
        }
        return map;
    }

    // ------------------------------------------------------------ 单页

    /** @return 页面标题（没有就返回 ""） */
    private static String parseSlide(ZipFile zip, String path, Map<String, String> rels,
                                     List<DocxModel.Block> out, Ctx ctx) throws Exception {
        final String[] title = {""};
        InputStream in = open(zip, path);
        if (in == null) return "";
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setInput(in, null);
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "spTree".equals(p.getName())) {
                    parseTree(p, rels, out, ctx, title);
                    break;
                }
                ev = p.next();
            }
        } finally {
            close(in);
        }
        return title[0];
    }

    /** 遍历 spTree 里的形状；文档顺序即 z 序，这里直接按顺序读。 */
    private static void parseTree(XmlPullParser p, Map<String, String> rels,
                                  List<DocxModel.Block> out, Ctx ctx, String[] title)
            throws Exception {
        walkShapes(p, rels, out, ctx, title, 0);
    }

    /**
     * 遍历一个形状容器：{@code p:spTree} 与 {@code p:grpSp} 的子元素是同一套标签，
     * 所以共用这一份分发。
     *
     * <p><b>v2.8.4 修的 bug</b>：以前 {@code parseGroup} 在这个循环里找 {@code spTree}，
     * 但 {@code p:grpSp} 内部根本没有 {@code spTree}（直接就是 {@code sp} / {@code pic} /
     * {@code grpSp} / {@code graphicFrame}），于是每个子元素都落到 {@code depth++} 被整段跳过。
     * 结果是只要 PPT 里用过「组合」——把标题和副标题组合、把图标组合，都是极常见的操作——
     * 组里的文字、图片、表格就全都不显示，用户看到的是一页空白。</p>
     *
     * @param nest 组合嵌套层数；超过 {@link #MAX_GROUP_DEPTH} 直接跳过该组，
     *             防止畸形文件用几千层 grpSp 把递归栈打爆（StackOverflowError 是 Error，
     *             调用方的 catch (Exception) 接不住，会直接崩掉进程）
     */
    private static void walkShapes(XmlPullParser p, Map<String, String> rels,
                                   List<DocxModel.Block> out, Ctx ctx, String[] title, int nest)
            throws Exception {
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) return;   // 截断的 XML：别空转
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("sp".equals(name)) {
                    parseShape(p, rels, out, ctx, title);
                } else if ("pic".equals(name)) {
                    parsePicture(p, rels, out, ctx);
                } else if ("grpSp".equals(name)) {
                    if (nest >= MAX_GROUP_DEPTH) skipSubtree(p);
                    else walkShapes(p, rels, out, ctx, title, nest + 1);
                } else if ("graphicFrame".equals(name)) {
                    parseFrame(p, out);
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
    }

    /** 跳过当前元素整棵子树（游标进入时停在它自己的 START_TAG 上）。 */
    private static void skipSubtree(XmlPullParser p) throws Exception {
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) depth++;
            else if (ev == XmlPullParser.END_TAG) depth--;
            else if (ev == XmlPullParser.END_DOCUMENT) return;
        }
    }

    private static void parseShape(XmlPullParser p, Map<String, String> rels,
                                   List<DocxModel.Block> out, Ctx ctx, String[] title)
            throws Exception {
        String phType = null;
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("ph".equals(name)) {
                    phType = p.getAttributeValue(null, "type");
                    depth++;
                } else if ("txBody".equals(name)) {
                    // 占位符 type 的取值是 title / ctrTitle / subTitle / body / obj / dt …，
                    // 只有前两个算标题。以前用 contains("title") 判断，subTitle 靠大小写侥幸躲过，
                    // 换一个写成 "sub-title" 的模板就会把副标题当标题吃掉，这里改成精确匹配。
                    boolean isTitle = "title".equals(phType) || "ctrTitle".equals(phType);
                    List<DocxModel.Para> paras = parseTxBody(p);
                    for (DocxModel.Para para : paras) {
                        if (isTitle) {
                            // 标题已经进了页眉，正文里不再重复一遍
                            if (title[0].isEmpty() && para.hasText()) title[0] = plainText(para);
                        } else {
                            out.add(para);
                        }
                    }
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
    }

    private static void parsePicture(XmlPullParser p, Map<String, String> rels,
                                     List<DocxModel.Block> out, Ctx ctx) throws Exception {
        String embed = null;
        int cx = 0;
        int cy = 0;
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("blip".equals(name)) {
                    embed = p.getAttributeValue(NS_R, "embed");
                    depth++;
                } else if ("ext".equals(name)) {
                    try {
                        cx = (int) Long.parseLong(p.getAttributeValue(null, "cx"));
                        cy = (int) Long.parseLong(p.getAttributeValue(null, "cy"));
                    } catch (Exception ignored) {
                    }
                    depth++;
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        if (embed == null) return;
        String target = rels.get(embed);
        if (target == null) return;
        byte[] data = ZipPaths.readBytes(ctx.zip, target, ZipPaths.MAX_IMAGE_BYTES);
        if (data == null) return;
        long px = imagePixels(data);
        if (data.length > MAX_IMG_BYTES || px > MAX_IMG_PIXELS
                || ctx.images >= MAX_IMAGES || ctx.imageBytes + data.length > MAX_IMG_TOTAL) {
            ctx.imagesSkipped++;
            return;
        }
        ctx.images++;
        ctx.imageBytes += data.length;
        if (cx <= 0 || cy <= 0) {
            cx = 3 * 914400;
            cy = 2 * 914400;
        }
        DocxModel.Run run = new DocxModel.Run();
        run.image = data;
        run.imgWEmu = cx;
        run.imgHEmu = cy;
        DocxModel.Para para = new DocxModel.Para();
        para.align = DocxModel.ALIGN_CENTER;
        para.afterTw = 120;
        para.runs.add(run);
        out.add(para);
    }

    /** 表格：每行摊平成「单元格 1  |  单元格 2」一行（不还原表格线）。 */
    private static void parseFrame(XmlPullParser p, List<DocxModel.Block> out) throws Exception {
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("tr".equals(p.getName())) {
                    parseRow(p, out);
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
    }

    private static void parseRow(XmlPullParser p, List<DocxModel.Block> out) throws Exception {
        List<String> cells = new ArrayList<>();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("tc".equals(p.getName())) {
                    cells.add(parseCellText(p));
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        if (cells.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (String c : cells) {
            if (sb.length() > 0) sb.append("   |   ");
            sb.append(c);
        }
        if (sb.toString().trim().isEmpty()) return;
        DocxModel.Para para = new DocxModel.Para();
        para.beforeTw = 40;
        para.afterTw = 40;
        DocxModel.Run run = new DocxModel.Run();
        run.text = sb.toString();
        run.sizeHalfPt = 30;            // 15pt，比正文小一点
        para.runs.add(run);
        out.add(para);
    }

    private static String parseCellText(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("p".equals(p.getName()) && NS_A.equals(p.getNamespace())) {
                    String t = plainText(parseParagraph(p));
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(t);
                    }
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 文本

    private static List<DocxModel.Para> parseTxBody(XmlPullParser p) throws Exception {
        List<DocxModel.Para> out = new ArrayList<>();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("p".equals(p.getName()) && NS_A.equals(p.getNamespace())) {
                    out.add(parseParagraph(p));
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        return out;
    }

    private static DocxModel.Para parseParagraph(XmlPullParser p) throws Exception {
        DocxModel.Para para = new DocxModel.Para();
        para.beforeTw = 60;
        para.afterTw = 60;
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("pPr".equals(name) && NS_A.equals(p.getNamespace())) {
                    String algn = p.getAttributeValue(null, "algn");
                    String lvl = p.getAttributeValue(null, "lvl");
                    if ("ctr".equals(algn)) para.align = DocxModel.ALIGN_CENTER;
                    else if ("r".equals(algn)) para.align = DocxModel.ALIGN_RIGHT;
                    else if ("just".equals(algn)) para.align = DocxModel.ALIGN_JUSTIFY;
                    try {
                        int l = lvl == null ? 0 : Integer.parseInt(lvl);
                        para.indentLeftTw = 360 * Math.max(0, l);
                    } catch (Exception ignored) {
                    }
                    // 在 pPr 里找项目符号
                    int d2 = 1;
                    while (d2 > 0) {
                        int e2 = p.next();
                        if (e2 == XmlPullParser.START_TAG) {
                            if ("buChar".equals(p.getName())) {
                                String ch = p.getAttributeValue(null, "char");
                                para.marker = (ch == null || ch.isEmpty() ? "•" : ch) + " ";
                                d2++;
                            } else if ("buAutoNum".equals(p.getName())) {
                                para.marker = "• ";
                                d2++;
                            } else if ("buNone".equals(p.getName())) {
                                para.marker = null;
                                d2++;
                            } else {
                                d2++;
                            }
                        } else if (e2 == XmlPullParser.END_TAG) {
                            d2--;
                        }
                    }
                } else if ("r".equals(name) && NS_A.equals(p.getNamespace())) {
                    DocxModel.Run run = parseRun(p);
                    if (run.text != null && run.text.length() > 0) para.runs.add(run);
                } else if ("br".equals(name) && NS_A.equals(p.getNamespace())) {
                    DocxModel.Run run = new DocxModel.Run();
                    run.lineBreak = true;
                    para.runs.add(run);
                    depth++;
                } else if ("fld".equals(name) && NS_A.equals(p.getNamespace())) {
                    DocxModel.Run run = parseFld(p);
                    if (run.text != null && run.text.length() > 0) para.runs.add(run);
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        return para;
    }

    private static DocxModel.Run parseRun(XmlPullParser p) throws Exception {
        DocxModel.Run run = new DocxModel.Run();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                String name = p.getName();
                if ("rPr".equals(name) && NS_A.equals(p.getNamespace())) {
                    applyRunProps(p, run);
                } else if ("t".equals(name) && NS_A.equals(p.getNamespace())) {
                    String txt = p.nextText();
                    run.text = txt;
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        return run;
    }

    private static DocxModel.Run parseFld(XmlPullParser p) throws Exception {
        DocxModel.Run run = new DocxModel.Run();
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("rPr".equals(p.getName()) && NS_A.equals(p.getNamespace())) {
                    applyRunProps(p, run);
                } else if ("t".equals(p.getName()) && NS_A.equals(p.getNamespace())) {
                    run.text = p.nextText();
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
        return run;
    }

    /** rPr 的属性 + 里面的颜色；元素自身一并消费完。 */
    private static void applyRunProps(XmlPullParser p, DocxModel.Run run) throws Exception {
        String sz = p.getAttributeValue(null, "sz");
        String b = p.getAttributeValue(null, "b");
        String i = p.getAttributeValue(null, "i");
        String u = p.getAttributeValue(null, "u");
        if (sz != null) {
            try {
                run.sizeHalfPt = Math.max(2, Integer.parseInt(sz) / 50);   // 1/100 pt → half-pt
            } catch (Exception ignored) {
            }
        }
        if ("1".equals(b)) run.bold = true;
        if ("1".equals(i)) run.italic = true;
        if (u != null && !"none".equals(u)) run.underline = true;

        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) {
                if ("srgbClr".equals(p.getName())) {
                    run.color = DocxModel.parseColor(p.getAttributeValue(null, "val"));
                    depth++;
                } else if ("schemeClr".equals(p.getName())) {
                    run.color = schemeColor(p.getAttributeValue(null, "val"));
                    depth++;
                } else {
                    depth++;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                depth--;
            }
        }
    }

    // ------------------------------------------------------------ 工具

    private static void addSlideHeader(DocxModel m, int page, String title) {
        DocxModel.Para para = new DocxModel.Para();
        para.beforeTw = 320;
        para.afterTw = 100;
        DocxModel.Run tag = new DocxModel.Run();
        tag.text = "第 " + page + " 页";
        tag.color = 0xFF888888;
        tag.sizeHalfPt = 24;                 // 12pt
        para.runs.add(tag);
        if (title != null && !title.isEmpty()) {
            DocxModel.Run sep = new DocxModel.Run();
            sep.text = "  ";
            sep.sizeHalfPt = 24;
            sep.color = 0xFF888888;
            para.runs.add(sep);
            DocxModel.Run t = new DocxModel.Run();
            t.text = title;
            t.bold = true;
            t.sizeHalfPt = 40;               // 20pt
            para.runs.add(t);
        }
        m.blocks.add(para);
    }

    private static void addNote(DocxModel m, String text) {
        DocxModel.Para para = new DocxModel.Para();
        para.afterTw = 120;
        DocxModel.Run run = new DocxModel.Run();
        run.text = text;
        run.sizeHalfPt = 24;
        run.color = 0xFF999999;
        para.runs.add(run);
        m.blocks.add(para);
    }

    private static String plainText(DocxModel.Para para) {
        StringBuilder sb = new StringBuilder();
        for (DocxModel.Run r : para.runs) {
            if (r.text != null) sb.append(r.text);
        }
        return sb.toString().trim();
    }

    private static int schemeColor(String val) {
        if (val == null) return -1;
        switch (val) {
            case "tx1": case "dk1": return 0xFF000000;
            case "tx2": case "dk2": return 0xFF44546A;
            case "bg1": case "lt1": return 0xFFFFFFFF;
            case "bg2": case "lt2": return 0xFFE7E6E6;
            case "accent1": return 0xFF4472C4;
            case "accent2": return 0xFFED7D31;
            case "accent3": return 0xFFA5A5A5;
            case "accent4": return 0xFFFFC000;
            case "accent5": return 0xFF5B9BD5;
            case "accent6": return 0xFF70AD47;
            case "hlink": return 0xFF0563C1;
            case "folHlink": return 0xFF954F72;
            default: return -1;
        }
    }

    /** 从 PNG / JPEG 头里读像素尺寸；读不出来返回 0（当作不稳定内容，省略）。 */
    static long imagePixels(byte[] d) {
        try {
            if (d.length > 24 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') {
                // 高位先转 long 再移位：int 左移 24 位会被当成负数、再符号扩展成 long，
                // 宽度超过 2^31 时算出来是负的（超大图会绕过「过大就省略」的判断）
                long w = ((long) (d[16] & 0xFF) << 24) | ((d[17] & 0xFF) << 16)
                        | ((d[18] & 0xFF) << 8) | (d[19] & 0xFF);
                long h = ((long) (d[20] & 0xFF) << 24) | ((d[21] & 0xFF) << 16)
                        | ((d[22] & 0xFF) << 8) | (d[23] & 0xFF);
                return w * h;
            }
            if (d.length > 4 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8) {
                int i = 2;
                while (i + 9 < d.length) {
                    if ((d[i] & 0xFF) != 0xFF) {
                        i++;
                        continue;
                    }
                    int marker = d[i + 1] & 0xFF;
                    if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4
                            && marker != 0xC8 && marker != 0xCC) {
                        int h = ((d[i + 5] & 0xFF) << 8) | (d[i + 6] & 0xFF);
                        int w = ((d[i + 7] & 0xFF) << 8) | (d[i + 8] & 0xFF);
                        return (long) w * h;
                    }
                    int len = ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
                    if (len <= 0) break;
                    i += 2 + len;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static InputStream open(ZipFile zip, String path) throws Exception {
        return EpubLoader.openStream(zip, path);
    }

    private static void close(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    private static String baseOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }

    private static String resolve(String base, String target) {
        return EpubLoader.resolve(base, target);
    }
}
