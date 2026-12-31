package com.QingYue.viewer;

/**
 * 「纸张护眼」阅读配色（v2.12.0）。只作用于阅读页正文画布与各阅读视图，
 * 首页/设置页保持原有日间/夜间主题，不额外引入一套 Activity 主题。
 */
final class ReaderPaper {

    /** 正文画布底色（暖纸色）。 */
    static final int BG = 0xFFF4ECD8;
    /** 正文主文字色（深棕）。 */
    static final int TEXT = 0xFF3A2E20;
    /** 次要文字 / 页边提示。 */
    static final int SUB = 0xFF8A765C;
    /** 页面卡片 / 占位底色。 */
    static final int SHEET = 0xFFFFF9EC;
    /** 表格边框。 */
    static final int BORDER = 0xFFD8C7A6;
    /** PDF 页面的暖色叠层（低透明度，保持图片/图表可读）。 */
    static final int PDF_TINT = 0x1FC89B5A;

    private ReaderPaper() {
    }
}
