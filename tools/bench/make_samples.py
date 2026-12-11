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
    broken(out)
    print("\n样本目录:", os.path.abspath(out))
    print("下一步: bash tools/bench/run.sh")


if __name__ == "__main__":
    main()
