#!/usr/bin/env python3
"""
生成基线样本集（只用 Python 标准库，不装任何东西）。

产物写到 build/bench-samples/，该目录已被 .gitignore 排除 —— 样本是测量材料，
不进仓库；要复现数字时重新生成即可，生成过程是确定性的（随机用了固定种子）。

样本分两类：
  正常样本：覆盖"大"和"长"两个维度，专门放大打开耗时；
  broken/ ：坏文件，要求阅读器给出明确错误而不是崩、白屏、卡死。

用法： python3 tools/bench/make_samples.py [输出目录]
"""
import importlib.util
import os
import random
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)


def load_tool(name):
    """复用 tools/ 下已有的零依赖生成器，不重复造 PDF/EPUB 写法。"""
    spec = importlib.util.spec_from_file_location(name, os.path.join(TOOLS, name + ".py"))
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


SENT = ("轻阅查看器的基线样本段落，包含中文标点、English words、数字 12345、"
        "实体 &amp; &#151; &#26085; 以及一个 emoji 😀，用来同时压住解码、折行和正则清洗。")


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    mode = "wb" if isinstance(data, bytes) else "w"
    kw = {} if isinstance(data, bytes) else {"encoding": "utf-8"}
    with open(path, mode, **kw) as f:
        f.write(data)
    print("%9d B  %s" % (os.path.getsize(path), os.path.relpath(path)))


def txt(out):
    write(os.path.join(out, "txt-small.txt"), "\n".join(SENT for _ in range(400)))

    # 5 MB 级中文正文：模拟常见长篇网文/导出资料
    big = "\n".join("第%d章 %s" % (i, SENT * 3) for i in range(1, 16001))
    write(os.path.join(out, "txt-big-utf8.txt"), big)
    write(os.path.join(out, "txt-big-gb18030.txt"), big.encode("gb18030", "replace"))

    # 单行 600 KB：NOTES 坑 22 的 O(n²) 场景，整段 breakText 会在这里原形毕露
    write(os.path.join(out, "txt-oneline.txt"), SENT.replace("\n", "") * 8000)

    # 大量 emoji + 代理对：v2.8.2 修的折行 bug 的回归材料
    write(os.path.join(out, "txt-emoji.txt"), "😀😃😄😁 中文混排 👍🏽👨‍👩‍👧‍👦 结尾\n" * 4000)


def epub(out):
    m = load_tool("make_test_epub")
    chapters = [("第%d章 长章标题" % i, [SENT] * 12) for i in range(1, 201)]
    m.write(os.path.join(out, "epub-long.epub"), chapters, epub3=False)
    m.write(os.path.join(out, "epub3-long.epub"), chapters[:100], epub3=True)
    for n in ("epub-long.epub", "epub3-long.epub"):
        p = os.path.join(out, n)
        print("%9d B  %s" % (os.path.getsize(p), n))


def docx(out):
    paras = []
    for i in range(1, 3001):
        if i % 10 == 0:
            paras.append('<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>'
                         '<w:r><w:t>第%d节 标题</w:t></w:r></w:p>' % (i // 10))
        else:
            paras.append("<w:p><w:r><w:t xml:space=\"preserve\">%d %s</w:t></w:r></w:p>"
                         % (i, SENT * 2))
    # 一张 20x6 的表格：表格是 docx 排版里最贵的结构之一
    rows = "".join("<w:tr>" + "".join("<w:tc><w:p><w:r><w:t>单元格 %d-%d</w:t></w:r></w:p></w:tc>"
                                      % (r, c) for c in range(6)) + "</w:tr>" for r in range(20))
    body = "".join(paras) + "<w:tbl>" + rows + "</w:tbl>"
    document = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
                '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
                "<w:body>" + body +
                '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body></w:document>')
    types = ('<?xml version="1.0" encoding="UTF-8"?>'
             '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
             '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
             '<Default Extension="xml" ContentType="application/xml"/>'
             '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
             "</Types>")
    rels = ('<?xml version="1.0" encoding="UTF-8"?>'
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
            "</Relationships>")
    path = os.path.join(out, "docx-heavy.docx")
    os.makedirs(out, exist_ok=True)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", types)
        z.writestr("_rels/.rels", rels)
        z.writestr("word/document.xml", document)
    print("%9d B  docx-heavy.docx (3000 段 + 20x6 表格)" % os.path.getsize(path))


def pptx(out):
    """
    最小的 PPTX，专门用来钉住「组合（grpSp）里的内容」这条路。

    PowerPoint / WPS 里把几个元素「组合」一下是极常见的操作，而
    p:grpSp 的子元素直接就是 p:sp / p:pic / p:grpSp，**没有** p:spTree。
    v2.8.4 之前的 parseGroup 在组里找 spTree，找不到就把整组跳过，
    用户看到的是一页只剩标题、正文全空。

    预期解析结果（真机跑 PptxProbe 时应看到）：
      第 1 页 组标题 / 组内第一段 / 组内第二段 / 组外正文
    """
    P = 'xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"'
    A = 'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"'
    R = 'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"'

    def sp(pid, text, title=False):
        ph = '<p:nvPr><p:ph type="title"/></p:nvPr>' if title else "<p:nvPr/>"
        return (
            '<p:sp><p:nvSpPr><p:cNvPr id="%d" name="S%d"/><p:cNvSpPr/>%s</p:nvSpPr>'
            '<p:spPr/><p:txBody><a:bodyPr/><a:p><a:r><a:t>%s</a:t></a:r></a:p></p:txBody></p:sp>'
            % (pid, pid, ph, text)
        )

    group = (
        '<p:grpSp><p:nvGrpSpPr><p:cNvPr id="2" name="Group 1"/>'
        '<p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>'
        + sp(3, "组内第一段")
        + sp(4, "组内第二段")
        + '</p:grpSp>'
    )
    slide = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<p:sld %s %s %s><p:cSld><p:spTree>'
        '<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>'
        '<p:grpSpPr/>%s%s%s</p:spTree></p:cSld></p:sld>'
        % (P, A, R, sp(5, "组标题", title=True), group, sp(6, "组外正文"))
    )

    # 自检：组里必须没有 spTree —— 这正是旧实现「按 spTree 找子元素」跳空整组的原因
    inner = slide.split("<p:grpSp>", 1)[1].split("</p:grpSp>", 1)[0]
    assert "spTree" not in inner, "样本不合法：grpSp 里不该有 spTree"
    assert "组内第一段" in inner and "组内第二段" in inner

    presentation = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<p:presentation %s %s %s><p:sldIdLst><p:sldId id="256" r:id="rId1"/>'
        '</p:sldIdLst></p:presentation>' % (P, A, R)
    )
    pres_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" '
        'Target="slides/slide1.xml"/></Relationships>'
    )
    types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" '
        'ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/ppt/presentation.xml" ContentType="application/'
        'vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>'
        '<Override PartName="/ppt/slides/slide1.xml" ContentType="application/'
        'vnd.openxmlformats-officedocument.presentationml.slide+xml"/></Types>'
    )
    root_rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="ppt/presentation.xml"/></Relationships>'
    )

    path = os.path.join(out, "pptx-grouped.pptx")
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", types)
        z.writestr("_rels/.rels", root_rels)
        z.writestr("ppt/presentation.xml", presentation)
        z.writestr("ppt/_rels/presentation.xml.rels", pres_rels)
        z.writestr("ppt/slides/slide1.xml", slide)
    print("%9d B  pptx-grouped.pptx (grpSp 组合里 2 段文字)" % os.path.getsize(path))


def pdf(out):
    m = load_tool("make_test_pdf")
    write(os.path.join(out, "pdf-50.pdf"), m.build(50))
    write(os.path.join(out, "pdf-500.pdf"), m.build(500))


# ---------------------------------------------------------------- 带链接的 PDF（v2.9）

def _stream(data):
    """把一个 dict 的流对象体拼好（data 是未压缩字节）。"""
    return b"<< /Length %d >>\nstream\n" % len(data) + data + b"\nendstream"


def _page_ops(w, h, tag):
    """
    每页画一块底色 + 一个蓝框（就是链接矩形所在位置）+ 一行说明。

    用最原始的 content stream 操作符，不依赖字体（文字部分只在 tag 里体现大小）。
    """
    colors = {"p1": (1.00, 0.93, 0.75), "p2": (0.85, 0.94, 1.00), "p3": (0.90, 1.00, 0.90)}
    c = colors.get(tag, (1, 1, 1))
    ops = "q %.2f %.2f %.2f rg 0 0 %d %d re f Q\n" % (c[0], c[1], c[2], w, h)
    ops += "q 0.10 0.30 0.80 RG 4 w 100 600 200 100 re S Q\n"
    ops += "q 0.10 0.30 0.80 rg 100 620 200 60 re f Q\n"
    return ops.encode()


def _xref_table_pdf(objects, root_num):
    """
    生成传统 xref 表的 PDF。

    objects: [(num, body_bytes)]，body 不含 "N 0 obj" 和 "endobj"。
    """
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for num, body in objects:
        offsets[num] = len(out)
        out += b"%d 0 obj\n" % num + body + b"\nendobj\n"
    size = max(offsets) + 1
    xref_pos = len(out)
    out += b"xref\n0 %d\n" % size
    out += b"0000000000 65535 f \n"
    for i in range(1, size):
        off = offsets.get(i, 0)
        if off:
            out += b"%010d 00000 n \n" % off
        else:
            out += b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root %d 0 R >>\n" % (size, root_num)
    out += b"startxref\n%d\n%%%%EOF\n" % xref_pos
    return bytes(out)


def pdf_links(out):
    """
    带链接注解的 PDF 样本（v2.9 的内部链接跳转靠它回归）。

    四个变体覆盖不同代码路径：

      pdf-links.pdf            传统 xref 表；3 页；第 1 页 2 个链接；
                               第 1 页有偏移 36 的 CropBox（测减原点）；
                               第 2 页 MediaBox 也带偏移。
      pdf-links-rotated.pdf    第 1 页 /Rotate 90，链接矩形要跟着转。
      pdf-links-xrefstream.pdf PDF 1.5：xref stream + 对象流，链接注解在 /ObjStm 里。
      broken/pdf-links-truncated.pdf  只有前 60%，解析必须返回 null 而不是崩。
    """
    # ---- 变体 1：传统 xref 表
    page_w, page_h = 612, 792
    objs = []
    objs.append((1, b"<< /Type /Catalog /Pages 2 0 R >>"))
    objs.append((2, (b"<< /Type /Pages /Kids [3 0 R 5 0 R 7 0 R] /Count 3 "
                     b"/MediaBox [0 0 612 792] >>")))
    # 第 1 页：CropBox 向内缩 36（左右下各 36），链接 Rect 用 MediaBox 坐标
    objs.append((3, (b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/CropBox [36 36 576 756] /Resources << >> /Contents 4 0 R "
                     b"/Annots [10 0 R 11 0 R] >>")))
    objs.append((4, _stream(_page_ops(page_w, page_h, "p1"))))
    objs.append((5, (b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/Resources << >> /Contents 6 0 R >>")))
    objs.append((6, _stream(_page_ops(page_w, page_h, "p2"))))
    objs.append((7, (b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/Resources << >> /Contents 8 0 R >>")))
    objs.append((8, _stream(_page_ops(page_w, page_h, "p3"))))
    # 链接 1：第 1 页 → 第 2 页（矩形 100,600 - 300,700，与蓝框重合）
    objs.append((10, (b"<< /Type /Annot /Subtype /Link /Rect [100 600 300 700] "
                      b"/Border [0 0 0] /Dest [5 0 R /XYZ 0 792 0] >>")))
    # 链接 2：第 1 页 → 第 3 页，用 /A /GoTo 形式（老 Acrobat 生成的写法）
    objs.append((11, (b"<< /Type /Annot /Subtype /Link /Rect [100 400 300 500] "
                      b"/Border [0 0 0] /A << /S /GoTo /D [7 0 R /Fit] >> >>")))
    # 12 是空号，故意留个洞，验证 xref 缺失条目不会影响解析
    write(os.path.join(out, "pdf-links.pdf"), _xref_table_pdf(objs, 1))

    # ---- 变体 2：第 1 页旋转 90 度
    robjs = []
    robjs.append((1, b"<< /Type /Catalog /Pages 2 0 R >>"))
    robjs.append((2, b"<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 /MediaBox [0 0 612 792] >>"))
    robjs.append((3, (b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Rotate 90 "
                      b"/Resources << >> /Contents 4 0 R /Annots [10 0 R] >>")))
    robjs.append((4, _stream(_page_ops(page_w, page_h, "p1"))))
    robjs.append((5, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/Resources << >> /Contents 6 0 R >>"))
    robjs.append((6, _stream(_page_ops(page_w, page_h, "p2"))))
    # 矩形 [100 600 300 700] → 归一化后经 90 度旋转
    robjs.append((10, (b"<< /Type /Annot /Subtype /Link /Rect [100 600 300 700] "
                       b"/Border [0 0 0] /Dest [5 0 R /Fit] >>")))
    write(os.path.join(out, "pdf-links-rotated.pdf"), _xref_table_pdf(robjs, 1))

    # ---- 变体 3：xref stream + 对象流
    plain = []
    plain.append((1, b"<< /Type /Catalog /Pages 2 0 R >>"))
    plain.append((2, b"<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 /MediaBox [0 0 612 792] >>"))
    plain.append((3, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/Resources << >> /Contents 10 0 R /Annots [7 0 R] >>"))
    plain.append((5, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     b"/Resources << >> /Contents 11 0 R >>"))
    plain.append((7, b"<< /Type /Annot /Subtype /Link /Rect [100 600 300 700] "
                     b"/Border [0 0 0] /Dest [5 0 R /XYZ 0 792 0] >>"))
    # 内容流本身是 stream，不能塞进 ObjStm（会变成普通字典，PdfRenderer 打不开），
    # 所以结构对象走对象流，内容流仍作普通对象写在文件里。
    stream_objs = [
        (10, _stream(_page_ops(page_w, page_h, "p1"))),
        (11, _stream(_page_ops(page_w, page_h, "p2"))),
    ]
    write(os.path.join(out, "pdf-links-xrefstream.pdf"),
          _xref_stream_mixed(plain, stream_objs, 1))

    # ---- 变体 4：截断（只有前 60%）
    good = _xref_table_pdf(objs, 1)
    write(os.path.join(out, "broken", "pdf-links-truncated.pdf"), good[:len(good) * 6 // 10])

    # ---- 变体 5：/Annots 里 200 层嵌套数组
    # 递归解析不设上限就会 StackOverflowError；正确行为是「这一页解析不出来，整份没有链接」。
    deep = b"[" * 200 + b"]" * 200
    dobjs = [
        (1, b"<< /Type /Catalog /Pages 2 0 R >>"),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] >>"),
        (3, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
            b"/Resources << >> /Contents 4 0 R /Annots " + deep + b" >>"),
        (4, _stream(_page_ops(page_w, page_h, "p1"))),
    ]
    write(os.path.join(out, "broken", "pdf-deep-nest.pdf"), _xref_table_pdf(dobjs, 1))

    # ---- 变体 6：字典里出现孤立的 '-'（旧实现的 readLong 会把指针推过它）
    dashobjs = [
        (1, b"<< /Type /Catalog /Pages 2 0 R >>"),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] >>"),
        (3, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Junk - "
            b"/Resources << >> /Contents 4 0 R >>"),
        (4, _stream(_page_ops(page_w, page_h, "p1"))),
    ]
    write(os.path.join(out, "broken", "pdf-lonely-dash.pdf"), _xref_table_pdf(dashobjs, 1))



def _xref_stream_mixed(plain_objs, stream_objs, root_num):
    """对象流 + xref stream，同时还有普通流对象（内容流）。"""
    import zlib

    heads, bodies, off = [], [], 0
    for num, body in plain_objs:
        heads.append(b"%d %d" % (num, off))
        bodies.append(body + b"\n")
        off += len(body) + 1
    header = b" ".join(heads) + b"\n"
    stm_data = header + b"".join(bodies)
    first = len(header)
    stm_num = max([n for n, _ in plain_objs] + [n for n, _ in stream_objs]) + 1
    xref_num = stm_num + 1
    stm_packed = zlib.compress(stm_data)

    out = bytearray(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n")
    offs = {}
    stm_off = len(out)
    out += (b"%d 0 obj\n<< /Type /ObjStm /N %d /First %d /Filter /FlateDecode "
            b"/Length %d >>\nstream\n" % (stm_num, len(plain_objs), first, len(stm_packed)))
    out += stm_packed + b"\nendstream\nendobj\n"
    for num, body in stream_objs:
        offs[num] = len(out)
        out += b"%d 0 obj\n" % num + body + b"\nendobj\n"

    xref_off = len(out)
    index_of = {num: i for i, (num, _) in enumerate(plain_objs)}
    total = xref_num + 1
    rows = bytearray()

    def row(t, f2, f3):
        rows.extend(bytes([t]))
        rows.extend(int(f2).to_bytes(4, "big"))
        rows.extend(int(f3).to_bytes(2, "big"))

    for num in range(total):
        if num == 0:
            row(0, 0, 65535)
        elif num in index_of:
            row(2, stm_num, index_of[num])
        elif num == stm_num:
            row(1, stm_off, 0)
        elif num == xref_num:
            row(1, xref_off, 0)
        elif num in offs:
            row(1, offs[num], 0)
        else:
            row(0, 0, 0)

    packed = zlib.compress(bytes(rows))
    out += (b"%d 0 obj\n<< /Type /XRef /Size %d /W [1 4 2] /Index [0 %d] /Root %d 0 R "
            b"/Filter /FlateDecode /Length %d >>\nstream\n"
            % (xref_num, total, total, root_num, len(packed)))
    out += packed + b"\nendstream\nendobj\n"
    out += b"startxref\n%d\n%%%%EOF\n" % xref_off
    return bytes(out)


def pdf_outline(out):
    """
    带内置大纲（文档书签）的 PDF 样本（v2.13.0）。覆盖：
      · 顶层顺序 + 子条目（/First /Next /Parent 层级）
      · UTF-16BE BOM 中文标题与 ASCII 标题
      · /Dest 页引用数组、/A /GoTo /D、Catalog /Dests 字典、/Names /Dests 名字树
    期望条目顺序与页码：
      第一章 开始  depth 0  page 0
      Chapter 2    depth 0  page 1
        Section 2.1 depth 1 page 1
      第三章        depth 0  page 2
      Cover        depth 0  page 0
    """
    w, h = 612, 792

    def hex_title(s):
        return (b"\xfe\xff" + s.encode("utf-16-be")).hex().upper().encode("ascii")

    objs = []
    objs.append((1, b"<< /Type /Catalog /Pages 2 0 R /Outlines 20 0 R "
                    b"/Dests << /chap3 [7 0 R /Fit] >> "
                    b"/Names << /Dests 30 0 R >> >>"))
    objs.append((2, b"<< /Type /Pages /Kids [3 0 R 5 0 R 7 0 R] /Count 3 "
                    b"/MediaBox [0 0 612 792] >>"))
    for page_num, content_num, tag in ((3, 4, "p1"), (5, 6, "p2"), (7, 8, "p3")):
        objs.append((page_num, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                                 b"/Resources << >> /Contents %d 0 R >>" % content_num))
        objs.append((content_num, _stream(_page_ops(w, h, tag))))
    # 大纲树：根 20 → 21 → 22（子 24）→ 23 → 25
    objs.append((20, b"<< /Type /Outlines /First 21 0 R /Last 25 0 R /Count 5 >>"))
    objs.append((21, b"<< /Title <" + hex_title("第一章 开始") + b"> /Parent 20 0 R "
                     b"/Next 22 0 R /Dest [3 0 R /Fit] >>"))
    objs.append((22, b"<< /Title (Chapter 2) /Parent 20 0 R /Prev 21 0 R /Next 23 0 R "
                     b"/First 24 0 R /Last 24 0 R /Count 1 /Dest [5 0 R /Fit] >>"))
    objs.append((24, b"<< /Title (Section 2.1) /Parent 22 0 R "
                     b"/A << /S /GoTo /D [5 0 R /XYZ 0 792 0] >> >>"))
    objs.append((23, b"<< /Title <" + hex_title("第三章") + b"> /Parent 20 0 R "
                     b"/Prev 22 0 R /Next 25 0 R /Dest /chap3 >>"))
    objs.append((25, b"<< /Title (Cover) /Parent 20 0 R /Prev 23 0 R "
                     b"/Dest (cover) >>"))
    objs.append((30, b"<< /Names [(cover) [3 0 R /Fit] (chap2) 31 0 R] >>"))
    objs.append((31, b"<< /D [5 0 R /XYZ 0 792 0] >>"))
    write(os.path.join(out, "pdf-outline.pdf"), _xref_table_pdf(objs, 1))


def broken(out):
    rng = random.Random(20261211)
    m = load_tool("make_test_pdf")
    good = m.build(20)
    # 截断：xref 没了，考验"打不开"的提示而不是卡死
    write(os.path.join(out, "broken", "truncated.pdf"), good[:len(good) // 3])
    # 伪装成 docx 的随机字节：zip 目录都没有
    write(os.path.join(out, "broken", "garbage.docx"), bytes(rng.getrandbits(8) for _ in range(4096)))
    write(os.path.join(out, "broken", "empty.epub"), b"")
    # 无扩展名：走 MIME / 内容判定，v2.8.2 之前会被硬补成 document.pdf
    write(os.path.join(out, "broken", "noext"), ("无扩展名的 TXT 正文\n" + SENT) * 50)
    # UTF-8 里故意截断一个三字节汉字：编码判定不能把整本判成 GB18030（v2.8.1 的 bug）
    raw = ("合法前缀" * 100).encode("utf-8") + "中".encode("utf-8")[:2]
    write(os.path.join(out, "broken", "cut-utf8.txt"), raw)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join("build", "bench-samples")
    os.makedirs(out, exist_ok=True)
    txt(out)
    epub(out)
    docx(out)
    pptx(out)
    pdf(out)
    pdf_links(out)
    pdf_outline(out)
    broken(out)
    print("\n样本目录:", os.path.abspath(out))
    print("下一步: bash tools/bench/run.sh")


if __name__ == "__main__":
    main()
