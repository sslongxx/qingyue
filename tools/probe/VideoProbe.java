package com.sslongxxpdf.viewer.probe;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 视频抽帧探针（内存友好版）：每个进程只处理一帧，
 * 避免大录屏把 app_process 压到 OOM（多帧版实测被 SIGKILL）。
 *
 * 用法：
 *   仅看元信息： run_probe.sh ...VideoProbe <in.mp4>
 *   抽单帧    ： run_probe.sh ...VideoProbe <in.mp4> <out.png> <tMs> [宽度]
 */
public final class VideoProbe {

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();   // 关键：进程被 kill 时已打印内容不丢
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: VideoProbe <in.mp4> [out.png tMs [width]]");
            return;
        }
        File in = new File(args[0]);
        say("VIDEO=" + in.getAbsolutePath() + " exists=" + in.exists() + " size=" + in.length());

        MediaMetadataRetriever r = new MediaMetadataRetriever();
        r.setDataSource(in.getAbsolutePath());
        String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
        String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
        String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
        String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
        say("DURATION_MS=" + dur + " SIZE=" + w + "x" + h + " ROT=" + rot);

        if (args.length < 3) {
            say("INFO_ONLY=OK");
            r.release();
            return;
        }

        File out = new File(args[1]);
        long tMs = Long.parseLong(args[2]);
        int width = args.length > 3 ? Integer.parseInt(args[3]) : 600;

        Bitmap f = r.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        if (f == null) {
            say("FRAME_NULL t=" + tMs);
            r.release();
            return;
        }
        say("RAW=" + f.getWidth() + "x" + f.getHeight());

        Bitmap s = f;
        if (width > 0 && f.getWidth() > width) {
            s = Bitmap.createScaledBitmap(f, width,
                    Math.max(1, (int) ((long) f.getHeight() * width / f.getWidth())), true);
        }
        FileOutputStream fos = new FileOutputStream(out);
        s.compress(Bitmap.CompressFormat.PNG, 90, fos);
        fos.flush();
        fos.close();
        say("WROTE=" + out.getAbsolutePath() + " " + s.getWidth() + "x" + s.getHeight()
                + " " + out.length() + "B");
        if (s != f) s.recycle();
        f.recycle();
        r.release();
        say("FRAME_RESULT=OK");
    }
}
