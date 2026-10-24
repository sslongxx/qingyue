#!/usr/bin/env python3
"""
生成一份"页对象缺失"的测试 PDF（不依赖第三方库）。

和 make_test_pdf.py 的唯一区别：页树里仍然列出某一页，但那一页的对象**根本不写进文件**。
这正是现实中"某些 PDF 在 Android 9 上整本打不开"的形态（页树悬空引用）：

  - 新版 PDFium / 百度网盘阅读器：给缺失页返回 0x0 占位页，其余页照常显示；
  - Android 9 的旧 PDFium：FPDF_LoadPage() 返回 nullptr → 调用方抛
    IllegalStateException("cannot load page")。

用来回归 v1.6 的修复（见 NOTES 坑 21）：应用应当只把缺失页显示成占位，不能整本打不开。

用法： python3 make_missing_page_pdf.py <输出路径> [总页数=5] [缺哪一页(0起)=2]
"""
import sys


def build(pages, missing_index):
    objs = {}

    def content(i):
        lines = [
            "BT /F1 28 Tf 60 760 Td (page %d of %d) Tj ET" % (i + 1, pages),
            "BT /F1 14 Tf 60 720 Td (This page exists in the file.) Tj ET",
            "BT /F1 12 Tf 60 690 Td "
            "(If you can read this, the surrounding pages still render.) Tj ET",
            "0.2 0.4 0.9 rg 60 600 200 100 re f",
        ]
        return "\n".join(lines).encode("latin-1")

    next_id = 4
    kids = []
    for i in range(pages):
        page_id = next_id
        cont_id = next_id + 1
        next_id += 2
        kids.append(page_id)
        if i == missing_index:
            # 只登记到页树，不写对象：制造悬空引用
            continue
        objs[page_id] = ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                         "/Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R >>" % cont_id)
        data = content(i)
        objs[cont_id] = ("<< /Length %d >>\nstream\n" % len(data)).encode("latin-1") \
            + data + b"\nendstream"

    objs[1] = "<< /Type /Catalog /Pages 2 0 R >>"
    objs[2] = ("<< /Type /Pages /Kids [%s] /Count %d >>"
               % (" ".join("%d 0 R" % k for k in kids), pages))
    objs[3] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"

    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for oid in sorted(objs):
        offsets[oid] = len(out)
        body = objs[oid]
        if isinstance(body, str):
            body = body.encode("latin-1")
        out += ("%d 0 obj\n" % oid).encode("latin-1") + body + b"\nendobj\n"

    xref_at = len(out)
    max_id = max(objs)
    out += ("xref\n0 %d\n" % (max_id + 1)).encode("latin-1")
    out += b"0000000000 65535 f \n"
    for oid in range(1, max_id + 1):
        if oid in offsets:
            out += ("%010d 00000 n \n" % offsets[oid]).encode("latin-1")
        else:
            out += b"0000000000 65535 f \n"
    out += ("trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"
            % (max_id + 1, xref_at)).encode("latin-1")
    return bytes(out)


if __name__ == "__main__":
    path = sys.argv[1] if len(sys.argv) > 1 else "missing-page.pdf"
    n = int(sys.argv[2]) if len(sys.argv) > 2 else 5
    miss = int(sys.argv[3]) if len(sys.argv) > 3 else 2
    with open(path, "wb") as f:
        f.write(build(n, miss))
    print("written:", path, "pages:", n, "missing page index:", miss)
