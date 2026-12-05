#!/usr/bin/env python3
"""
生成用于验证 PPTX 解析的测试文件（纯标准库）。

三页：标题+项目符号+彩色/斜体文字；图片；表格。
用法： python3 tools/make_test_pptx.py <输出目录> [图片路径]
"""
import os
import sys
import zipfile

NS = ('xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" '
      'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
      'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"')


def sp_title(text):
    return f'''<p:sp><p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
<p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="zh-CN" sz="3200" b="1"/><a:t>{text}</a:t></a:r></a:p></p:txBody></p:sp>'''


def sp_body(paras):
    out = []
    for p in paras:
        out.append(p)
    return f'''<p:sp><p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr/><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr>
<p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/>{"".join(out)}</p:txBody></p:sp>'''


def para(text, sz=2000, bold=False, italic=False, color=None, bullet=None):
    rpr = f'<a:rPr lang="zh-CN" sz="{sz}"' + (' b="1"' if bold else '') + (' i="1"' if italic else '') + '>'
    if color:
        rpr += f'<a:solidFill><a:srgbClr val="{color}"/></a:solidFill>'
    rpr += '</a:rPr>'
    ppr = ''
    if bullet == 'char':
        ppr = '<a:pPr><a:buChar char="•"/></a:pPr>'
    elif bullet == 'num':
        ppr = '<a:pPr><a:buAutoNum type="arabicPeriod"/></a:pPr>'
    return f'<a:p>{ppr}<a:r>{rpr}<a:t>{text}</a:t></a:r></a:p>'


def slide(title, body_paras, extra=''):
    return f'''<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld {NS}><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
{sp_title(title)}
{sp_body(body_paras) if body_paras is not None else ''}
{extra}
</p:spTree></p:cSld></p:sld>'''


def pic(rid, cx=2743200, cy=2743200):
    return f'''<p:pic><p:nvPicPr><p:cNvPr id="4" name="Picture 1"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
<p:blipFill><a:blip r:embed="{rid}"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>
<p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="{cx}" cy="{cy}"/></a:xfrm></p:spPr></p:pic>'''


def group(inner):
    return f'''<p:grpSp><p:nvGrpSpPr><p:cNvPr id="6" name="Group 1"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
<p:spTree><p:nvGrpSpPr><p:cNvPr id="7" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>
{inner}
</p:spTree></p:grpSp>'''


def sp_plain(text, sz=1800, scheme=None):
    color = f'<a:solidFill><a:schemeClr val="{scheme}"/></a:solidFill>' if scheme else ''
    return f'''<p:sp><p:nvSpPr><p:cNvPr id="8" name="TextBox"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr/>
<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="zh-CN" sz="{sz}">{color}</a:rPr><a:t>{text}</a:t></a:r></a:p></p:txBody></p:sp>'''


def table(rows):
    trs = []
    for row in rows:
        tcs = []
        for cell in row:
            tcs.append(f'''<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="zh-CN" sz="1600"/><a:t>{cell}</a:t></a:r></a:p></a:txBody><a:tcPr/></a:tc>''')
        trs.append(f'<a:tr h="370840">{"".join(tcs)}</a:tr>')
    return f'''<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="5" name="Table 1"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
<p:xfrm><a:off x="0" y="0"/><a:ext cx="2743200" cy="741680"/></p:xfrm>
<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl>
<a:tblGrid><a:gridCol w="1371600"/><a:gridCol w="1371600"/></a:tblGrid>{"".join(trs)}
</a:tbl></a:graphicData></a:graphic></p:graphicFrame>'''


def rels(items):
    body = "".join(
        f'<Relationship Id="{i}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/{t}" Target="{tg}"/>'
        for i, t, tg in items)
    return f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">{body}</Relationships>'


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    img = sys.argv[2] if len(sys.argv) > 2 else os.path.join(out, "icon-adaptive-circle.png")
    os.makedirs(out, exist_ok=True)
    path = os.path.join(out, "test-slides.pptx")

    s1 = slide("第一章 晶体结构", [
        para("晶体由原子周期性排列", bullet='char'),
        para("红色加粗的一行", bold=True, color="C00000", bullet='num'),
        para("斜体说明文字 English words", italic=True, sz=1800),
    ])
    s2 = slide("第二章 显微镜下的世界", [para("下面是一张图片：")], extra=pic("rId2"))
    s3 = slide("第三章 数据表", [para("表格内容会按行摊平显示：")],
               extra=table([["项目", "数值"], ["晶胞参数", "10.2 Å"], ["配位数", "6"]])
                     + group(sp_plain("组合形状里的主题色文字", scheme="accent1")
                             + sp_plain("组合形状里的第二段", sz=1600)))

    z = zipfile.ZipFile(path, "w")
    z.writestr("[Content_Types].xml", '''<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="xml" ContentType="application/xml"/>
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="png" ContentType="image/png"/>
<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
<Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
<Override PartName="/ppt/slides/slide2.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
<Override PartName="/ppt/slides/slide3.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>
</Types>''')
    z.writestr("_rels/.rels", rels([
        ("rId1", "officeDocument", "ppt/presentation.xml"),
    ]))
    z.writestr("ppt/presentation.xml", f'''<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation {NS}><p:sldIdLst>
<p:sldId id="256" r:id="rId2"/><p:sldId id="257" r:id="rId3"/><p:sldId id="258" r:id="rId4"/>
</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/></p:presentation>''')
    z.writestr("ppt/_rels/presentation.xml.rels", rels([
        ("rId2", "slide", "slides/slide1.xml"),
        ("rId3", "slide", "slides/slide2.xml"),
        ("rId4", "slide", "slides/slide3.xml"),
    ]))
    z.writestr("ppt/slides/slide1.xml", s1)
    z.writestr("ppt/slides/slide2.xml", s2)
    z.writestr("ppt/slides/slide3.xml", s3)
    z.writestr("ppt/slides/_rels/slide2.xml.rels", rels([
        ("rId2", "image", "../media/image1.png"),
    ]))
    if os.path.exists(img):
        z.writestr("ppt/media/image1.png", open(img, "rb").read())
    else:
        z.writestr("ppt/media/image1.png", b"")
    z.close()
    print("written:", path)


if __name__ == "__main__":
    main()
