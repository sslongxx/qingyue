package com.QingYue.viewer;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Map;

/** 极简本地设置：夜间模式、上次目录、每份文档的阅读位置。全部仅存本机。 */
public final class Prefs {

    private static final String FILE = "pdfviewer";
    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---------- 夜间模式（v2.11.5 拆分：首页/设置 与 阅读页 各自独立） ----------

    /** 是否跟随系统深色模式（默认关）。 */
    public boolean followSystem() {
        return sp.getBoolean("followSystem", false);
    }

    public void setFollowSystem(boolean on) {
        sp.edit().putBoolean("followSystem", on).apply();
    }

    /**
     * 首页 / 设置页的夜间开关（不跟随时生效）。
     * 旧版本只有一个全局 {@code dark}，升级后第一次读取时沿用它，避免更新后外观突变。
     */
    public boolean mainDark() {
        if (sp.contains("darkMain")) return sp.getBoolean("darkMain", false);
        return sp.getBoolean("dark", false);
    }

    public void setMainDark(boolean dark) {
        sp.edit().putBoolean("darkMain", dark).apply();
    }

    /** 阅读页的夜间开关（不跟随时生效），与首页 / 设置互不影响。 */
    public boolean readerDark() {
        if (sp.contains("darkReader")) return sp.getBoolean("darkReader", false);
        return sp.getBoolean("dark", false);
    }

    public void setReaderDark(boolean dark) {
        sp.edit().putBoolean("darkReader", dark).apply();
    }

    /** 系统当前是否处于深色模式。 */
    public boolean isSystemDark(Context c) {
        if (c == null) return false;
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 首页 / 设置页实际是否用深色主题：跟随系统时只看系统，否则看首页自己的开关。 */
    public boolean isMainNight(Context c) {
        return followSystem() ? isSystemDark(c) : mainDark();
    }

    /** 阅读页实际是否用深色主题：跟随系统时只看系统，否则看阅读页自己的开关。 */
    public boolean isReaderNight(Context c) {
        return followSystem() ? isSystemDark(c) : readerDark();
    }

    /** 阅读页纸张护眼主题（默认关；夜间模式下不生效，v2.12.0）。 */
    public boolean paperReader() {
        return sp.getBoolean("paperReader", false);
    }

    public void setPaperReader(boolean on) {
        sp.edit().putBoolean("paperReader", on).apply();
    }

    /** 阅读页 PDF 夜间档位：0 日间 / 1 智能反色 / 2 暗色。 */
    public int nightMode() {
        return sp.getInt("nightMode", 0);
    }

    public void setNightMode(int mode) {
        // 同步阅读页的夜间开关；不再写入旧的全局 dark，免得反过来影响首页
        sp.edit().putInt("nightMode", mode).putBoolean("darkReader", mode != PdfPageView.NIGHT_OFF).apply();
    }

    /**
     * 阅读页 PDF 实际使用的档位。
     * 跟随系统且系统为深色时默认用「智能反色」（若之前存过档位则沿用）；
     * 手动模式下若阅读页处于夜间但 PDF 没单独选过档位，也回退到「智能反色」；
     * 其余情况返回 OFF（或已选档位）。
     */
    public int readerPdfNightMode(Context c) {
        boolean dark;
        if (followSystem()) {
            dark = isSystemDark(c);
        } else {
            dark = readerDark();
        }
        if (!dark) return PdfPageView.NIGHT_OFF;
        int m = nightMode();
        return m != PdfPageView.NIGHT_OFF ? m : PdfPageView.NIGHT_INVERT;
    }

    /**
     * 打开文档时是否默认保持屏幕常亮（默认关，v2.11.7 起）。
     * 阅读中的「更多」可临时切换当前文档，不影响这里的默认值。
     */
    public boolean defaultKeepScreenOn() {
        return sp.getBoolean("keepScreenOn", false);
    }

    public void setDefaultKeepScreenOn(boolean on) {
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

    /**
     * 清除所有文档的阅读记录：阅读进度、缩放倍率、查看时间、书签、查看记录版本号（v2.13.0）。
     * 不删除文档文件、不重置界面/外观偏好、字号等设置。
     */
    public void clearReadingRecords() {
        Map<String, ?> all = sp.getAll();
        SharedPreferences.Editor ed = sp.edit();
        boolean changed = false;
        for (String key : all.keySet()) {
            if (key.startsWith("page2:") || key.startsWith("zoom2:")
                    || key.startsWith("seen2:") || key.startsWith("bm:")
                    || key.startsWith("page:") || key.startsWith("zoom:")) {
                ed.remove(key);
                changed = true;
            }
        }
        if (all.containsKey("viewedRev")) {
            ed.remove("viewedRev");
            changed = true;
        }
        if (changed) ed.apply();
    }

    /** 是否已确认隐私政策（首次启动弹窗点过"同意并继续"）。 */
    public boolean privacyAccepted() {
        return sp.getBoolean("privacyAccepted", false);
    }

    public void setPrivacyAccepted(boolean accepted) {
        sp.edit().putBoolean("privacyAccepted", accepted).apply();
    }
}
