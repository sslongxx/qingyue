package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.QingYue.viewer.PageOverviewGeometry;
import com.QingYue.viewer.PageOverviewPainter;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 「页面总览」外观探针：不开界面、不装 App，直接把网格画到 Bitmap 上出 PNG。
 *
 * 为什么要这么干：这台机器上实例化 View 的探针会 SIGKILL（NOTES 坑 39），
 * 但绘制类是纯 Canvas 的，所以样式（间距、描边、页码、夜间配色）可以先看图再定稿。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.PageOverviewPaintProbe [输出目录=/tmp/overview]
 */
public final class PageOverviewPaintProbe {

    private static Typeface tf() {
        String[] cands = {
                "/system/fonts/NotoSansCJK-Regular.ttc",
                "/system/fonts/Roboto-Regular.ttf",
                "/system/fonts/DroidSans.ttf",
        };
        for (String p : cands) {
            try {
                if (new File(p).exists()) return Typeface.createFromFile(p);
            } catch (Throwable ignored) {
                // 换下一个
            }
        }
        return Typeface.DEFAULT;
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 && !args[0].startsWith("pdf=") ? args[0] : "/tmp/overview");
        if (!outDir.exists() && !outDir.mkdirs()) {
            System.out.println("无法创建目录: " + outDir);
            System.exit(1);
        }
        Typeface typeface = tf();
        System.out.println("字体: " + typeface);

        // pdf=<文件> 模式：用真实 PDF 的缩略图出图，看的是「真容」而不是假页
        for (String a : args) {
            if (a.startsWith("pdf=")) {
                renderReal(outDir, new File(a.substring(4)), typeface);
                System.out.println("PAGE_OVERVIEW_PAINT_PROBE_RESULT=OK -> " + outDir.getAbsolutePath());
                System.exit(0);
            }
        }

        final int W = 1080;
        final int H = 1920;
        final float density = 3f;
        final int pages = 115;
        final float aspect = 841f / 595f;

        // 日间、当前页在第 27 页，前几行有图、后面还在加载
        render(outDir, "day", W, H, density, pages, aspect, 26, false, typeface, 26, 12);
        // 夜间
        render(outDir, "night", W, H, density, pages, aspect, 26, true, typeface, 26, 12);
        // 刚打开、几乎都没加载出来（看占位块长什么样）
        render(outDir, "loading", W, H, density, pages, aspect, 26, false, typeface, 0, 0);
        // 一屏放得下的小文档（3 页）
        renderSmall(outDir, "few", W, H, density, 3, aspect, 1, typeface);

        System.out.println("PAGE_OVERVIEW_PAINT_PROBE_RESULT=OK -> " + outDir.getAbsolutePath());
        System.exit(0);
    }

    private static void render(File dir, String name, int w, int h, float density,
                               int pages, float aspect, int current, boolean night,
                               Typeface typeface, int loadedFrom, int loadedCount) throws Exception {
        final PageOverviewGeometry g = new PageOverviewGeometry(
                w, h, 56 * density, 16 * density, 12 * density, 24 * density,
                10 * density, 16 * density, 22 * density, aspect, 78 * density);
        final PageOverviewPainter painter = new PageOverviewPainter();
        painter.setTypeface(typeface);

        // 造几张假缩略图：白纸 + 几条灰线 + 页码，模拟扫描页
        final java.util.HashMap<Integer, Bitmap> thumbs = new java.util.HashMap<>();
        for (int i = loadedFrom; i < loadedFrom + loadedCount && i < pages; i++) {
            thumbs.put(i, fakePage((int) g.cellW, (int) g.cellH, i + 1, night, typeface));
        }

        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float scroll = g.scrollForIndex(current, pages);
        painter.draw(c, g, scroll, pages, current, night, density,
                new PageOverviewPainter.Thumbs() {
                    @Override
                    public Bitmap thumb(int index) {
                        return thumbs.get(index);
                    }
                },
                "页面总览", "关闭");

        File out = new File(dir, "overview-" + name + ".png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        bmp.recycle();
        for (Bitmap b : thumbs.values()) b.recycle();
        System.out.println("  " + out.getName() + "  列数=" + g.columns
                + "  格=" + (int) g.cellW + "x" + (int) g.cellH
                + "  行高=" + (int) g.rowH + "  scroll=" + (int) scroll);
    }

    /** 一屏放得下的短文档：确认不会出现半个空行、也不会滚。 */
    private static void renderSmall(File dir, String name, int w, int h, float density,
                                    int pages, float aspect, int current, Typeface typeface) throws Exception {
        final PageOverviewGeometry g = new PageOverviewGeometry(
                w, h, 56 * density, 16 * density, 12 * density, 24 * density,
                10 * density, 16 * density, 22 * density, aspect, 78 * density);
        final PageOverviewPainter painter = new PageOverviewPainter();
        painter.setTypeface(typeface);
        final java.util.HashMap<Integer, Bitmap> thumbs = new java.util.HashMap<>();
        for (int i = 0; i < pages; i++) {
            thumbs.put(i, fakePage((int) g.cellW, (int) g.cellH, i + 1, false, typeface));
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        painter.draw(c, g, 0f, pages, current, false, density,
                new PageOverviewPainter.Thumbs() {
                    @Override
                    public Bitmap thumb(int index) {
                        return thumbs.get(index);
                    }
                }, "页面总览", "关闭");
        File out = new File(dir, "overview-" + name + ".png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        bmp.recycle();
        for (Bitmap b : thumbs.values()) b.recycle();
        System.out.println("  " + out.getName() + "  pages=" + pages
                + " maxScroll=" + (int) g.maxScroll(pages) + "（应为 0）");
    }

    /** 用真实 PDF 出图：渲染可见那几行的真缩略图，其余是占位（和打开面板时的真实体验一致）。 */
    private static void renderReal(File dir, File pdf, Typeface typeface) throws Exception {
        final int W = 1080;
        final int H = 1920;
        final float density = 3f;
        final float aspect = 841f / 595f;
        PageOverviewGeometry g = new PageOverviewGeometry(
                W, H, 56 * density, 16 * density, 12 * density, 24 * density,
                12 * density, 16 * density, 22 * density, aspect, 78 * density);

        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(pfd);
        int pages = r.getPageCount();
        int current = Math.min(pages - 1, 26);
        float scroll = g.scrollForIndex(current, pages);
        int first = g.firstVisibleIndex(scroll, pages);
        int last = g.lastVisibleIndex(scroll, pages);

        final java.util.HashMap<Integer, Bitmap> thumbs = new java.util.HashMap<>();
        for (int i = first; i <= last && i < pages; i++) {
            Bitmap b = thumbOf(r, i, (int) g.cellW);
            if (b != null) thumbs.put(i, b);
        }
        System.out.println("  真实缩略图 " + thumbs.size() + " 张（第 " + (first + 1) + "–" + (last + 1)
                + " 页），文档共 " + pages + " 页");

        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        PageOverviewPainter painter = new PageOverviewPainter();
        painter.setTypeface(typeface);
        painter.draw(c, g, scroll, pages, current, false, density,
                new PageOverviewPainter.Thumbs() {
                    @Override
                    public Bitmap thumb(int index) {
                        return thumbs.get(index);
                    }
                }, "页面总览", "关闭");

        File out = new File(dir, "overview-real.png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        bmp.recycle();
        for (Bitmap b : thumbs.values()) b.recycle();
        r.close();
        pfd.close();
        System.out.println("  " + out.getName());
    }

    private static Bitmap thumbOf(PdfRenderer r, int index, int width) {
        Bitmap out = null;
        PdfRenderer.Page p = null;
        try {
            p = r.openPage(index);
            int pw = Math.max(1, p.getWidth());
            int ph = Math.max(1, p.getHeight());
            int h = Math.max(1, Math.round((float) width * ph / pw));
            out = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888);
            out.eraseColor(Color.WHITE);
            p.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        } catch (Throwable t) {
            if (out != null) {
                out.recycle();
                out = null;
            }
        } finally {
            if (p != null) {
                try {
                    p.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    private static Bitmap fakePage(int w, int h, int pageNo, boolean night, Typeface typeface) {        Bitmap bmp = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(night ? 0xFFE9EAEC : 0xFFFFFFFF);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(night ? 0xFF3A3D40 : 0xFF666666);
        p.setTypeface(typeface);
        p.setTextSize(Math.max(10f, w / 8f));
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(String.valueOf(pageNo), w / 2f, h * 0.18f, p);
        // 几条"正文行"
        p.setColor(night ? 0xFFB9BCBF : 0xFFBBBBBB);
        p.setStrokeWidth(Math.max(1f, h * 0.012f));
        for (int i = 0; i < 10; i++) {
            float y = h * 0.30f + i * h * 0.06f;
            c.drawLine(w * 0.14f, y, w * 0.86f, y, p);
        }
        return bmp;
    }
}
