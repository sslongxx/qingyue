package com.sslongxxpdf.viewer;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlSerializer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * docx 写回器。
 *
 * 策略是**外科手术式**而不是"重新生成整个文档"：
 *   · zip 里除 word/document.xml 之外的条目**原样复制**（页眉、脚注、图片、主题、样式全不动）；
 *   · document.xml 用流式解析 + 流式序列化**逐节点照抄**（保留原始前缀与属性），
 *     只在用户真正改过的那几段上做替换：改文字、改对齐、删除、插入。
 *   · 没被碰过的段落一个字节都不会变，因此"不认识的节点"（域、公式、文本框等）不会被丢掉。
 *
 * 写完后立刻用 {@link DocxLoader} 回读校验，失败就报错（配合"一律另存"策略，原文件始终安全）。
 */
public final class DocxWriter {

    private static final String NS_W =
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String PART_DOC = "word/document.xml";

    private DocxWriter() {
    }

    /** 生成新文件。返回 null 表示成功，否则返回错误描述。 */
    public static String write(File src, File dst, DocxEditSession session) {
        ZipFile zip = null;
        ZipOutputStream out = null;
        try {
            zip = new ZipFile(src);
            out = new ZipOutputStream(new FileOutputStream(dst));
            out.setLevel(6);

            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                if (PART_DOC.equals(e.getName())) continue;   // 下面单独写
                out.putNextEntry(new ZipEntry(e.getName()));
                copy(zip.getInputStream(e), out);
                out.closeEntry();
            }

            out.putNextEntry(new ZipEntry(PART_DOC));
            rewriteDocument(zip, out, session);
            out.closeEntry();

            out.finish();
            out.close();
            out = null;
            zip.close();
            zip = null;

            return verify(dst, session);
        } catch (Throwable t) {
            return "写入失败：" + t;
        } finally {
            closeQuietly(out);
            if (zip != null) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------ document.xml 重写

    private static void rewriteDocument(ZipFile zip, OutputStream os, DocxEditSession session)
            throws Exception {
        InputStream in = openEntry(zip, PART_DOC);
        if (in == null) throw new IOException("原文件缺少 " + PART_DOC);

        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(in, "UTF-8");

        XmlSerializer ser = Xml.newSerializer();
        ser.setOutput(os, "UTF-8");
        ser.startDocument("UTF-8", Boolean.TRUE);

        List<String> stack = new ArrayList<>();
        Tags tags = null;

        int paraIndex = 0;
        boolean edited = false;
        boolean inEditedPara = false;
        boolean deleted = false;
        boolean alignPending = false;
        boolean inPPr = false;
        boolean sawJc = false;
        boolean firstText = false;
        boolean swallow = false;
        int skipDepth = 0;

        while (true) {
            int ev = p.next();
            if (ev == XmlPullParser.END_DOCUMENT) break;

            if (skipDepth > 0) {   // 正在丢弃一个被删除的段落
                if (ev == XmlPullParser.START_TAG) skipDepth++;
                else if (ev == XmlPullParser.END_TAG) skipDepth--;
                continue;
            }

            switch (ev) {
                case XmlPullParser.START_TAG: {
                    if (tags == null) tags = Tags.detect(p);

                    String parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                    boolean isPara = tags.p.equals(p.getName());
                    boolean topLevel = isPara
                            && (tags.body.equals(parent) || tags.tc.equals(parent));

                    if (topLevel) {
                        edited = session != null && session.isEdited(paraIndex);
                        deleted = edited && session.isDeleted(paraIndex);
                        inEditedPara = edited && !deleted;
                        alignPending = edited && session.alignOf(paraIndex) != null
                                && !deleted;
                        if (deleted) {
                            stack.add(p.getName());
                            skipDepth = 1;      // 整段丢弃（序号照样消耗）
                            stack.remove(stack.size() - 1);
                            paraIndex++;
                            continue;
                        }
                    }

                    if (tags.body.equals(p.getName()) && session != null) {
                        // body 开始：先输出锚在文档开头的插入段
                        for (DocxEditSession.Insert ins : session.insertsAfter(-1)) {
                            emitParagraph(ser, tags, ins.text, ins.align);
                        }
                        ser.startTag(null, p.getName());
                        copyAttributes(p, ser);
                        stack.add(p.getName());
                        break;
                    }

                    // jc（对齐）：必须在写 startTag 之前决定属性，否则会出现重复属性
                    if (inPPr && alignPending && tags.jc.equals(p.getName())) {
                        ser.startTag(null, p.getName());
                        ser.attribute(null, "w:val", alignVal(session.alignOf(paraIndex)));
                        copyAttributesExcept(p, ser, "w:val");
                        sawJc = true;
                        stack.add(p.getName());
                        break;
                    }

                    // w:t（文字）：同理，xml:space 只在原元素没有时才补，避免重复属性
                    if (inEditedPara && tags.t.equals(p.getName())) {
                        ser.startTag(null, p.getName());
                        copyAttributes(p, ser);
                        if (!hasAttr(p, "xml:space")) {
                            ser.attribute(null, "xml:space", "preserve");
                        }
                        if (!firstText) {
                            firstText = true;
                            String text = session != null ? session.textOf(paraIndex) : null;
                            if (text != null && text.length() > 0) ser.text(text);
                        }
                        // 原文本丢弃；本段其余 run 的文本也清空（保留其格式与图片）
                        swallow = true;
                        stack.add(p.getName());
                        break;
                    }

                    // 原段落没有 pPr 时，补一个只带对齐的 pPr。
                    // 注意必须排除 w:p 自身，否则会插到 </w:p> 之后变成游离节点。
                    if (inEditedPara && alignPending && !tags.pPr.equals(p.getName())
                            && !tags.p.equals(p.getName())) {
                        ser.startTag(null, tags.pPr);
                        ser.startTag(null, tags.jc);
                        ser.attribute(null, "w:val", alignVal(session.alignOf(paraIndex)));
                        ser.endTag(null, tags.jc);
                        ser.endTag(null, tags.pPr);
                        alignPending = false;
                    }

                    ser.startTag(null, p.getName());
                    copyAttributes(p, ser);

                    if (inEditedPara && alignPending && tags.pPr.equals(p.getName())) {
                        inPPr = true;
                        sawJc = false;
                    }
                    stack.add(p.getName());
                    break;
                }

                case XmlPullParser.END_TAG: {
                    String name = p.getName();
                    if (inPPr && tags.pPr.equals(name)) {
                        if (alignPending && !sawJc) {
                            ser.startTag(null, tags.jc);
                            ser.attribute(null, "w:val", alignVal(session.alignOf(paraIndex)));
                            ser.endTag(null, tags.jc);
                        }
                        alignPending = false;
                        inPPr = false;
                    }
                    if (tags.t.equals(name)) {
                        swallow = false;
                    }
                    ser.endTag(null, name);
                    if (!stack.isEmpty()) stack.remove(stack.size() - 1);

                    if (tags.p.equals(name)) {
                        boolean wasTop = tags.body.equals(prevParent(stack, name));
                        if (edited || wasTop) {
                            // 该段之后要插入的新段落
                            if (session != null) {
                                List<DocxEditSession.Insert> ins =
                                        session.insertsAfter(paraIndex);
                                for (DocxEditSession.Insert i2 : ins) {
                                    emitParagraph(ser, tags, i2.text, i2.align);
                                }
                            }
                        }
                        if (wasTop) paraIndex++;
                        edited = false;
                        inEditedPara = false;
                        firstText = false;
                        alignPending = false;
                        inPPr = false;
                    }
                    break;
                }

                case XmlPullParser.TEXT:
                case XmlPullParser.IGNORABLE_WHITESPACE:
                case XmlPullParser.CDSECT: {
                    if (swallow) break;
                    String t = p.getText();
                    if (t != null && t.length() > 0) ser.text(t);
                    break;
                }

                case XmlPullParser.COMMENT:
                    ser.comment(p.getText());
                    break;

                case XmlPullParser.PROCESSING_INSTRUCTION:
                    ser.processingInstruction(p.getText());
                    break;

                case XmlPullParser.DOCDECL:
                    ser.docdecl(p.getText());
                    break;

                default:
                    break;
            }
        }

        ser.endDocument();
        in.close();
    }

    private static String prevParent(List<String> stack, String name) {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    // ------------------------------------------------------------ 新段落

    private static void emitParagraph(XmlSerializer ser, Tags tags, String text, Integer align)
            throws Exception {
        ser.startTag(null, tags.p);
        if (align != null) {
            ser.startTag(null, tags.pPr);
            ser.startTag(null, tags.jc);
            ser.attribute(null, "w:val", alignVal(align));
            ser.endTag(null, tags.jc);
            ser.endTag(null, tags.pPr);
        }
        ser.startTag(null, tags.r);
        ser.startTag(null, tags.t);
        ser.attribute(null, "xml:space", "preserve");
        if (text != null && text.length() > 0) ser.text(text);
        ser.endTag(null, tags.t);
        ser.endTag(null, tags.r);
        ser.endTag(null, tags.p);
    }

    private static String alignVal(Integer align) {
        if (align == null) return "left";
        switch (align) {
            case DocxModel.ALIGN_CENTER: return "center";
            case DocxModel.ALIGN_RIGHT: return "right";
            case DocxModel.ALIGN_JUSTIFY: return "both";
            default: return "left";
        }
    }

    // ------------------------------------------------------------ 工具

    /** 元素名前缀（不同文档前缀可能不同，从根元素的命名空间声明里探测）。 */
    private static final class Tags {
        String p, tc, body, t, pPr, jc, r;

        static Tags detect(XmlPullParser p) {
            String prefix = "w";
            for (int i = 0; i < p.getAttributeCount(); i++) {
                String n = p.getAttributeName(i);
                if (n != null && n.startsWith("xmlns:")
                        && NS_W.equals(p.getAttributeValue(i))) {
                    prefix = n.substring("xmlns:".length());
                    break;
                }
            }
            Tags t = new Tags();
            String q = prefix.isEmpty() ? "" : prefix + ":";
            t.p = q + "p";
            t.tc = q + "tc";
            t.body = q + "body";
            t.t = q + "t";
            t.pPr = q + "pPr";
            t.jc = q + "jc";
            t.r = q + "r";
            return t;
        }
    }

    private static boolean hasAttr(XmlPullParser p, String local) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String n = p.getAttributeName(i);
            if (local.equals(n) || (n != null && n.endsWith(":" + local))) return true;
        }
        return false;
    }

    private static void copyAttributes(XmlPullParser p, XmlSerializer ser) throws Exception {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            ser.attribute(null, p.getAttributeName(i), p.getAttributeValue(i));
        }
    }

    private static void copyAttributesExcept(XmlPullParser p, XmlSerializer ser, String skip)
            throws Exception {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String n = p.getAttributeName(i);
            if (skip.equals(n)) continue;
            ser.attribute(null, n, p.getAttributeValue(i));
        }
    }

    private static InputStream openEntry(ZipFile zip, String name) throws IOException {
        ZipEntry e = zip.getEntry(name);
        if (e == null) e = zip.getEntry("/" + name);
        return e == null ? null : zip.getInputStream(e);
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        try {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
    }

    private static void closeQuietly(OutputStream os) {
        if (os != null) {
            try {
                os.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 回读校验

    /** 保存后立刻回读，确认新文件能被重新解析且改动生效。 */
    public static String verify(File dst, DocxEditSession session) {
        try {
            DocxModel m = DocxLoader.load(dst);
            List<DocxModel.Para> flat = m.flattenParas();
            if (session != null) {
                int expected = session.paragraphCount()
                        - session.deletedCount() + session.insertCount();
                if (flat.size() != expected) {
                    return "校验失败：段落数期望 " + expected + "，实际 " + flat.size();
                }
                StringBuilder all = new StringBuilder();
                for (DocxModel.Para para : flat) {
                    for (DocxModel.Run r : para.runs) {
                        if (r.text != null) all.append(r.text);
                    }
                    all.append('\n');
                }
                String joined = all.toString();
                for (int i = 0; i < session.paragraphCount(); i++) {
                    if (!session.hasTextChange(i)) continue;
                    String want = session.textOf(i).trim();
                    if (want.isEmpty()) continue;
                    if (!joined.contains(want)) {
                        return "校验失败：第 " + (i + 1) + " 段改动未写入";
                    }
                }
            }
            return null;
        } catch (Throwable t) {
            return "回读校验失败：" + t;
        }
    }
}
