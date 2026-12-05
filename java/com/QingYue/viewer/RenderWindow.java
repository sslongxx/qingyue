package com.QingYue.viewer;

/**
 * 「这一页现在还值不值得渲染」的判定（v2.3.1）。
 *
 * 背景：PDF 的每一页是在**单线程队列**里渲染的，一页在手机上要 ~300 ms（扫描件更久）。
 * 拖动右侧滚动条时，视口每帧都在换页，每帧又给队列投一两个任务；
 * 从第 1 页滑到第 115 页，队列里就积压了几十页 —— 落点那一页排在最后，
 * 于是「拖到底之后任何一页都要等十几秒」（实测 286 ms/页 × 60 页 ≈ 17 秒）。
 *
 * 解法是**排到这一页时再看一眼视口还在不在它附近**：早就滑过去了就直接丢弃，
 * 连位图都不分配。这样积压的那些任务每个只花几微秒，落点页几乎立刻开始渲染。
 *
 * 纯静态、不 import android.*，所以策略本身可以 headless 验证（tools/probe/RenderWindowProbe）。
 */
public final class RenderWindow {

    /** 视口前后各多留一页：轻微滚动时不用重新排队。 */
    public static final int AHEAD = 1;

    private RenderWindow() {
    }

    /**
     * @param index 要渲染的页号（0 起）
     * @param from  当前可见范围首页（-1 表示还不知道，保守放行）
     * @param to    当前可见范围末页
     * @param ahead 前后各放宽几页
     */
    public static boolean accepts(int index, int from, int to, int ahead) {
        if (from < 0 || to < from) return true;
        return index >= from - ahead && index <= to + ahead;
    }
}
