#!/usr/bin/env python3
"""
生成用于验证渲染/滚动/跳页的测试 PDF（不依赖任何第三方库）。
用法： python3 make_test_pdf.py <输出路径> [页数]
"""
import sys


def build(pages):
    objs = {}

    def content(i):
        lines = [
            "BT /F1 34 Tf 60 760 Td (pdf kan - test page %d) Tj ET" % (i + 1),
            "BT /F1 16 Tf 60 700 Td (This page is generated to verify PdfPageView.) Tj ET",
            "BT /F1 14 Tf 60 670 Td (Scroll, pinch-zoom, jump-to-page and night mode.) Tj ET",
            "1 0 0 RG 2 w 60 600 m 535 600 l S",
        ]
        y = 560
        for k in range(1, 21):
            lines.append("BT /F1 12 Tf 60 %d Td (line %02d  -  the quick brown fox jumps over the lazy dog 0123456789) Tj ET"
                         % (y, k))
            y -= 24
        lines.append("0 0 1 rg 60 60 120 60 re f")
        lines.append("1 0 0 rg 200 60 120 60 re f")
        lines.append("0 0.6 0 rg 340 60 120 60 re f")
        lines.append("BT /F1 11 Tf 60 40 Td (page %d of %d) Tj ET" % (i + 1, pages))
        return "\n".join(lines).encode("latin-1")

    # 对象编号：1 catalog, 2 pages, 3 font, 然后每页 2 个对象
    kids = []
    next_id = 4
    for i in range(pages):
        page_id = next_id
        cont_id = next_id + 1
        next_id += 2
        kids.append(page_id)
        objs[page_id] = ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                         "/Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R >>" % cont_id)
        data = content(i)
        objs[cont_id] = ("<< /Length %d >>\nstream\n" % len(data)).encode("latin-1") + data + b"\nendstream"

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
    path = sys.argv[1] if len(sys.argv) > 1 else "test.pdf"
    n = int(sys.argv[2]) if len(sys.argv) > 2 else 5
    with open(path, "wb") as f:
        f.write(build(n))
    print("written:", path, "pages:", n)
