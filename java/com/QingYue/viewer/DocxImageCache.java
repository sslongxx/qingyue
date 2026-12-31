package com.QingYue.viewer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DOCX 图片解码缓存（v2.12.1 从 DocxView 抽出）。
 *
 * <p>按「同一个 byte[] 引用 + 同一个采样倍数」缓存位图，accessOrder 淘汰，
 * 预算 48 MB（与 PDF 页缓存同量级）。图片头宽高单独缓存且用引用身份比较，
 * 只读文件头不解码整张图，排版时估算采样倍数用。</p>
 */
final class DocxImageCache {

    private static final long MAX_BYTES = 48L * 1024 * 1024;

    private static final class Key {
        final byte[] data;
        final int sample;

        Key(byte[] data, int sample) {
            this.data = data;
            this.sample = sample;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return k.data == data && k.sample == sample;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(data) * 31 + sample;
        }
    }

    private final Map<Key, Bitmap> cache =
            new LinkedHashMap<Key, Bitmap>(16, 0.75f, true);
    private final Map<byte[], int[]> bounds = new IdentityHashMap<byte[], int[]>();

    void clear() {
        cache.clear();
        bounds.clear();
    }

    boolean contains(byte[] data, int sample) {
        return data != null && cache.containsKey(new Key(data, sample));
    }

    /** 只读图片头拿原始宽高；解析失败返回 {0,0}（采样倍数会退化为 1）。 */
    int[] bounds(byte[] data) {
        int[] b = bounds.get(data);
        if (b != null) return b;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable ignored) {
        }
        b = new int[]{o.outWidth, o.outHeight};
        bounds.put(data, b);
        return b;
    }

    /** 绘制时按需解码（同一张图 + 同一采样倍数只解一次）。 */
    Bitmap imageFor(byte[] data, int sample) {
        if (data == null) return null;
        Key key = new Key(data, sample);
        Bitmap cached = cache.get(key);
        if (cached != null) return cached;
        Bitmap bmp;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = Math.max(1, sample);
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Throwable t) {
            return null;                 // 坏图 / OOM：这一张不画，不影响整页
        }
        if (bmp != null) {
            cache.put(key, bmp);
            trim();
        }
        return bmp;
    }

    /** 按字节预算淘汰最久未使用的位图（accessOrder 的迭代顺序就是使用顺序）。 */
    void trim() {
        if (cache.isEmpty()) return;
        long total = 0;
        for (Bitmap b : cache.values()) total += bitmapBytes(b);
        if (total <= MAX_BYTES) return;
        Iterator<Map.Entry<Key, Bitmap>> it = cache.entrySet().iterator();
        while (it.hasNext() && total > MAX_BYTES) {
            if (cache.size() <= 1) break;   // 正在画的那张不淘汰
            Map.Entry<Key, Bitmap> e = it.next();
            total -= bitmapBytes(e.getValue());
            it.remove();
        }
    }

    private static long bitmapBytes(Bitmap b) {
        try {
            return b.getAllocationByteCount();
        } catch (Throwable t) {
            return (long) b.getWidth() * b.getHeight() * 4;
        }
    }
}
