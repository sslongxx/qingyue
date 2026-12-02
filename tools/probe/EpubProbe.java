package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.QingYue.viewer.EpubLoader;
import com.QingYue.viewer.TxtView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;

/**
 * EPUB 探针：解析 → 目录 → 用 TxtView 渲染 → 按目录跳章。
 *
 * 用法： run_probe.sh ...EpubProbe <in.epub> <outPrefix> [宽=1080] [高=1400]
 *
 * 产出：
 *   · 控制台打印标题、目录（标题/字符偏移）、正文字数、跳章后的 scrollY；
 *   · 每个目录项渲染一张 <outPrefix>_tocN.png，用来肉眼确认跳转落点。
 */
public final class EpubProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static final class ProbeTxtView extends TxtView {
        static Typeface sTf;

        ProbeTxtView(android.content.Context c) {
            super(c);
        }

        static Typeface tf() {
            if (sTf == null) {
                String[] cands = {"/system/fonts/NotoSansCJK-Regular.ttc",
                        "/system/fonts/Roboto-Regular.ttf", "/system/fonts/DroidSans.ttf"};
                for (String p : cands) {
                    try {
                        if (new File(p).exists()) {
                            sTf = Typeface.createFromFile(p);
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return sTf;
        }

        @Override
        protected Typeface baseTypeface() {
            return tf();
        }

        float scrollPos() {
            return scrollY;
        }
    }

    private static ProbeTxtView view;
    private static EpubLoader.Result result;
    private static String prefix;
    private static int width = 1080;
    private static int height = 1400;
    private static int index;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: EpubProbe <in.epub> <outPrefix> [width] [height]");
            System.exit(1);
        }
        File in = new File(args[0]);
        prefix = args[1];
        if (args.length > 2) width = Integer.parseInt(args[2]);
        if (args.length > 3) height = Integer.parseInt(args[3]);

        File txt = new File("/data/data/com.dsharnessmobile.shell/files/home/epub-probe.txt");
        long t0 = System.currentTimeMillis();
        result = EpubLoader.load(in, txt);
        long ms = System.currentTimeMillis() - t0;
        say("TITLE " + result.title);
        say("CHAPTERS " + result.chapterCount + " CHARS " + result.charCount
                + " PARSE_MS " + ms);
        say("TOC_COUNT " + result.toc.size());
        for (int i = 0; i < result.toc.size(); i++) {
            EpubLoader.Toc t = result.toc.get(i);
            say("TOC " + i + " offset=" + t.charOffset + " label=" + t.label
                    + " href=" + t.href);
        }
        // 看一眼前 200 字，确认标签/实体都清干净了
        RandomAccessFile raf = new RandomAccessFile(txt, "r");
        byte[] head = new byte[(int) Math.min(400, raf.length())];
        raf.readFully(head);
        raf.close();
        say("HEAD " + new String(head, "UTF-8").replace("\n", "⏎"));

        view = new ProbeTxtView(Boot.context());
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
        view.openFile(txt);
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                waitReady(0);
            }
        }, 300);
        Looper.loop();
    }

    private static void waitReady(final int attempt) {
        if (view.isReady()) {
            say("LINES " + view.lineCount());
            index = 0;
            next();
            return;
        }
        if (attempt > 100) {
            say("EPUB_PROBE_RESULT=FAIL(timeout)");
            System.exit(1);
        }
        new Handler(Looper.myLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                waitReady(attempt + 1);
            }
        }, 100);
    }

    private static void next() {
        if (index >= result.toc.size()) {
            say("EPUB_PROBE_RESULT=OK");
            System.exit(0);
        }
        EpubLoader.Toc t = result.toc.get(index);
        view.jumpToCharOffset(t.charOffset);
        say("JUMP " + index + " scrollY=" + (int) view.scrollPos());

        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(0xFFFFFFFF);
        view.draw(new Canvas(bmp));
        try {
            File out = new File(prefix + "_toc" + index + ".png");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
            fos.close();
            say("IMG " + out.getName() + " " + out.length() + "B");
        } catch (Exception e) {
            say("IMG_FAILED " + e);
        }
        bmp.recycle();
        index++;
        next();
    }
}
