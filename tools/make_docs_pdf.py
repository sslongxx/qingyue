#!/usr/bin/env python3
"""把 docs/ 下的 Markdown 说明文档排成 A4 PDF（供应用商店提交 / 打印）。

用法：
    python3 tools/make_docs_pdf.py                    # 转 docs/privacy-policy.md 与 docs/user-agreement.md
    python3 tools/make_docs_pdf.py docs/xxx.md ...    # 只转指定文件

依赖（沙箱已预装）：markdown、weasyprint；系统中文字体 Noto Sans CJK SC。

为什么单独写这个脚本而不是手工点导出：
1. 条款改动频繁（尤其隐私政策），每次手排容易漏页、漏表格；
2. 商店审核看的是「同一份内容」——md 与 pdf 必须逐字一致，脚本能保证这一点；
3. PDF 里带页码与页眉，打印出来递给别人时不会散页。
"""
import os
import sys

import markdown
from weasyprint import HTML

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

DEFAULT_DOCS = [
    os.path.join(ROOT, "docs", "privacy-policy.md"),
    os.path.join(ROOT, "docs", "user-agreement.md"),
]

CSS = """
@page {
  size: A4;
  margin: 22mm 18mm 20mm 18mm;
  @top-center {
    content: string(doctitle);
    font-family: "Noto Sans CJK SC", sans-serif;
    font-size: 8.5pt;
    color: #8a8f98;
    padding-bottom: 3mm;
  }
  @bottom-center {
    content: "第 " counter(page) " 页 / 共 " counter(pages) " 页";
    font-family: "Noto Sans CJK SC", sans-serif;
    font-size: 8.5pt;
    color: #8a8f98;
  }
}

html {
  font-family: "Noto Serif CJK SC", "Songti SC", serif;
  font-size: 10.5pt;
  line-height: 1.75;
  color: #1a1d22;
}

body { margin: 0; }

h1 {
  string-set: doctitle content();
  font-family: "Noto Sans CJK SC", sans-serif;
  font-size: 20pt;
  font-weight: 700;
  text-align: center;
  margin: 0 0 6mm 0;
  letter-spacing: 1px;
}

/* 标题下的元信息（版本号 / 生效日期 / 最近更新） */
h1 + p {
  text-align: center;
  font-family: "Noto Sans CJK SC", sans-serif;
  font-size: 9.5pt;
  color: #5b6270;
  line-height: 1.6;
  margin: 0 0 8mm 0;
  padding-bottom: 5mm;
  border-bottom: 1px solid #d8dde5;
}

h2 {
  font-family: "Noto Sans CJK SC", sans-serif;
  font-size: 14pt;
  font-weight: 700;
  margin: 9mm 0 3.5mm 0;
  padding-left: 3mm;
  border-left: 4px solid #1565c0;
  page-break-after: avoid;
}

h3 {
  font-family: "Noto Sans CJK SC", sans-serif;
  font-size: 11.5pt;
  font-weight: 700;
  margin: 6mm 0 2.5mm 0;
  page-break-after: avoid;
}

/* 不做两端对齐：中英混排时 justify 会把 "PDF""DOCX" 前后的空隙拉得很开，
   正式文件左对齐同样常见，且不会出现难看的字距 */
p { margin: 0 0 2.6mm 0; text-align: left; }

/* 条款编号开头加粗的写法（如 **2.1**）保持原样 */
strong { font-weight: 700; }

ul, ol { margin: 0 0 3mm 0; padding-left: 7mm; }
li { margin-bottom: 1.2mm; }

/* 引用块（重要提示、说明） */
blockquote {
  margin: 4mm 0;
  padding: 3.5mm 5mm;
  background: #f5f7fa;
  border-left: 3px solid #1565c0;
  font-size: 10pt;
}
blockquote p:last-child { margin-bottom: 0; }

/* 表格 */
table {
  width: 100%;
  border-collapse: collapse;
  margin: 3mm 0 4mm 0;
  font-family: "Noto Sans CJK SC", sans-serif;
  font-size: 9pt;
  line-height: 1.55;
}
th, td {
  border: 0.6pt solid #c9d0da;
  padding: 2mm 2.4mm;
  text-align: left;
  vertical-align: top;
}
th {
  background: #eef2f7;
  font-weight: 700;
  /* 表头不换行：否则短列（如"序号"）会被挤成"序/号"两行 */
  white-space: nowrap;
}
td {
  /* 长标识符（READ_EXTERNAL_STORAGE 之类）宁可断词，也不要溢出单元格 */
  word-wrap: break-word;
}
tr { page-break-inside: avoid; }

code {
  font-family: "Noto Sans Mono CJK SC", monospace;
  font-size: 9pt;
  background: #f2f4f7;
  padding: 0 1mm;
  border-radius: 1.5pt;
  word-break: break-all;
}

hr {
  border: none;
  border-top: 1px solid #dde2ea;
  margin: 6mm 0;
}

/* 结尾的斜体说明 */
em { font-style: normal; color: #6b7280; font-size: 9.5pt; }
"""


def convert(md_path):
    src = open(md_path, encoding="utf-8").read()
    html_body = markdown.markdown(
        src,
        extensions=["tables", "fenced_code", "nl2br", "sane_lists"],
        output_format="html5",
    )
    doc = (
        "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
        "<title>%s</title><style>%s</style></head><body>%s</body></html>"
        % (os.path.basename(md_path), CSS, html_body)
    )
    out = os.path.splitext(md_path)[0] + ".pdf"
    HTML(string=doc, base_url=ROOT).write_pdf(out)
    return out


def main():
    args = sys.argv[1:]
    targets = [os.path.abspath(a) for a in args] if args else DEFAULT_DOCS
    for md in targets:
        if not os.path.isfile(md):
            print("跳过（不存在）：%s" % md)
            continue
        pdf = convert(md)
        print("%-38s -> %-40s %8.1f KB" % (
            os.path.basename(md), os.path.basename(pdf), os.path.getsize(pdf) / 1024.0))


if __name__ == "__main__":
    main()
