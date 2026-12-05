package com.QingYue.viewer;

import android.graphics.Bitmap;
import android.util.SparseArray;

/**
 * 页面总览的缩略图缓存（v2.6.7 从 PageOverviewView 抽出来）。
 *
 * 抽出来的理由不只是"少写几行"：这里的淘汰规则曾经有过一个很隐蔽的 bug ——
 * 上限写死 20，而一屏能放 20+ 张，淘汰又是删"页码最小的"，正好把最上面一排反复删掉，
 * 屏幕上看就是「上排一直空白」（v2.6.5 修）。
 *
 * 现在它是一个不依赖 View 的纯数据结构，可以用探针直接验淘汰策略
 * （见 tools/probe/ThumbCacheProbe），以后改这里不用靠肉眼盯屏幕。
 *
 * 注意：**不调 Bitmap.recycle()**。这些位图可能还被上一帧的显示列表引用着，
 * 提前回收会在渲染线程抛 "trying to use a recycled bitmap"；丢掉引用交给 GC 即可。
 */
final class ThumbCache {

    /** 上限的兜底值：至少留一屏 + 两圈余量（按可见数量还会再放大）。 */
    private static final int MIN_LIMIT = 24;
    private static final int MAX_LIMIT = 48;

    private final SparseArray<Bitmap> ready = new SparseArray<Bitmap>();
    private final SparseArray<Boolean> loading = new SparseArray<Boolean>();

    Bitmap get(int index) {
        return ready.get(index);
    }

    boolean isLoading(int index) {
        return loading.get(index) != null;
    }

    /** 还没图、也没在排队时才需要发起请求。 */
    boolean needsRequest(int index) {
        return ready.get(index) == null && loading.get(index) == null;
    }

    void markLoading(int index) {
        loading.put(index, Boolean.TRUE);
    }

    void clearLoading(int index) {
        loading.remove(index);
    }

    void put(int index, Bitmap bmp) {
        if (bmp == null) return;
        ready.put(index, bmp);
    }

    void clear() {
        ready.clear();
        loading.clear();
    }

    /**
     * 只保留 [from, to] 以内的缩略图；数量超过 limit 时淘汰**离窗口中心最远**的。
     *
     * 这里一定要按距离淘汰，不能按 key 大小 —— 页码当 key 时"删最小的"等价于
     * "总删最上面一排"，一屏格子数一旦超过上限就会把可见内容反复删掉重建。
     */
    void evict(int from, int to, int limit) {
        for (int k = ready.size() - 1; k >= 0; k--) {
            int idx = ready.keyAt(k);
            if (idx < from || idx > to) ready.removeAt(k);
        }
        int center = (from + to) / 2;
        while (ready.size() > limit) {
            int victim = -1;
            int worst = -1;
            for (int k = 0; k < ready.size(); k++) {
                int idx = ready.keyAt(k);
                int dist = Math.abs(idx - center);
                if (dist > worst) {
                    worst = dist;
                    victim = idx;
                }
            }
            if (victim < 0) break;
            ready.remove(victim);
        }
    }

    /** 给定可见范围，算这次应该用的缓存上限。 */
    static int limitFor(int firstVisible, int lastVisible, int columns) {
        int visible = Math.max(0, lastVisible - firstVisible + 1);
        return Math.min(MAX_LIMIT, Math.max(MIN_LIMIT, visible + 2 * columns * 2));
    }

    int size() {
        return ready.size();
    }
}
