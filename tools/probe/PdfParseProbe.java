package com.QingYue.viewer.probe;

import com.QingYue.viewer.PdfLinks;

import java.io.File;
import java.util.List;

/**
 * PDF 解析与链接提取的回归探针（v2.9）。
 *
 * <p>钉住两件事：</p>
 * <ol>
 *   <li><b>能不能从真实文件里读出链接</b> —— 传统 xref 表、xref stream + 对象流
 *       两条路径都要通；坏文件必须返回 null 而不是抛异常（链接是锦上添花，
 *       不能因为解析失败影响打开文档）。</li>
 *   <li><b>坐标换算对不对</b> —— CropBox 有偏移时要减掉原点，/Rotate 90 时矩形要跟着转。
 *       这两个错一个，表现都是「点链接跳错位置」，而肉眼很难看出是哪一步错的。</li>
 * </ol>
 *
 * <p>样本由 {@code tools/bench/make_samples.py} 生成，里面的期望值是手算的
 * （不是从实现里反推），所以能真的发现公式错误。</p>
 *
 * <p>纯 {@code java.*}，普通 JVM 直接跑：{@code bash tools/bench/run_pure.sh}。</p>
 */
public final class PdfParseProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.01f;
    }

    private static String fmt(float[] r) {
        if (r == null) return "null";
        return String.format(java.util.Locale.ROOT, "[%.3f, %.3f, %.3f, %.3f]", r[0], r[1], r[2], r[3]);
    }

    public static void main(String[] args) {
        String dir = args.length > 0 ? args[0] : "build/bench-samples";

        // ---------------------------------------------------------- 纯几何
        check("Rotate 归一化：-90 → 3", PdfLinks.normalizeRotate(-90) == 3,
                String.valueOf(PdfLinks.normalizeRotate(-90)));
        check("Rotate 归一化：450 → 1", PdfLinks.normalizeRotate(450) == 1,
                String.valueOf(PdfLinks.normalizeRotate(450)));
        check("Rotate 归一化：0 → 0", PdfLinks.normalizeRotate(0) == 0, null);

        // 矩形 [0.1,0.2]-[0.3,0.4] 四个角度，手算的期望值
        float[] r90 = PdfLinks.rotateRect(0.1f, 0.2f, 0.3f, 0.4f, 1);
        check("90° 旋转 [0.1,0.2,0.3,0.4] → [0.6,0.1,0.8,0.3]",
                near(r90[0], 0.6f) && near(r90[1], 0.1f) && near(r90[2], 0.8f) && near(r90[3], 0.3f),
                fmt(r90));
        float[] r180 = PdfLinks.rotateRect(0.1f, 0.2f, 0.3f, 0.4f, 2);
        check("180° 旋转 → [0.7,0.6,0.9,0.8]",
                near(r180[0], 0.7f) && near(r180[1], 0.6f) && near(r180[2], 0.9f) && near(r180[3], 0.8f),
                fmt(r180));
        float[] r270 = PdfLinks.rotateRect(0.1f, 0.2f, 0.3f, 0.4f, 3);
        check("270° 旋转 → [0.2,0.7,0.4,0.9]",
                near(r270[0], 0.2f) && near(r270[1], 0.7f) && near(r270[2], 0.4f) && near(r270[3], 0.9f),
                fmt(r270));

        // CropBox 偏移：MediaBox [0 0 612 792]、CropBox [36 36 576 756]
        // 链接 [100 600 300 700] → l=(100-36)/540, t=(756-700)/720
        float[] crop = PdfLinks.normalizeRect(
                new double[]{100, 600, 300, 700},
                new double[]{36, 36, 576, 756}, 0);
        check("CropBox 偏移：左边界 64/540",
                crop != null && near(crop[0], 64f / 540f), fmt(crop));
        check("CropBox 偏移：上边界 56/720",
                crop != null && near(crop[1], 56f / 720f), fmt(crop));
        check("CropBox 偏移：右边界 264/540",
                crop != null && near(crop[2], 264f / 540f), fmt(crop));
        check("CropBox 偏移：下边界 156/720",
                crop != null && near(crop[3], 156f / 720f), fmt(crop));

        // 矩形两点顺序颠倒也要能处理
        float[] swapped = PdfLinks.normalizeRect(
                new double[]{300, 700, 100, 600},
                new double[]{0, 0, 612, 792}, 0);
        check("矩形两点顺序颠倒结果一致", swapped != null && near(swapped[0], 100f / 612f), fmt(swapped));

        // 退化：宽为 0
        check("零宽矩形返回 null", PdfLinks.normalizeRect(
                new double[]{10, 10, 10, 100}, new double[]{0, 0, 0, 100}, 0) == null, null);

        // ---------------------------------------------------------- 文件解析
        PdfLinks three = PdfLinks.load(new File(dir, "pdf-links.pdf"));
        check("pdf-links.pdf 能解析", three != null, null);
        if (three != null) {
            check("页数 = 3", three.pageCount() == 3, String.valueOf(three.pageCount()));
            List<PdfLinks.Link> p0 = three.linksOn(0);
            check("第 1 页有 2 条链接", p0.size() == 2, String.valueOf(p0.size()));
            if (p0.size() == 2) {
                PdfLinks.Link a = p0.get(0);
                check("链接 1 目标 = 第 2 页", a.target == 1, String.valueOf(a.target));
                check("链接 1 矩形 left≈0.119", near(a.left, 0.1185f), fmt(new float[]{a.left, a.top, a.right, a.bottom}));
                check("链接 1 矩形 bottom≈0.217", near(a.bottom, 0.2167f), String.valueOf(a.bottom));
                PdfLinks.Link b = p0.get(1);
                check("链接 2（/A /GoTo 写法）目标 = 第 3 页", b.target == 2, String.valueOf(b.target));
                check("链接 2 矩形 top≈0.356", near(b.top, 0.3556f), String.valueOf(b.top));
            }
            check("第 2、3 页没有链接",
                    three.linksOn(1).isEmpty() && three.linksOn(2).isEmpty(), null);
            check("命中：点在第一个框里 → 第 2 页", three.targetAt(0, 0.30f, 0.10f) == 1,
                    String.valueOf(three.targetAt(0, 0.30f, 0.10f)));
            check("命中：点在第二个框里 → 第 3 页", three.targetAt(0, 0.30f, 0.40f) == 2,
                    String.valueOf(three.targetAt(0, 0.30f, 0.40f)));
            check("未命中：空白处 → -1", three.targetAt(0, 0.90f, 0.50f) == -1,
                    String.valueOf(three.targetAt(0, 0.90f, 0.50f)));
        }

        // 旋转版：第 1 页 /Rotate 90，原矩形 [100 600 300 700]
        // 归一化 [0.163,0.116,0.490,0.242] → 旋转后 [0.758,0.163,0.884,0.490]
        PdfLinks rot = PdfLinks.load(new File(dir, "pdf-links-rotated.pdf"));
        check("pdf-links-rotated.pdf 能解析", rot != null, null);
        if (rot != null) {
            check("旋转版页数 = 2", rot.pageCount() == 2, String.valueOf(rot.pageCount()));
            List<PdfLinks.Link> p0 = rot.linksOn(0);
            check("旋转版第 1 页有 1 条链接", p0.size() == 1, String.valueOf(p0.size()));
            if (p0.size() == 1) {
                PdfLinks.Link a = p0.get(0);
                float[] got = new float[]{a.left, a.top, a.right, a.bottom};
                check("90° 后 left≈0.758", near(a.left, 0.7576f), fmt(got));
                check("90° 后 right≈0.884", near(a.right, 0.8838f), fmt(got));
                check("90° 后 top≈0.163", near(a.top, 0.1634f), fmt(got));
                check("90° 后 bottom≈0.490", near(a.bottom, 0.4902f), fmt(got));
            }
            check("旋转后原位不再命中", rot.targetAt(0, 0.30f, 0.15f) == -1,
                    String.valueOf(rot.targetAt(0, 0.30f, 0.15f)));
            check("旋转后新位置命中 → 第 2 页", rot.targetAt(0, 0.82f, 0.30f) == 1,
                    String.valueOf(rot.targetAt(0, 0.82f, 0.30f)));
        }

        // xref stream + 对象流：链接注解在 /ObjStm 里
        PdfLinks xs = PdfLinks.load(new File(dir, "pdf-links-xrefstream.pdf"));
        check("pdf-links-xrefstream.pdf 能解析（xref stream + 对象流）", xs != null, null);
        if (xs != null) {
            check("xrefstream 版页数 = 2", xs.pageCount() == 2, String.valueOf(xs.pageCount()));
            List<PdfLinks.Link> p0 = xs.linksOn(0);
            check("xrefstream 版第 1 页有 1 条链接", p0.size() == 1, String.valueOf(p0.size()));
            if (p0.size() == 1) {
                check("xrefstream 版目标 = 第 2 页", p0.get(0).target == 1,
                        String.valueOf(p0.get(0).target));
                check("xrefstream 版矩形 left≈0.163", near(p0.get(0).left, 100f / 612f),
                        String.valueOf(p0.get(0).left));
            }
        }

        // ---------------------------------------------------------- 坏文件
        check("截断的 PDF 返回 null（不抛异常）",
                PdfLinks.load(new File(dir, "broken/pdf-links-truncated.pdf")) == null, null);
        check("非 PDF 文件返回 null",
                PdfLinks.load(new File(dir, "broken/garbage.docx")) == null, null);
        check("空文件返回 null", PdfLinks.load(new File(dir, "broken/empty.epub")) == null, null);
        // 这两个是「畸形结构不能把解析器搞崩」的回归：v2.9.0 之前
        // Parser.parse 没有深度上限、readLong 失败还会把指针推过 '-'。
        check("200 层嵌套的 /Annots 不崩溃", PdfLinks.load(
                new File(dir, "broken/pdf-deep-nest.pdf")) == null, null);
        check("字典里有孤立 '-' 不崩溃", PdfLinks.load(
                new File(dir, "broken/pdf-lonely-dash.pdf")) == null, null);
        check("不存在的文件返回 null",
                PdfLinks.load(new File(dir, "no-such-file.pdf")) == null, null);

        System.out.println(failed == 0 ? "PDF_PARSE_RESULT=OK" : "PDF_PARSE_RESULT=FAIL(" + failed + ")");
        if (failed != 0) System.exit(1);
    }
}
