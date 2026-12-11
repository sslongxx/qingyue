package com.QingYue.viewer;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 PDF 里提取「页面上的链接矩形 → 目标页」。
 *
 * <p>{@code PdfRenderer} 只给位图，不暴露链接，所以这一层自己读结构：
 * 页树（/Pages → /Kids）→ 每页的 /Annots → /Subtype /Link → /Rect + /Dest（或 /A /D）
 * → 目标页的对象引用 → 页号。</p>
 *
 * <p>坐标换算集中在这里，并且**全部归一化到 0..1**（左上原点，屏幕方向）：
 * 点击时只需要把手指位置换算成同一套比例，不用再关心 DPI、缩放、页面尺寸。
 * 换算要处理两件事，各自都有坑：</p>
 *
 * <ul>
 *   <li><b>CropBox</b>：页面显示的是裁剪框，而不是 MediaBox。链接的 /Rect 用的是
 *       用户空间坐标，换算时必须减去裁剪框左下角，否则整页偏移。</li>
 *   <li><b>/Rotate</b>：90 / 180 / 270 度的页面在屏幕上被转过了，链接矩形也要跟着转，
 *       否则点上去位置全错。</li>
 * </ul>
 *
 * <p>失败策略和 {@link PdfObjects} 一致：任何异常都降级成「没有链接」，
 * 绝不因为链接解析影响文档打开。解析不出来的链接直接丢弃，不报错、不弹窗。</p>
 *
 * <p>纯 {@code java.*}，可在 JVM 上测（tools/probe/PdfParseProbe）。</p>
 */
public final class PdfLinks {

    /** 一条链接：归一化矩形（0..1，左上原点）+ 目标页（0 起）。 */
    public static final class Link {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final int target;

        Link(float l, float t, float r, float b, int target) {
            this.left = l;
            this.top = t;
            this.right = r;
            this.bottom = b;
            this.target = target;
        }
    }

    private static final int MAX_TREE_DEPTH = 64;

    private final List<List<Link>> pages = new ArrayList<>();
    private final List<Integer> pageNums = new ArrayList<>();
    private final Map<Integer, Integer> numToIndex = new HashMap<>();
    private final List<double[]> boxes = new ArrayList<>();
    private final List<Integer> rotates = new ArrayList<>();
    /** Catalog 的命名目标表（/Dests），懒解析。 */
    private Map<String, Object> namedDests;
    private PdfObjects doc;

    private PdfLinks() {
    }

    /**
     * 打开并提取。
     *
     * @return 解析不了或没有任何链接时返回 null（调用方据此不显示链接，也不显示"无链接"提示）
     */
    public static PdfLinks load(File f) {
        PdfObjects o = PdfObjects.open(f);
        if (o == null) return null;
        try {
            PdfLinks p = new PdfLinks();
            p.doc = o;
            if (!p.parse(o)) return null;
            p.doc = null;
            int n = 0;
            for (List<Link> ls : p.pages) n += ls.size();
            return n > 0 ? p : null;
        } catch (Throwable t) {
            return null;
        } finally {
            o.close();
        }
    }

    public int pageCount() {
        return pages.size();
    }

    /** 某页的链接（只读，供探针打印）。 */
    public List<Link> linksOn(int page) {
        if (page < 0 || page >= pages.size()) return new ArrayList<>();
        return pages.get(page);
    }

    /**
     * 命中测试：page 页上归一化坐标 (nx, ny) 落在哪条链接里。
     *
     * @return 目标页（0 起）；没命中返回 -1
     */
    public int targetAt(int page, float nx, float ny) {
        if (page < 0 || page >= pages.size()) return -1;
        List<Link> ls = pages.get(page);
        // 后加入的画在上层，命中就取它（和绘制顺序一致）
        for (int i = ls.size() - 1; i >= 0; i--) {
            Link k = ls.get(i);
            if (nx >= k.left && nx <= k.right && ny >= k.top && ny <= k.bottom) return k.target;
        }
        return -1;
    }

    // ---------------------------------------------------------------- 解析

    private boolean parse(PdfObjects o) {
        Map<String, Object> trailer = o.trailer();
        if (trailer == null) return false;
        Map<String, Object> root = o.dict(trailer.get("Root"));
        if (root == null) return false;
        Object pagesObj = root.get("Pages");
        if (pagesObj == null) return false;

        collect(o, pagesObj, null, 0, 0);
        if (pageNums.isEmpty()) return false;

        namedDests = o.dict(root.get("Dests"));

        for (int i = 0; i < pageNums.size(); i++) {
            List<Link> out = new ArrayList<>();
            int num = pageNums.get(i);
            if (num >= 0) {
                Map<String, Object> pd = o.dict(o.get(num));
                if (pd != null) {
                    List<Object> annots = o.array(pd.get("Annots"));
                    if (annots != null) {
                        for (Object a : annots) {
                            addLink(o, a, boxes.get(i), rotates.get(i), out);
                        }
                    }
                }
            }
            pages.add(out);
        }
        return true;
    }

    /** 递归收页：/Kids 下可能是 Pages 也可能是 Page；CropBox / Rotate 沿树继承。 */
    private void collect(PdfObjects o, Object node, double[] crop, int rot, int depth) {
        if (depth > MAX_TREE_DEPTH) return;
        Map<String, Object> d = o.dict(node);
        if (d == null) return;

        double[] inherited = crop;
        double[] ownCrop = o.numbers(d.get("CropBox"), 4);
        if (ownCrop != null) {
            inherited = ownCrop;
        } else {
            double[] media = o.numbers(d.get("MediaBox"), 4);
            if (media != null) inherited = media;
        }
        int ownRot = (int) o.number(d.get("Rotate"), rot);
        int r = normalizeRotate(ownRot);

        List<Object> kids = o.array(d.get("Kids"));
        String type = o.name(d.get("Type"));
        if (kids != null && !"Page".equals(type)) {
            for (Object k : kids) collect(o, k, inherited, r, depth + 1);
            return;
        }
        // 叶子：一页
        int num = node instanceof PdfObjects.Ref ? ((PdfObjects.Ref) node).num : -1;
        if (num >= 0) numToIndex.put(num, pageNums.size());
        pageNums.add(num);
        boxes.add(inherited != null ? inherited : new double[]{0, 0, 612, 792});
        rotates.add(r);
    }

    /** /Rotate 可能是负值或超过 360，统一到 0..3。 */
    public static int normalizeRotate(int deg) {
        int r = deg % 360;
        if (r < 0) r += 360;
        return (r / 90) & 3;
    }

    private void addLink(PdfObjects o, Object annot, double[] crop, int rot, List<Link> out) {
        Map<String, Object> a = o.dict(annot);
        if (a == null) return;
        if (!"Link".equals(o.name(a.get("Subtype")))) return;

        double[] rect = o.numbers(a.get("Rect"), 4);
        if (rect == null) return;

        int target = destPage(o, a.get("Dest"));
        if (target < 0) {
            Map<String, Object> act = o.dict(a.get("A"));
            if (act != null && "GoTo".equals(o.name(act.get("S")))) {
                target = destPage(o, act.get("D"));
            }
        }
        if (target < 0 || target >= pageNums.size()) return;

        float[] box = normalizeRect(rect, crop, rot);
        if (box == null) return;
        out.add(new Link(box[0], box[1], box[2], box[3], target));
    }

    /** /Dest 或 /A /D 的值 → 目标页号；支持数组、命名目标、以及直接给页号的情况。 */
    private int destPage(PdfObjects o, Object dest) {
        if (dest == null) return -1;
        Object d = o.resolve(dest);

        if (d instanceof List) {
            return destPageArray(o, castList(d));
        }
        if (d instanceof PdfObjects.PStr) {
            // 命名目标：查 Catalog /Dests << /name [ ... ] >>
            String key = new String(((PdfObjects.PStr) d).b,
                    java.nio.charset.StandardCharsets.ISO_8859_1);
            return destPageArray(o, namedDest(o, key));
        }
        if (d instanceof PdfObjects.Name) {
            return destPageArray(o, namedDest(o, ((PdfObjects.Name) d).v));
        }
        return -1;
    }

    private int destPageArray(PdfObjects o, List<Object> arr) {
        if (arr == null || arr.isEmpty()) return -1;
        Object first = arr.get(0);
        if (first instanceof PdfObjects.Ref) {
            Integer idx = numToIndex.get(((PdfObjects.Ref) first).num);
            return idx == null ? -1 : idx;
        }
        if (first instanceof Long) {
            int p = (int) (long) (Long) first;
            return (p >= 0 && p < pageNums.size()) ? p : -1;
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> castList(Object o) {
        return (List<Object>) o;
    }

    private List<Object> namedDest(PdfObjects o, String key) {
        if (namedDests == null || key == null) return null;
        Object v = namedDests.get(key);
        if (v == null) return null;
        Map<String, Object> d = o.dict(v);
        if (d != null) return o.array(d.get("D"));
        Object r = o.resolve(v);
        return r instanceof List ? castList(r) : null;
    }

    // ---------------------------------------------------------------- 几何（纯函数，探针直接调）

    /**
     * PDF 矩形（用户空间）→ 归一化矩形（0..1，左上原点），再按 /Rotate 旋转。
     *
     * @param rect {x1,y1,x2,y2}，允许两个角任意顺序
     * @param crop 页面裁剪框 {llx,lly,urx,ury}
     * @param rot  {@link #normalizeRotate(int)} 的结果（0..3）
     * @return {left,top,right,bottom}，都在 0..1；退化（宽或高为 0）返回 null
     */
    public static float[] normalizeRect(double[] rect, double[] crop, int rot) {
        if (rect == null || crop == null) return null;
        double x1 = Math.min(rect[0], rect[2]);
        double x2 = Math.max(rect[0], rect[2]);
        double y1 = Math.min(rect[1], rect[3]);
        double y2 = Math.max(rect[1], rect[3]);
        double cl = Math.min(crop[0], crop[2]);
        double cr = Math.max(crop[0], crop[2]);
        double cb = Math.min(crop[1], crop[3]);
        double ct = Math.max(crop[1], crop[3]);
        double w = cr - cl;
        double h = ct - cb;
        if (w <= 1e-6 || h <= 1e-6) return null;

        float l = clamp01((float) ((x1 - cl) / w));
        float r = clamp01((float) ((x2 - cl) / w));
        // PDF 的 y 向上，屏幕向下：上边取 ct - y2
        float t = clamp01((float) ((ct - y2) / h));
        float b = clamp01((float) ((ct - y1) / h));
        if (r <= l || b <= t) return null;
        return rotateRect(l, t, r, b, rot);
    }

    /**
     * 把归一化矩形按页面旋转角转过 90/180/270 度。
     *
     * <p>顺时针转 90 度时，原左上角跑到右上角，所以 (u,v) → (1-v, u)。
     * 这个映射在归一化坐标里与页面原始宽高无关，也不用管旋转后宽高互换。</p>
     */
    public static float[] rotateRect(float l, float t, float r, float b, int rot) {
        switch (rot & 3) {
            case 1:
                return new float[]{1f - b, l, 1f - t, r};      // 90°
            case 2:
                return new float[]{1f - r, 1f - b, 1f - l, 1f - t};   // 180°
            case 3:
                return new float[]{t, 1f - r, b, 1f - l};      // 270°
            default:
                return new float[]{l, t, r, b};
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
