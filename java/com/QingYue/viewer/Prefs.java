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

    /** 适应方式：0 适应宽度 / 1 适应整页。 */


    /** 阅读时屏幕常亮（默认开）。 */
    public boolean keepScreenOn() {
        return sp.getBoolean("keepScreenOn", true);
    }

    public void setKeepScreenOn(boolean on) {
        sp.edit().putBoolean("keepScreenOn", on).apply();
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

    /** 某份 PDF 上次的放大倍率（0.5–4，默认 1.0）。按文件路径/URI 分开存。 */
    public float pdfZoom(String key) {
        if (key == null || key.isEmpty()) return 1f;
        return sp.getFloat("zoom:" + Integer.toHexString(key.hashCode()), 1f);
    }

    public void setPdfZoom(String key, float zoom) {
        if (key == null || key.isEmpty()) return;
        sp.edit().putFloat("zoom:" + Integer.toHexString(key.hashCode()), zoom).apply();
    }

    public int lastPage(String key) {
        return sp.getInt("page:" + Integer.toHexString(key.hashCode()), 0);
    }

    public void setLastPage(String key, int page) {
        sp.edit().putInt("page:" + Integer.toHexString(key.hashCode()), page).apply();
    }
}
