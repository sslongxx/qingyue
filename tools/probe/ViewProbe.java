package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * 最小可行性实验：app_process 里能否 headless 地 measure/layout/draw 一个 View
 * 以及能否创建 StaticLayout。逐步定位 SIGKILL 出在哪一步。
 */
public final class ViewProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        int width = 600;
        int height = 260;
        String prefix = args.length > 0 ? args[0] : "/sdcard/Download/viewprobe";

        if (Looper.myLooper() == null) Looper.prepareMainLooper();
        say("STEP 1 Looper ok");

        Context ctx = Boot.context();
        say("STEP 2 context=" + ctx + "（含 Typeface.init()）");

        TextPaint tp = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        tp.setTextSize(30);
        StaticLayout sl = StaticLayout.Builder
                .obtain("StaticLayout 测试 Chinese text wrapping 1234567890",
                        0, "StaticLayout 测试 Chinese text wrapping 1234567890".length(), tp, 400)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build();
        say("STEP 3 StaticLayout ok height=" + sl.getHeight());

        TextView tv = new TextView(ctx);
        tv.setText("TextView 测试");
        tv.setTextSize(24);
        say("STEP 4 TextView created");

        tv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        tv.layout(0, 0, width, height);
        say("STEP 5 measure/layout ok " + tv.getWidth() + "x" + tv.getHeight());

        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFFFFFFF);
        Canvas c = new Canvas(bmp);
        say("STEP 6 bitmap+canvas ok");

        tv.draw(c);
        say("STEP 7 view.draw ok");

        c.save();
        c.translate(20, 120);
        sl.draw(c);
        c.restore();
        say("STEP 8 staticlayout.draw ok");

        File out = new File(prefix + ".png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 90, fos);
        fos.close();
        say("STEP 9 wrote " + out.getAbsolutePath() + " " + out.length() + "B");
        say("VIEW_PROBE_RESULT=OK");
        System.exit(0);
    }
}
