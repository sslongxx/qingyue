package com.QingYue.viewer;

import android.graphics.Paint;
import android.graphics.Typeface;

import java.io.File;
import java.io.RandomAccessFile;

/** 折行诊断：直接跑 TxtDocument，并在指定字符串处打印 breakText 的返回值。 */
public final class TxtLineProbe {
    public static void main(String[] args) throws Exception {
        File f = new File(args[0]);
        float width = Float.parseFloat(args[1]);
        float size = Float.parseFloat(args[2]);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Typeface tf = null;
        for (String c : new String[]{"/system/fonts/NotoSansCJK-Regular.ttc",
                "/system/fonts/Roboto-Regular.ttf"}) {
            if (new File(c).exists()) {
                tf = Typeface.createFromFile(c);
                break;
            }
        }
        p.setTypeface(tf);
        p.setTextSize(size);
        TxtDocument d = new TxtDocument(f);
        boolean ok = d.build(p, width, null);
        System.out.println("build=" + ok + " lines=" + d.lineCount());
        for (int i = 0; i < Math.min(10, d.lineCount()); i++) {
            String t = d.lineText(i);
            System.out.println(i + " len=" + t.length() + " |" + t + "|");
        }

        // 读全文，找到"第三段"的字符下标，直接调 breakText
        byte[] b = new byte[(int) f.length()];
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        raf.readFully(b);
        raf.close();
        String all = new String(b, "UTF-8");
        int idx = all.indexOf("第三段");
        System.out.println("idx=" + idx + " width=" + width);
        System.out.println("breakText(p, idx+256) = " + p.breakText(all, idx, Math.min(all.length(), idx + 256), true, width, null));
        System.out.println("breakText(p, idx+4096) = " + p.breakText(all, idx, Math.min(all.length(), idx + 4096), true, width, null));
        System.out.println("measureText 第=" + p.measureText(all, idx, idx + 1)
                + " 三=" + p.measureText(all, idx + 1, idx + 2)
                + " 段=" + p.measureText(all, idx + 2, idx + 3));
        System.out.println("textSize=" + p.getTextSize() + " typeface=" + p.getTypeface());
        System.exit(0);
    }
}
