package com.QingYue.viewer.probe;

import com.QingYue.viewer.PdfOutline;

import java.io.File;
import java.util.List;

/** PDF 内置大纲解析回归（v2.13.0，第 13 组）。 */
public final class PdfOutlineProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        File samples = new File(args.length > 0 ? args[0] : "build/bench-samples");
        File pdf = new File(samples, "pdf-outline.pdf");
        List<PdfOutline.Entry> list = PdfOutline.load(pdf);
        check("条目数 = 5", list.size() == 5, "size=" + list.size());
        if (list.size() == 5) {
            expect(list.get(0), "第一章 开始", 0, 0);
            expect(list.get(1), "Chapter 2", 0, 1);
            expect(list.get(2), "Section 2.1", 1, 1);
            expect(list.get(3), "第三章", 0, 2);
            expect(list.get(4), "Cover", 0, 0);
        }
        check("没有大纲的 PDF 返回空列表",
                PdfOutline.load(new File(samples, "pdf-links.pdf")).isEmpty(), null);
        check("不存在的文件返回空列表",
                PdfOutline.load(new File(samples, "no-such-file.pdf")).isEmpty(), null);

        System.out.println();
        if (failed == 0) {
            System.out.println("PDF_OUTLINE_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("PDF_OUTLINE_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }

    private static void expect(PdfOutline.Entry e, String title, int depth, int page) {
        check("条目「" + title + "」层级/页码",
                title.equals(e.title) && e.depth == depth && e.page == page,
                "got title=" + e.title + " depth=" + e.depth + " page=" + e.page);
    }
}
