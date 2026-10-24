package com.sslongxxpdf.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * 字体装载方式探针：app_process 下默认字体为空，任何文字绘制都会 abort。
 * 每种模式需要独立进程（断言会直接杀掉进程），用参数选择：
 *
 *   file         只用 createFromFile 得到的字体，不碰默认字体
 *   setdefault   先 createFromFile，再用 Typeface.setDefault() 设为默认
 *   preinstalled 先 SystemFonts.getSystemPreinstalledFontConfig() 再 Typeface.init()
 */
public final class FontProbe {

    private static final String[] CANDIDATES = {
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/NotoSansSC-Regular.otf",
            "/system/fonts/NotoSansCJKsc-Regular.otf",
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/DroidSansFallback.ttf",
    };

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "file";
        String outPath = args.length > 1 ? args[1] : "/sdcard/Download/fontprobe.png";

        Boot.context();
        say("MODE=" + mode);

        String fontPath = null;
        for (String c : CANDIDATES) {
            if (new File(c).exists()) {
                fontPath = c;
                break;
            }
        }
        say("FONT_FILE=" + fontPath);

        Typeface tf = null;
        if ("setdefault".equals(mode) || "file".equals(mode)) {
            if (fontPath != null) {
                tf = Typeface.createFromFile(fontPath);
                say("createFromFile ok -> " + tf);
            }
        }
        if ("setdefault".equals(mode) && tf != null) {
            Method m = Typeface.class.getMethod("setDefault", Typeface.class);
            m.invoke(null, tf);
            say("setDefault ok");
        }
        if ("preinstalled".equals(mode)) {
            Class<?> sf = Class.forName("android.graphics.fonts.SystemFonts");
            Object cfg = sf.getMethod("getSystemPreinstalledFontConfig").invoke(null);
            say("getSystemPreinstalledFontConfig -> " + cfg);
            Typeface.class.getMethod("init").invoke(null);
            say("Typeface.init ok");
        }

        int w = 700;
        int h = 260;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFFFFFFF);
        Canvas c = new Canvas(bmp);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(28);
        p.setColor(0xFF000000);
        if (tf != null) p.setTypeface(tf);
        c.drawText("drawText 中文测试 ABC 123", 20, 40, p);
        say("drawText ok");

        TextPaint tp = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        tp.setTextSize(26);
        tp.setColor(0xFF1040A0);
        if (tf != null) tp.setTypeface(tf);
        String text = "StaticLayout 自动换行测试：这是一段比较长的中文，用来观察行尾断行是否正确。Tail english words wrap.";
        StaticLayout sl = StaticLayout.Builder.obtain(text, 0, text.length(), tp, w - 40)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build();
        c.save();
        c.translate(20, 70);
        sl.draw(c);
        c.restore();
        say("StaticLayout ok height=" + sl.getHeight());

        FileOutputStream fos = new FileOutputStream(outPath);
        bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
        fos.close();
        say("WROTE=" + outPath + " " + new File(outPath).length() + "B");
        say("FONT_PROBE_RESULT=OK");
        System.exit(0);
    }
}
