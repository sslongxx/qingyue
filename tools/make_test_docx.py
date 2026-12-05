#!/usr/bin/env python3
"""
生成用于验证 docx 渲染的测试文档（纯标准库：zipfile + zlib，无第三方依赖）。

覆盖：标题样式、粗体/斜体/下划线/删除线、字号、颜色、高亮、对齐、
      项目符号列表、数字编号列表、表格（含边框与表头底纹）、内嵌图片、
      中英文混排、长段落自动换行。

用法： python3 make_test_docx.py <输出路径>
"""
import struct
import sys
import zipfile
import zlib

W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
A = "http://schemas.openxmlformats.org/drawingml/2006/main"
PIC = "http://schemas.openxmlformats.org/drawingml/2006/picture"
CT = "http://schemas.openxmlformats.org/package/2006/content-types"
PR = "http://schemas.openxmlformats.org/package/2006/relationships"


def make_png(width, height):
    """手写一个 8bit RGB PNG（横向色条 + 对角线条纹），用于验证图片渲染。"""
    raw = bytearray()
    for y in range(height):
        raw.append(0)  # filter type 0
        for x in range(width):
            if (x + y) % 16 < 2:
                raw += bytes((30, 30, 30))
            else:
                seg = x * 6 // width
                palette = [(232, 90, 79), (244, 180, 0), (90, 170, 90),
                           (66, 133, 244), (150, 90, 200), (0, 170, 170)]
                raw += bytes(palette[seg])

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
            + chunk(b"IEND", b""))


def run(props, text=""):
    """props: (bold, italic, underline, strike, sz_half_pt, color, highlight)"""
    bold, italic, underline, strike, sz, color, hl = props
    rpr = ["<w:rPr>"]
    if bold:
        rpr.append("<w:b/>")
    if italic:
        rpr.append("<w:i/>")
    if underline:
        rpr.append('<w:u w:val="single"/>')
    if strike:
        rpr.append("<w:strike/>")
    if sz:
        rpr.append('<w:sz w:val="%d"/>' % sz)
    if color:
        rpr.append('<w:color w:val="%s"/>' % color)
    if hl:
        rpr.append('<w:highlight w:val="%s"/>' % hl)
    rpr.append("</w:rPr>")
    body = "<w:t xml:space=\"preserve\">%s</w:t>" % text if text else ""
    return "<w:r>%s%s</w:r>" % ("".join(rpr), body)


def para(runs, align=None, style=None, num=None, spacing=None, ind=None):
    ppr = ["<w:pPr>"]
    if style:
        ppr.append('<w:pStyle w:val="%s"/>' % style)
    if num:
        ppr.append('<w:numPr><w:ilvl w:val="0"/><w:numId w:val="%d"/></w:numPr>' % num)
    if align:
        ppr.append('<w:jc w:val="%s"/>' % align)
    if ind:
        ppr.append('<w:ind %s/>' % ind)
    if spacing:
        ppr.append('<w:spacing %s/>' % spacing)
    ppr.append("</w:pPr>")
    return "<w:p>%s%s</w:p>" % ("".join(ppr), runs)


def cell(text, shade=None, width=3000, bold=False):
    tcpr = ['<w:tcPr><w:tcW w:w="%d" w:type="dxa"/>' % width]
    if shade:
        tcpr.append('<w:shd w:val="clear" w:color="auto" w:fill="%s"/>' % shade)
    tcpr.append("</w:tcPr>")
    return "<w:tc>%s%s</w:tc>" % ("".join(tcpr), para(run((bold, False, False, False, 22, None, None), text)))


def build():
    LONG_CN = ("这是一段用于验证自动换行的中文长段落。纯自研渲染器需要自己处理中日韩文字的断行规则，"
               "包括标点挤压与行首行尾禁则的基本处理。当前版本做到按字符边界断行，"
               "英文单词保持整体不被拆开，混排时以空格与汉字边界作为可断点。")
    LONG_EN = ("This paragraph exists to verify that automatic line wrapping works for long "
               "English text as well, keeping whole words together instead of breaking them "
               "in the middle, and falling back character by character only when a single "
               "word is longer than the available line width.")

    body = []
    body.append(para(run((True, False, False, False, 44, "1F3864", None), "轻阅查看器 —— docx 渲染测试"),
                     align="center", spacing='w:before="120" w:after="240"'))
    body.append(para(run((False, False, False, False, 20, "808080", None),
                         "由 tools/make_test_docx.py 生成，用于验证自研 OOXML 渲染器"),
                     align="center", spacing='w:after="360"'))

    body.append(para(run((True, False, False, False, None, None, None), ""), style="Heading1"))
    body.append(para(run((True, False, False, False, None, None, None), "一、行内样式")))

    body.append(para(
        run((False, False, False, False, None, None, None), "普通文字，")
        + run((True, False, False, False, None, None, None), "粗体，")
        + run((False, True, False, False, None, None, None), "斜体，")
        + run((False, False, True, False, None, None, None), "下划线，")
        + run((False, False, False, True, None, None, None), "删除线，")
        + run((False, False, False, False, None, "C00000", None), "红色，")
        + run((False, False, False, False, None, "0070C0", None), "蓝色，")
        + run((False, False, False, False, 32, None, None), "大字号，")
        + run((False, False, False, False, None, None, "yellow"), "黄色高亮。")))

    body.append(para(run((False, False, False, False, None, None, None),
                         "Emoji 兼容：😀🎉🚀 中间还有一个家庭组合 👨‍👩‍👧‍👦，后面接中文。")))

    body.append(para(run((True, False, False, False, None, None, None), "二、对齐与换行")))
    body.append(para(run((False, False, False, False, None, None, None), LONG_CN),
                     ind='w:firstLine="420"', spacing='w:line="360" w:lineRule="auto"'))
    body.append(para(run((False, False, False, False, None, None, None), LONG_EN)))
    body.append(para(run((False, False, False, False, None, None, None), "右对齐示例文本"), align="right"))

    body.append(para(run((True, False, False, False, None, None, None), "三、列表")))
    body.append(para(run((False, False, False, False, None, None, None), "项目符号第一条"), num=2))
    body.append(para(run((False, False, False, False, None, None, None), "项目符号第二条，稍微长一点看看悬挂缩进"), num=2))
    body.append(para(run((False, False, False, False, None, None, None), "编号第一条"), num=1))
    body.append(para(run((False, False, False, False, None, None, None), "编号第二条"), num=1))
    body.append(para(run((False, False, False, False, None, None, None), "编号第三条"), num=1))

    body.append(para(run((True, False, False, False, None, None, None), "四、表格")))
    rows = [
        [("文件名", "D9E2F3", True), ("格式", "D9E2F3", True), ("大小", "D9E2F3", True)],
        [("测试文档.docx", None, False), ("docx", None, False), ("42 KB", None, False)],
        [("报告.pdf", None, False), ("pdf", None, False), ("1.2 MB", None, False)],
    ]
    trs = []
    for row in rows:
        tcs = "".join(cell(t, s, 3000, b) for (t, s, b) in row)
        trs.append("<w:tr>%s</w:tr>" % tcs)
    body.append(
        "<w:tbl><w:tblPr><w:tblW w:w=\"9000\" w:type=\"dxa\"/>"
        "<w:tblBorders>"
        "<w:top w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "<w:left w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "<w:bottom w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "<w:right w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "<w:insideH w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "<w:insideV w:val=\"single\" w:sz=\"6\" w:color=\"8EAADB\"/>"
        "</w:tblBorders></w:tblPr>"
        "<w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>"
        + "".join(trs) + "</w:tbl>")
    body.append(para(run((False, False, False, False, 18, "808080", None), "（表格下方间距测试）")))

    body.append(para(run((True, False, False, False, None, None, None), "五、内嵌图片")))
    body.append(
        '<w:p><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0">'
        '<wp:extent cx="2743200" cy="1371600"/>'
        '<wp:docPr id="1" name="Picture 1"/>'
        '<a:graphic><a:graphicData uri="%s"><pic:pic>'
        '<pic:nvPicPr><pic:cNvPr id="1" name="image1.png"/><pic:cNvPicPr/></pic:nvPicPr>'
        '<pic:blipFill><a:blip r:embed="rId10"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>'
        '<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="2743200" cy="1371600"/></a:xfrm>'
        '<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>'
        '</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>'
        % PIC)
    body.append(para(run((False, True, False, False, 18, "808080", None), "图 1：色条测试图（3:1.5 英寸）"),
                     align="center"))

    body.append(para(run((True, False, False, False, None, None, None), "六、结尾"),
                     style="Heading2"))
    body.append(para(run((False, False, False, False, None, None, None),
                         "如果你能看到以上全部内容且排版大致正确，说明 docx 渲染链路工作正常。"),
                     spacing='w:before="120"'))

    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="%s" xmlns:r="%s" xmlns:wp="%s" xmlns:a="%s" xmlns:pic="%s">'
        "<w:body>%s"
        '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/>'
        '<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>'
        "</w:body></w:document>"
        % (W, R, WP, A, PIC, "".join(body)))

    styles = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:styles xmlns:w="%s">'
        "<w:docDefaults><w:rPrDefault><w:rPr>"
        '<w:rFonts w:ascii="Calibri" w:eastAsia="宋体" w:hAnsi="Calibri"/>'
        '<w:sz w:val="21"/><w:szCs w:val="21"/>'
        "</w:rPr></w:rPrDefault>"
        '<w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr></w:pPrDefault>'
        "</w:docDefaults>"
        '<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/>'
        '<w:pPr><w:outlineLvl w:val="0"/><w:spacing w:before="320" w:after="160"/></w:pPr>'
        '<w:rPr><w:b/><w:sz w:val="36"/><w:color w:val="2E74B5"/></w:rPr></w:style>'
        '<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/>'
        '<w:pPr><w:outlineLvl w:val="1"/><w:spacing w:before="280" w:after="140"/></w:pPr>'
        '<w:rPr><w:b/><w:sz w:val="28"/><w:color w:val="2E74B5"/></w:rPr></w:style>'
        "</w:styles>" % W)

    numbering = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:numbering xmlns:w="%s">'
        '<w:abstractNum w:abstractNumId="0">'
        '<w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>'
        '<w:lvlText w:val="%%1."/><w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr></w:lvl>'
        "</w:abstractNum>"
        '<w:abstractNum w:abstractNumId="1">'
        '<w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="bullet"/>'
        '<w:lvlText w:val="\u2022"/><w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr></w:lvl>'
        "</w:abstractNum>"
        '<w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>'
        '<w:num w:numId="2"><w:abstractNumId w:val="1"/></w:num>'
        "</w:numbering>" % W)

    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="%s">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Default Extension="png" ContentType="image/png"/>'
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        '<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>'
        '<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>'
        "</Types>" % CT)

    root_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="%s">'
        '<Relationship Id="rId1" Type="%s/officeDocument" Target="word/document.xml"/>'
        "</Relationships>" % (PR, R))

    doc_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="%s">'
        '<Relationship Id="rId10" Type="%s/image" Target="media/image1.png"/>'
        '<Relationship Id="rId11" Type="%s/styles" Target="styles.xml"/>'
        '<Relationship Id="rId12" Type="%s/numbering" Target="numbering.xml"/>'
        "</Relationships>" % (PR, R, R, R))

    return {
        "[Content_Types].xml": content_types,
        "_rels/.rels": root_rels,
        "word/document.xml": document,
        "word/styles.xml": styles,
        "word/numbering.xml": numbering,
        "word/_rels/document.xml.rels": doc_rels,
        "word/media/image1.png": make_png(192, 96),
    }


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "test.docx"
    parts = build()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in parts.items():
            if isinstance(data, str):
                data = data.encode("utf-8")
            z.writestr(name, data)
    import os
    print("written:", out, os.path.getsize(out), "bytes,", len(parts), "parts")
