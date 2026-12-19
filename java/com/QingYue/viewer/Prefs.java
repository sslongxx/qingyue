package com.QingYue.viewer;

import android.content.Context;
import android.content.SharedPreferences;

/** 极简本地设置：夜间模式、上次目录、每份文档的阅读位置。全部仅存本机。 */
public final class Prefs {

    private static final String FILE = "pdfviewer";
    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public boolean dark() {
        return sp.getBoolean("dark", false);
    }

    public void setDark(boolean dark) {
        sp.edit().putBoolean("dark", dark).apply();
    }

    /** 夜间模式：0 日间 / 1 智能反色 / 2 暗色。 */
    public int nightMode() {
        return sp.getInt("nightMode", 0);
    }

    public void setNightMode(int mode) {
        sp.edit().putInt("nightMode", mode).putBoolean("dark", mode != 0).apply();
    }

    /** 阅读时屏幕常亮（默认开）。 */
    public boolean keepScreenOn() {
        return sp.getBoolean("keepScreenOn", true);
    }

    public void setKeepScreenOn(boolean on) {
        sp.edit().putBoolean("keepScreenOn", on).apply();
    }

    /** 首页文件排序：0 按名称 / 1 按修改时间（最新在前）/ 2 按查看时间。 */
    public int sortMode() {
        return sp.getInt("sortMode", 0);
    }

    public void setSortMode(int mode) {
        sp.edit().putInt("sortMode", mode).apply();
    }

    /** 某份文档最近一次查看的时间（毫秒），没看过返回 0。 */
    public long viewedAt(String key) {
        if (key == null || key.isEmpty()) return 0L;
        return sp.getLong("seen2:" + Keys.digest(key), 0L);
    }

    public void setViewedAt(String key, long millis) {
        if (key == null || key.isEmpty()) return;
        // 同时递增查看记录版本号：首页从阅读页返回时据此判断要刷新「查看时间」排序
        int rev = sp.getInt("viewedRev", 0) + 1;
        sp.edit().putLong("seen2:" + Keys.digest(key), millis).putInt("viewedRev", rev).apply();
    }

    /** 查看记录版本号，每打开一次支持的文档加 1。 */
    public int viewedRev() {
        return sp.getInt("viewedRev", 0);
    }

    public String lastDir() {
        return sp.getString("lastDir", null);
    }

    public void setLastDir(String path) {
        sp.edit().putString("lastDir", path).apply();
    }

    /** TXT 字号（sp，12–40，默认 18）。 */
    public float txtFontSize() {
        return sp.getFloat("txtFontSize", 18f);
    }

    public void setTxtFontSize(float sp_) {
        sp.edit().putFloat("txtFontSize", sp_).apply();
    }

    /**
     * 某份 PDF 上次的放大倍率（默认 1.0）。按文件路径/URI 分开存。
     *
     * <p>键名从「{@code Integer.toHexString(hashCode)}」换成 64 位摘要（{@link Keys}）：
     * 原来的 32 位哈希撞了会让两份文档共用同一个倍率/页码，表现为「打开这本书，
     * 位置跳到另一本书的页」。旧键仍然读一次，升级后的第一下不至于把位置清零文字。</p>
     */
    public float pdfZoom(String key) {
        if (key == null || key.isEmpty()) return 1f;
        String d = Keys.digest(key);
        if (sp.contains("zoom2:" + d)) return sp.getFloat("zoom2:" + d, 1f);
        return sp.getFloat("zoom:" + Integer.toHexString(key.hashCode()), 1f);
    }

    public void setPdfZoom(String key, float zoom) {
        if (key == null || key.isEmpty()) return;
        sp.edit().putFloat("zoom2:" + Keys.digest(key), zoom).apply();
    }

    public int lastPage(String key) {
        if (key == null || key.isEmpty()) return 0;
        String d = Keys.digest(key);
        if (sp.contains("page2:" + d)) return sp.getInt("page2:" + d, 0);
        // 旧版键：只在第一次打开时用一次，之后就写新键了
        return sp.getInt("page:" + Integer.toHexString(key.hashCode()), 0);
    }

    public void setLastPage(String key, int page) {
        if (key == null || key.isEmpty()) return;
        sp.edit().putInt("page2:" + Keys.digest(key), page).apply();
    }

    /** 书签列表的原始串（格式见 {@link Bookmarks#encode}）。 */
    public String bookmarks(String key) {
        if (key == null || key.isEmpty()) return "";
        return sp.getString("bm:" + Keys.digest(key), "");
    }

    public void setBookmarks(String key, String encoded) {
        if (key == null || key.isEmpty()) return;
        sp.edit().putString("bm:" + Keys.digest(key), encoded).apply();
    }

    /** 是否已确认隐私政策（首次启动弹窗点过"同意并继续"）。 */
    public boolean privacyAccepted() {
        return sp.getBoolean("privacyAccepted", false);
    }

    public void setPrivacyAccepted(boolean accepted) {
        sp.edit().putBoolean("privacyAccepted", accepted).apply();
    }
}
