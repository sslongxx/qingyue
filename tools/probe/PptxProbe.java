package com.QingYue.viewer.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import com.QingYue.viewer.DocxModel;
import com.QingYue.viewer.PptxLoader;

import java.io.File;
import java.io.FileOutputStream;

/**
 * PPTX 探针：解析出 DocxModel → 打印结构 → 用 DocxView 渲染成 PNG。
 *
 * 用法： run_probe.sh ...PptxProbe <in.pptx> <outPrefix> [宽=1080] [高=1400] [切片=3]
 */
public final class PptxProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            say("USAGE: PptxProbe <in.pptx> <outPrefix> [width] [height] [slices]");
            System.exit(1);
        }
        File in = new File(args[0]);
        String prefix = args[1];
        int width = args.length > 2 ? Integer.parseInt(args[2]) : 1080;
        int height = args.length > 3 ? Integer.parseInt(args[3]) : 1400;
        int slices = args.length > 4 ? Integer.parseInt(args[4]) : 3;

        long t0 = System.currentTimeMillis();
        DocxModel m = PptxLoader.load(in);
        long t1 = System.currentTimeMillis();
        say("PARSE_MS=" + (t1 - t0) + " blocks=" + m.blocks.size());
        int imgs = 0;
        for (DocxModel.Block b : m.blocks) {
            if (b instanceof DocxModel.Para) {
                DocxModel.Para p = (DocxModel.Para) b;
                for (DocxModel.Run r : p.runs) if (r.image != null) imgs++;
            }
        }
        say("IMAGES=" + imgs);
        java.util.List<DocxModel.Para> paras = m.flattenParas();
        say("PARAS=" + paras.size());
        for (int i = 0; i < Math.min(20, paras.size()); i++) {
            DocxModel.Para p = paras.get(i);
            StringBuilder sb = new StringBuilder();
            boolean bold = false;
            for (DocxModel.Run r : p.runs) {
                if (r.image != null) sb.append("[IMG]");
                else if (r.text != null) sb.append(r.text);
                if (r.bold) bold = true;
            }
            say("P" + i + (bold ? " [b]" : "") + (p.marker != null ? " [" + p.marker.trim() + "]" : "")
                    + " |" + sb + "|");
        }

        Context ctx = Boot.context();
        ProbeDocxView v = new ProbeDocxView(ctx);
        v.setDocument(m);
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, width, height);
        float total = v.totalContentHeight();
        say("TOTAL_H=" + (int) total);
        float max = Math.max(0f, total - height);
        for (int i = 0; i < slices; i++) {
            float y = slices <= 1 ? 0 : max * i / (slices - 1);
            v.scrollToY(y);
            Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0xFFFFFFFF);
            v.draw(new Canvas(bmp));
            File out = new File(prefix + "_" + i + ".png");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 95, fos);
            fos.close();
            say("IMG " + out.getName() + " " + out.length() + "B y=" + (int) y);
            bmp.recycle();
        }
        say("PPTX_PROBE_RESULT=OK");
        System.exit(0);
    }
}
