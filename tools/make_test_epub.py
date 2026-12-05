#!/usr/bin/env python3
"""
生成两个用于验证 EPUB 阅读的测试文件（纯标准库）：

  · test-epub2.epub        EPUB2：NCX 目录，3 章，含实体 / 英文混排
  · test-epub-long.epub    EPUB2：10 章 × 12 段，用来验证目录跳转与长文滚动
  · test-epub3.epub        EPUB3：nav.xhtml 目录，没有 NCX

用法： python3 tools/make_test_epub.py [输出目录]
"""
import os
import sys
import zipfile


def chapter(title, paras):
    ps = "".join("<p>%s</p>\n" % p for p in paras)
    return ('<?xml version="1.0" encoding="utf-8"?>'
            '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>%s</title></head>'
            '<body><h1>%s</h1>%s</body></html>' % (title, title, ps))


def container():
    return ('<?xml version="1.0"?>'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>')


def write(path, chapters, epub3=False):
    z = zipfile.ZipFile(path, "w")
    z.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
    z.writestr("META-INF/container.xml", container())
    titles = [t for t, _ in chapters]
    items = []
    for i, (title, paras) in enumerate(chapters):
        z.writestr("OEBPS/ch%d.xhtml" % (i + 1), chapter(title, paras))
        items.append('<item id="c%d" href="ch%d.xhtml" media-type="application/xhtml+xml"/>'
                     % (i + 1, i + 1))
    spine = "".join('<itemref idref="c%d"/>' % (i + 1) for i in range(len(chapters)))

    if epub3:
        nav = ('<?xml version="1.0" encoding="utf-8"?>'
               '<html xmlns="http://www.w3.org/1999/xhtml" '
               'xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body>'
               '<nav epub:type="toc"><ol>'
               + "".join('<li><a href="ch%d.xhtml">%s</a></li>' % (i + 1, titles[i])
                         for i in range(len(chapters)))
               + '</ol></nav></body></html>')
        z.writestr("OEBPS/nav.xhtml", nav)
        manifest = ('<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" '
                    'properties="nav"/>' + "".join(items))
        opf = ('<?xml version="1.0" encoding="UTF-8"?>'
               '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="u">'
               '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
               '<dc:identifier id="u">test-epub3</dc:identifier>'
               '<dc:title>测试书 EPUB3</dc:title><dc:language>zh-CN</dc:language></metadata>'
               '<manifest>%s</manifest><spine>%s</spine></package>' % (manifest, spine))
    else:
        ncx = ('<?xml version="1.0" encoding="UTF-8"?>'
               '<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">'
               '<head/><docTitle><text>测试书 EPUB2</text></docTitle><navMap>'
               + "".join('<navPoint id="n%d" playOrder="%d"><navLabel><text>%s</text></navLabel>'
                         '<content src="ch%d.xhtml"/></navPoint>'
                         % (i + 1, i + 1, titles[i], i + 1) for i in range(len(chapters)))
               + '</navMap></ncx>')
        z.writestr("OEBPS/toc.ncx", ncx)
        opf = ('<?xml version="1.0" encoding="UTF-8"?>'
               '<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="u">'
               '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
               '<dc:identifier id="u">test-epub2</dc:identifier>'
               '<dc:title>测试书 EPUB2</dc:title><dc:language>zh-CN</dc:language></metadata>'
               '<manifest><item id="ncx" href="toc.ncx" '
               'media-type="application/x-dtbncx+xml"/>%s</manifest>'
               '<spine toc="ncx">%s</spine></package>'
               % ("".join(items), spine))
    z.writestr("OEBPS/content.opf", opf)
    z.close()
    print("written:", path)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)

    short = [
        ("第一章 山川与盐", [
            "这是一段中文正文，用来验证 EPUB 解析。",
            "第二段：句子里有 &amp; 符号、&lt;尖括号&gt; 和 &#26085; 这样的实体。",
            "第三段稍微长一点，看看自动换行是否正常工作，中文标点、English words、数字 12345 混排。",
        ]),
        ("第二章 晶体结构", ["晶体的周期性来自原子排列。", "这一章只有两段，用来验证目录跳转。"]),
        ("第三章 反应速率", ["速率常数与温度有关。", "最后一段，结尾：THE END。"]),
    ]
    write(os.path.join(out, "test-epub2.epub"), short, epub3=False)
    write(os.path.join(out, "test-epub3.epub"), short, epub3=True)

    long_book = [
        ("第%d章 测试章节标题%d" % (i + 1, i + 1),
         ["第%d章第%d段：这是用于验证目录跳转与长文滚动的一段中文文字，混合 English words 与数字 %d。"
          % (i + 1, j + 1, j) for j in range(12)])
        for i in range(10)
    ]
    write(os.path.join(out, "test-epub-long.epub"), long_book, epub3=False)


if __name__ == "__main__":
    main()
