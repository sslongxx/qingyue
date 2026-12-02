package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import com.QingYue.viewer.FastScrollGeometry;
import com.QingYue.viewer.FastScrollPainter;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 右侧快速滚动条的**绘制**探针：直接把 {@link FastScrollPainter} 画到 Bitmap 上输出 PNG。
 *
 * 为什么不用 PdfViewProbe 那套「实例化真实 View」：这台机器上 View 初始化拿不到
 * window 服务，会 SIGKILL（见 NOTES 坑 39）。滚动条的绘制本来就被抽成了不依赖 View 的类，
 * 所以这里只给几何 + Canvas，就能看到成品长什么样——日间/夜间、空闲/拖动、进度两端都出一张。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.FastScrollPaintProbe [输出目录=/tmp/fastbar]
 */
public final class FastScrollPaintProbe {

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
                // 换下一个候选
            }
        }
        return Typeface.DEFAULT;
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "/tmp/fastbar");
        if (!outDir.exists() && !outDir.mkdirs()) {
            System.out.println("无法创建输出目录: " + outDir);
            System.exit(1);
        }

        Typeface typeface = tf();
        System.out.println("字体: " + typeface);

        render(outDir, "day_idle", 400, 800, false, 0f, false, "1 / 60", typeface);
        render(outDir, "day_drag_mid", 400, 800, false, 0.45f, true, "27 / 60", typeface);
        render(outDir, "day_drag_top", 400, 800, false, 0f, true, "1 / 60", typeface);
        render(outDir, "night_drag_bottom", 400, 800, true, 1f, true, "60 / 60", typeface);
        render(outDir, "narrow_percent", 240, 800, false, 0.62f, true, null, typeface);

        System.out.println("FAST_SCROLL_PAINT_PROBE_RESULT=OK  -> " + outDir.getAbsolutePath());
        System.exit(0);
    }

    /**
     * 画一张：先铺「一页纸」，再把滚动条按给定进度画上去。
     *
     * @param label null 表示走百分比兜底
     */
    private static void render(File dir, String name, int w, int h,
                               boolean night, float progress, boolean dragging,
                               String label, Typeface typeface) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        // 背景：模拟一页内容（夜里是深底浅字）
        c.drawColor(night ? 0xFF15171A : 0xFFFFFFFF);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setTypeface(typeface);
        bg.setTextSize(w / 26f);
        bg.setColor(night ? 0xFFD5D8DC : 0xFF202020);
        float y = h * 0.06f;
        for (int i = 0; i < 18; i++) {
            c.drawText("正文示例 line " + (i + 1), w * 0.06f, y, bg);
            y += h * 0.05f;
        }

        float density = w / 400f;          // 按屏幕宽度模拟 dp
        float trackTop = h * 0.10f;        // 顶栏高度
        float trackH = h - trackTop - 8 * density;
        float minThumb = 40 * density;
        float thumbH = FastScrollGeometry.thumbHeight(h, h * 12f, trackH, minThumb);
        float thumbTop = FastScrollGeometry.thumbTop(progress, trackTop, trackH, thumbH);
        float alpha = dragging ? 1f : 0.35f;

        FastScrollPainter painter = new FastScrollPainter();
        painter.setTypeface(typeface);
        painter.draw(c, w, h, trackTop, trackH, thumbTop, thumbH, density,
                dragging, night, alpha, FastScrollPainter.labelFor(label, progress));

        File out = new File(dir, name + ".png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        bmp.recycle();
        System.out.println("  " + out.getName() + "  " + w + "x" + h
                + "  progress=" + progress + " thumbH=" + (int) thumbH + " thumbTop=" + (int) thumbTop
                + (dragging ? "  [拖动+气泡]" : "  [静置]"));
    }
}
