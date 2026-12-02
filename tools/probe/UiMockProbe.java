package com.QingYue.viewer.probe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 界面美化**设计稿**生成器：不开界面、不装 App，直接画成 PNG 看效果。
 *
 * 为什么用画而不是改代码：这台机器上实例化 View 的探针跑不了（NOTES 坑 39），
 * 而"好不好看"必须先定稿再动手，不然改完不满意要回滚一整轮。
 * 设计语言参考了用户给的笔记软件截图：淡色底 + 白色圆角卡片 + 纯图标工具条 + 浮层菜单。
 *
 * 用法：
 *   bash tools/run_probe.sh com.QingYue.viewer.probe.UiMockProbe [输出目录=/tmp/ui]
 */
public final class UiMockProbe {

    private static final int W = 1080;
    private static final int H = 1920;
    private static final float D = 3f;                 // 密度 3 → 1080px 宽

    // ---- 图标
    private static final int I_PLUS = 1, I_UP = 2, I_GRID = 3, I_MOON = 4, I_SUN = 5, I_DOTS = 6,
            I_FOLDER = 7, I_FILE = 8, I_SLIDERS = 9, I_CLOSE = 10, I_BOOK = 11, I_LOCK = 12,
            I_FIT = 13, I_JUMP = 14, I_PAGES = 15, I_BACK = 16, I_TOC = 17;

    // ---- 调色板（借鉴参考图的淡紫底 + 白卡片）
    private static final int L_BG = 0xFFF2F6FC;
    private static final int L_CARD = 0xFFFFFFFF;
    private static final int L_INK = 0xFF1B1F26;
    private static final int L_SUB = 0xFF7A8394;
    private static final int L_LINE = 0x1A1565C0;
    private static final int L_ACCENT = 0xFF1565C0;
    private static final int L_ACCENT_SOFT = 0xFFE8F0FB;

    private static final int D_BG = 0xFF0F1216;
    private static final int D_CARD = 0xFF191D23;
    private static final int D_INK = 0xFFE9ECF1;
    private static final int D_SUB = 0xFF8D96A3;
    private static final int D_LINE = 0x24FFFFFF;
    private static final int D_ACCENT = 0xFF64B5F6;

    private static final int C_PDF = 0xFFE0524D;
    private static final int C_DOCX = 0xFF3C7DD9;
    private static final int C_TXT = 0xFF6B7280;
    private static final int C_EPUB = 0xFF3FA372;
    private static final int C_PPTX = 0xFFDD9A34;

    private static Typeface tf;
    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final RectF R = new RectF();

    private UiMockProbe() {
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "/tmp/ui");
        if (!dir.exists() && !dir.mkdirs()) {
            System.out.println("无法创建目录: " + dir);
            System.exit(1);
        }
        tf = pickTypeface();
        System.out.println("字体: " + tf);

        save(dir, "01-home-cards", home(false, true));
        save(dir, "02-home-grouped", home(false, false));
        save(dir, "03-home-night", home(true, true));
        // 阅读页：方案 A（悬浮胶囊）/ 方案 B（通栏）/ TXT 形态
        save(dir, "r1-capsule-day", readerCapsule(false, false));
        save(dir, "r2-capsule-more", readerCapsule(false, true));
        save(dir, "r3-capsule-night", readerCapsule(true, false));
        save(dir, "r4-bar-day", readerBar(false));
        save(dir, "r5-txt-day", readerTxt(false));

        System.out.println("UI_MOCK_PROBE_RESULT=OK -> " + dir.getAbsolutePath());
        System.exit(0);
    }

    private static Typeface pickTypeface() {
        String[] cands = {
                "/system/fonts/NotoSansCJK-Regular.ttc",
                "/system/fonts/Roboto-Regular.ttf",
                "/system/fonts/DroidSans.ttf",
        };
        for (String p : cands) {
            try {
                if (new File(p).exists()) return Typeface.createFromFile(p);
            } catch (Throwable ignored) {
            }
        }
        return Typeface.DEFAULT;
    }

    // ============================================================ 首页

    /** @param cards true = 每行一张独立卡片；false = 一张大卡片里分组列 */
    private static Bitmap home(boolean night, boolean cards) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bg = night ? D_BG : L_BG;
        int card = night ? D_CARD : L_CARD;
        int ink = night ? D_INK : L_INK;
        int sub = night ? D_SUB : L_SUB;
        int line = night ? D_LINE : L_LINE;
        int accent = night ? D_ACCENT : L_ACCENT;

        c.drawColor(bg);

        // ---- 顶部：目录名 + 路径 + 两个圆形图标按钮
        text(c, "复习资料", dp(22), dp(58), 26f, ink, true, false);
        text(c, "/sdcard/aaa学习资料", dp(22), dp(84), 13f, sub, false, false);

        circleButton(c, W - dp(22) - dp(20), dp(56), dp(20), card, accent, I_PLUS);
        circleButton(c, W - dp(22) - dp(68), dp(56), dp(20), card, accent, I_UP);

        // ---- 列表
        float y = dp(116);
        if (cards) {
            y = rowCard(c, y, "120长难句部分1.pdf", "98.9 MB · 10-09", "PDF", C_PDF, card, ink, sub, false);
            y = rowCard(c, y, "李林高三一轮复习讲义.pdf", "654 MB · 10-10", "PDF", C_PDF, card, ink, sub, false);
            y = rowCard(c, y, "背诵册.pdf", "97.0 MB · 09-18", "PDF", C_PDF, card, ink, sub, false);
            y = rowCard(c, y, "英语笔记.docx", "42 KB · 11-05", "DOC", C_DOCX, card, ink, sub, false);
            y = rowCard(c, y, "复习计划.txt", "3.1 KB · 11-06", "TXT", C_TXT, card, ink, sub, false);
        } else {
            // 分组卡片：一张白卡里用 hairline 分隔，信息密度更高
            float left = dp(16), right = W - dp(16);
            float top = y;
            float rowH = dp(66);
            int rows = 6;
            float cardBottom = top + rowH * rows;
            R.set(left, top, right, cardBottom);
            rr(c, R, dp(18), card);
            float ry = top;
            for (int i = 0; i < rows; i++) {
                if (i > 0) {
                    lineRect(c, left + dp(16), ry, right - dp(16), ry, line);
                }
                String name, meta, badge;
                int color;
                switch (i) {
                    case 0: name = "120长难句部分1.pdf"; meta = "98.9 MB · 10-09"; badge = "PDF"; color = C_PDF; break;
                    case 1: name = "李林高三一轮复习讲义.pdf"; meta = "654 MB · 10-10"; badge = "PDF"; color = C_PDF; break;
                    case 2: name = "背诵册.pdf"; meta = "97.0 MB · 09-18"; badge = "PDF"; color = C_PDF; break;
                    case 3: name = "英语笔记.docx"; meta = "42 KB · 11-05"; badge = "DOC"; color = C_DOCX; break;
                    case 4: name = "复习计划.txt"; meta = "3.1 KB · 11-06"; badge = "TXT"; color = C_TXT; break;
                    default: name = "模拟题精选.pdf"; meta = "12.4 MB · 11-01"; badge = "PDF"; color = C_PDF; break;
                }
                rowInside(c, left, ry, right, rowH, name, meta, badge, color, ink, sub, bg);
                ry += rowH;
            }
            y = cardBottom + dp(12);
        }

        // ---- 底部提示
        text(c, "共 6 个文档 · 只显示可阅读的文件", dp(22), H - dp(36), 12f, sub, false, false);
        return bmp;
    }

    /** 独立卡片行。 */
    private static float rowCard(Canvas c, float top, String name, String meta, String badge,
                                 int color, int card, int ink, int sub, boolean unused) {
        float left = dp(16), right = W - dp(16), h = dp(72);
        R.set(left, top, right, top + h);
        shadow(c, R, dp(18), 0x0A000000);
        rr(c, R, dp(18), card);
        rowInside(c, left, top, right, h, name, meta, badge, color, ink, sub, card);
        return top + h + dp(10);
    }

    /** 一行内容：左侧类型方块 + 名称/元信息。 */
    private static void rowInside(Canvas c, float left, float top, float right, float h,
                                  String name, String meta, String badge, int color,
                                  int ink, int sub, int bgForIcon) {
        float box = dp(40);
        float bx = left + dp(16);
        float by = top + (h - box) / 2f;
        R.set(bx, by, bx + box, by + box);
        rr(c, R, dp(12), alpha(color, 0.12f));
        icon(c, I_FILE, bx + box / 2f, by + box / 2f, dp(20), color, dp(1.6f));

        float tx = bx + box + dp(14);
        text(c, name, tx, top + h / 2f - dp(2), 16f, ink, false, false);
        text(c, meta, tx, top + h / 2f + dp(16), 12.5f, sub, false, false);

        // 右侧类型字（很小，克制）
        textRight(c, badge, right - dp(16), top + h / 2f + dp(4), 11f, alpha(color, 0.9f));
    }

    // ============================================================ 阅读页

    /**
     * 方案 A：顶部一条悬浮胶囊（文件名 / 页码 / 三个图标），底部一条调节胶囊。
     * 页面做成一张圆角"纸"，四周留白 —— 更像在读纸，而不是在看一张贴满边框的图。
     */
    private static Bitmap readerCapsule(boolean night, boolean moreOpen) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bg = night ? D_BG : L_BG;
        int card = night ? D_CARD : L_CARD;
        int ink = night ? D_INK : L_INK;
        int sub = night ? D_SUB : L_SUB;
        int accent = night ? D_ACCENT : L_ACCENT;

        c.drawColor(bg);

        // ---- 纸张
        float pl = dp(16), pr = W - dp(16), pt = dp(96), pb = H - dp(96);
        R.set(pl, pt, pr, pb);
        shadow(c, R, dp(14), night ? 0x55000000 : 0x14000000);
        rr(c, R, dp(14), night ? 0xFF1C2026 : 0xFFFFFFFF);
        drawDocument(c, pl, pt, pr, pb,
                night ? 0xFF3A4048 : 0xFFE2E6EC,      // 正文行
                night ? 0xFFE6EAF0 : 0xFF2A2F37);     // 标题

        // ---- 顶部胶囊
        float barH = dp(46), barTop = dp(26);
        float bl = dp(12), br = W - dp(12);
        R.set(bl, barTop, br, barTop + barH);
        shadow(c, R, barH / 2f, night ? 0x66000000 : 0x1F000000);
        rr(c, R, barH / 2f, night ? 0xF2222630 : 0xFAFFFFFF);

        // 右侧从右往左：⋯ / 夜间 / 总览，再往左是页码胶囊
        float iconR = br - dp(24);
        icon(c, I_DOTS, iconR, barTop + barH / 2f, dp(18), sub, dp(1.9f));
        icon(c, night ? I_SUN : I_MOON, iconR - dp(38), barTop + barH / 2f, dp(18), sub, dp(1.7f));
        icon(c, I_GRID, iconR - dp(76), barTop + barH / 2f, dp(18), sub, dp(1.7f));

        float pillW = dp(62), pillH = dp(26);
        float pillR = iconR - dp(76) - dp(22);
        float pillL = pillR - pillW;
        R.set(pillL, barTop + (barH - pillH) / 2f, pillR, barTop + (barH + pillH) / 2f);
        rr(c, R, pillH / 2f, alpha(accent, 0.14f));
        textCenter(c, "27 / 115", (pillL + pillR) / 2f, barTop + barH / 2f + dp(4), 11.5f, accent);

        // 文件名：超出可用宽度就省略，绝不压到页码
        float nameL = bl + dp(20);
        float nameMax = pillL - dp(12) - nameL;
        text(c, ellipsize("120长难句部分1.pdf", 13.5f, nameMax), nameL,
                barTop + barH / 2f + dp(5), 13.5f, ink, false, false);

        // ---- 右侧快速滚动条：挪到页面外侧的留白里，白天夜里都看得见
        fastBar(c, pr + dp(6), pt + dp(6), pb - dp(6), 0.23f, 0.16f, night);

        // ---- 底部调节胶囊（字号 / 倍率）
        float ph = dp(52), pwid = dp(320);
        float px = (W - pwid) / 2f, py = H - dp(30) - ph;
        R.set(px, py, px + pwid, py + ph);
        shadow(c, R, ph / 2f, night ? 0x66000000 : 0x1F000000);
        rr(c, R, ph / 2f, night ? 0xF2222630 : 0xFAFFFFFF);
        icon(c, I_SLIDERS, px + dp(26), py + ph / 2f, dp(17), accent, dp(1.7f));
        text(c, "倍率 50%", px + dp(48), py + ph / 2f + dp(4.5f), 13f, accent, true, false);
        float tl = px + dp(132), tr = px + pwid - dp(26), ty = py + ph / 2f;
        // 轨道 6dp 圆角，已经走过的一段用强调色 —— 比系统默认的 2dp 明显得多
        rrFill(c, tl, ty - dp(3), tr, ty + dp(3), dp(3), 0xFFDFE5EE);
        rrFill(c, tl, ty - dp(3), tl + (tr - tl) * 0.42f, ty + dp(3), dp(3), accent);
        // 拇指：18dp，外面一圈底色描边
        c.drawCircle(tl + (tr - tl) * 0.42f, ty, dp(9), fill(night ? card : 0xFFFFFFFF));
        c.drawCircle(tl + (tr - tl) * 0.42f, ty, dp(6), fill(accent));

        // ---- ⋯ 浮层（参考笔记软件的「更多操作」）
        if (moreOpen) {
            c.drawColor(0x55000000);
            float pw = dp(248);
            float pright = W - dp(16), pleft = pright - pw;
            float ptop = barTop + barH + dp(8);
            String[] items = {"页面总览", "跳页", "适应宽度", "适应整页", "阅读常亮", "锁定倍率", "关闭文档"};
            String[] hints = {"缩略图网格，一眼找到要跳的页", "直接输入页码跳过去",
                    "页面宽度铺满屏幕，适合看小字", "整页塞进一屏，先看版式",
                    "阅读时不让屏幕自动熄灭", "固定倍率，防止误触改大小", "回到文件列表"};
            int[] icons = {I_GRID, I_JUMP, I_FIT, I_PAGES, I_SUN, I_LOCK, I_CLOSE};
            float rowH = dp(56);
            float pbottom = ptop + dp(8) + rowH * items.length + dp(8);
            R.set(pleft, ptop, pright, pbottom);
            shadow(c, R, dp(16), 0x44000000);
            rr(c, R, dp(16), night ? 0xFF22262F : 0xFFFFFFFF);
            float ry = ptop + dp(8);
            for (int i = 0; i < items.length; i++) {
                boolean danger = i == items.length - 1;
                icon(c, icons[i], pleft + dp(26), ry + rowH / 2f, dp(17),
                        danger ? 0xFFE0524D : sub, dp(1.7f));
                text(c, items[i], pleft + dp(50), ry + dp(24), 14f,
                        danger ? 0xFFE0524D : ink, false, false);
                text(c, hints[i], pleft + dp(50), ry + dp(41), 11.5f,
                        danger ? 0xFFE0524D : sub, false, false);
                ry += rowH;
            }
        }
        return bmp;
    }

    /**
     * 方案 B：顶部/底部各一条通栏（底部常驻字号条）。
     * 更贴近传统工具型阅读器，垂直空间利用率高一点，但"纸感"弱一些。
     */
    private static Bitmap readerBar(boolean night) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        int bg = night ? D_BG : L_BG;
        int card = night ? D_CARD : L_CARD;
        int ink = night ? D_INK : L_INK;
        int sub = night ? D_SUB : L_SUB;
        int accent = night ? D_ACCENT : L_ACCENT;
        int line = night ? D_LINE : L_LINE;

        c.drawColor(bg);

        float topH = dp(52), botH = dp(56);
        // ---- 顶栏
        rrFill(c, 0, 0, W, topH, 0f, card);
        hairline(c, 0, topH, W, line);
        icon(c, I_BACK, dp(26), topH / 2f, dp(18), ink, dp(1.8f));
        text(c, ellipsize("120长难句部分1.pdf", 14f, dp(150)), dp(50), topH / 2f + dp(5), 14f, ink, false, false);
        textRight(c, "27 / 115", W - dp(96), topH / 2f + dp(4.5f), 12f, accent);
        icon(c, I_GRID, W - dp(56), topH / 2f, dp(18), sub, dp(1.7f));
        icon(c, I_DOTS, W - dp(24), topH / 2f, dp(18), sub, dp(1.9f));

        // ---- 纸张（通栏方案留白更小，页面更大）
        float pl = dp(8), pr = W - dp(8), pt = topH + dp(10), pb = H - botH - dp(10);
        R.set(pl, pt, pr, pb);
        rr(c, R, dp(6), night ? 0xFF1C2026 : 0xFFFFFFFF);
        drawDocument(c, pl, pt, pr, pb,
                night ? 0xFF3A4048 : 0xFFE2E6EC, night ? 0xFFE6EAF0 : 0xFF2A2F37);
        fastBar(c, pr - dp(6), pt + dp(6), pb - dp(6), 0.23f, 0.16f, night);

        // ---- 底栏
        rrFill(c, 0, H - botH, W, H, 0f, card);
        hairline(c, 0, H - botH, W, line);
        icon(c, I_SLIDERS, dp(26), H - botH / 2f, dp(17), accent, dp(1.7f));
        text(c, "字号 18", dp(48), H - botH / 2f + dp(4.5f), 12.5f, ink, false, false);
        float tl = dp(116), tr = W - dp(30), ty = H - botH / 2f;
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(dp(3));
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setColor(alpha(accent, 0.18f));
        c.drawLine(tl, ty, tr, ty, P);
        P.setColor(accent);
        c.drawLine(tl, ty, tl + (tr - tl) * 0.42f, ty, P);
        P.setStyle(Paint.Style.FILL);
        c.drawCircle(tl + (tr - tl) * 0.42f, ty, dp(7.5f), fill(accent));
        return bmp;
    }

    /** TXT / EPUB 形态：顶部图标换成「目录」，底部是字号条。 */
    private static Bitmap readerTxt(boolean night) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int bg = night ? D_BG : L_BG;
        int ink = night ? D_INK : L_INK;
        int sub = night ? D_SUB : L_SUB;
        int accent = night ? D_ACCENT : L_ACCENT;

        c.drawColor(bg);

        float barH = dp(46), barTop = dp(26);
        float bl = dp(12), br = W - dp(12);
        R.set(bl, barTop, br, barTop + barH);
        shadow(c, R, barH / 2f, night ? 0x66000000 : 0x1F000000);
        rr(c, R, barH / 2f, night ? 0xF2222630 : 0xFAFFFFFF);

        float iconR = br - dp(24);
        icon(c, I_DOTS, iconR, barTop + barH / 2f, dp(18), sub, dp(1.9f));
        icon(c, night ? I_SUN : I_MOON, iconR - dp(38), barTop + barH / 2f, dp(18), sub, dp(1.7f));
        icon(c, I_TOC, iconR - dp(76), barTop + barH / 2f, dp(18), sub, dp(1.7f));

        float pillW = dp(56), pillH = dp(26);
        float pillR = iconR - dp(76) - dp(22);
        float pillL = pillR - pillW;
        R.set(pillL, barTop + (barH - pillH) / 2f, pillR, barTop + (barH + pillH) / 2f);
        rr(c, R, pillH / 2f, alpha(accent, 0.14f));
        textCenter(c, "42%", (pillL + pillR) / 2f, barTop + barH / 2f + dp(4), 11.5f, accent);

        float nameL = bl + dp(20);
        text(c, ellipsize("第三单元笔记.txt", 13.5f, pillL - dp(12) - nameL), nameL,
                barTop + barH / 2f + dp(5), 13.5f, ink, false, false);

        // 正文：整块连续文字，没有"纸"的边界
        drawTextBody(c, dp(26), dp(104), W - dp(26), H - dp(100),
                night ? 0xFF4A525C : 0xFFD5DCE5);
        fastBar(c, W - dp(14), dp(100), H - dp(100), 0.42f, 0.14f, night);

        float ph = dp(52), pwid = dp(320);
        float px = (W - pwid) / 2f, py = H - dp(30) - ph;
        R.set(px, py, px + pwid, py + ph);
        shadow(c, R, ph / 2f, night ? 0x66000000 : 0x1F000000);
        rr(c, R, ph / 2f, night ? 0xF2222630 : 0xFAFFFFFF);
        icon(c, I_SLIDERS, px + dp(26), py + ph / 2f, dp(17), accent, dp(1.7f));
        text(c, "字号 20", px + dp(48), py + ph / 2f + dp(4.5f), 12.5f, ink, false, false);
        float tl = px + dp(120), tr = px + pwid - dp(24), ty = py + ph / 2f;
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(dp(3));
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setColor(alpha(accent, 0.18f));
        c.drawLine(tl, ty, tr, ty, P);
        P.setColor(accent);
        c.drawLine(tl, ty, tl + (tr - tl) * 0.55f, ty, P);
        P.setStyle(Paint.Style.FILL);
        c.drawCircle(tl + (tr - tl) * 0.55f, ty, dp(7.5f), fill(accent));
        return bmp;
    }

    /** 画一页"文档"：标题条 + 副标题 + 若干正文行，用来衬托留白与卡片。 */
    private static void drawDocument(Canvas c, float l, float t, float r, float b,
                                     int lineColor, int inkColor) {
        float pad = dp(26);
        float y = t + dp(46);
        rrFill(c, l + pad, y, l + pad + (r - l) * 0.5f, y + dp(12), dp(6), inkColor);
        y += dp(36);
        rrFill(c, l + pad, y, l + pad + (r - l) * 0.3f, y + dp(8), dp(4), alpha(inkColor, 0.55f));
        y += dp(40);
        float width = r - l - 2 * pad;
        float[] ratios = {1f, 0.94f, 0.97f, 0.62f, 0f, 0.98f, 0.90f, 0.95f, 0.72f, 0f,
                0.96f, 1f, 0.88f, 0.93f, 0.55f, 0.99f};
        for (float ratio : ratios) {
            if (ratio == 0f) {
                y += dp(18);
                continue;
            }
            rrFill(c, l + pad, y, l + pad + width * ratio, y + dp(8.5f), dp(4), lineColor);
            y += dp(21);
            if (y > b - dp(30)) break;
        }
    }

    /** 连续正文（TXT/EPUB 用），行距贴近真机。 */
    private static void drawTextBody(Canvas c, float l, float t, float r, float b, int color) {
        float y = t;
        float width = r - l;
        float[] ratios = {0.96f, 1f, 0.92f, 0.88f, 1f, 0.5f, 0f, 0.94f, 1f, 0.9f, 0.86f, 0.98f,
                0.62f, 0f, 1f, 0.93f, 0.97f, 0.55f};
        for (float ratio : ratios) {
            if (ratio == 0f) {
                y += dp(16);
                continue;
            }
            rrFill(c, l, y, l + width * ratio, y + dp(7f), dp(3.5f), color);
            y += dp(22);
            if (y > b - dp(20)) break;
        }
    }

    /** 右侧快速滚动条：轨道 + 滑块。 */
    private static void fastBar(Canvas c, float x, float top, float bottom, float pos,
                                float len, boolean night) {
        float h = bottom - top;
        int ink = night ? 0xFFFFFFFF : 0xFF000000;   // 必须带 alpha，否则 alpha() 算出来还是 0
        rrFill(c, x - dp(1.5f), top, x + dp(1.5f), bottom, dp(1.5f), alpha(ink, 0.16f));
        rrFill(c, x - dp(2.5f), top + h * pos, x + dp(2.5f), top + h * pos + h * len,
                dp(2.5f), alpha(ink, 0.55f));
    }

    /** 一条发丝线。 */
    private static void hairline(Canvas c, float l, float y, float r, int color) {
        rrFill(c, l, y - Math.max(1f, dp(0.5f)), r, y, 0f, color);
    }

    /** 按可用宽度省略文字，避免压到旁边的控件。 */
    private static String ellipsize(String s, float sp, float maxW) {
        P.setStyle(Paint.Style.FILL);
        P.setTypeface(tf);
        P.setTextSize(dp(sp));
        if (P.measureText(s) <= maxW) return s;
        String ell = "…";
        for (int n = s.length() - 1; n > 0; n--) {
            String cut = s.substring(0, n) + ell;
            if (P.measureText(cut) <= maxW) return cut;
        }
        return ell;
    }

    // ============================================================ 绘制小工具

    private static float dp(float v) {
        return v * D;
    }

    /** 按比例**乘**上原来的透明度（注意不是直接设成 a）。 */
    private static int alpha(int color, float factor) {
        float f = Math.max(0f, Math.min(1f, factor));
        int a0 = (color >>> 24) & 0xFF;
        int al = (int) (a0 * f);
        return (al << 24) | (color & 0xFFFFFF);
    }

    private static Paint fill(int color) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(color);
        return P;
    }

    private static void rr(Canvas c, RectF rect, float rad, int color) {
        c.drawRoundRect(rect, rad, rad, fill(color));
    }

    private static void rrFill(Canvas c, float l, float t, float r, float b, float rad, int color) {
        R.set(l, t, r, b);
        c.drawRoundRect(R, rad, rad, fill(color));
    }

    /** 用三层极淡的圆角矩形伪造阴影（不用 elevation，Canvas 里最省事）。 */
    private static void shadow(Canvas c, RectF rect, float rad, int color) {
        for (int i = 3; i >= 1; i--) {
            float off = dp(i) * 1.2f;
            RectF s = new RectF(rect.left - off, rect.top - off + dp(1), rect.right + off, rect.bottom + off + dp(1));
            c.drawRoundRect(s, rad + off, rad + off, fill(alpha(color, 0.5f)));
        }
    }

    private static void lineRect(Canvas c, float l, float y, float r, float y2, int color) {
        rrFill(c, l, y, r, y + Math.max(1f, dp(0.5f)), 0f, color);
    }

    private static void text(Canvas c, String s, float x, float baseline, float sp,
                             int color, boolean bold, boolean center) {
        P.setStyle(Paint.Style.FILL);
        P.setTypeface(bold ? Typeface.create(tf, Typeface.BOLD) : tf);
        P.setTextSize(dp(sp));
        P.setColor(color);
        P.setTextAlign(center ? Paint.Align.CENTER : Paint.Align.LEFT);
        c.drawText(s, x, baseline, P);
    }

    private static void textCenter(Canvas c, String s, float x, float baseline, float sp, int color) {
        text(c, s, x, baseline, sp, color, true, true);
    }

    private static void textRight(Canvas c, String s, float x, float baseline, float sp, int color) {
        P.setStyle(Paint.Style.FILL);
        P.setTypeface(tf);
        P.setTextSize(dp(sp));
        P.setColor(color);
        P.setTextAlign(Paint.Align.RIGHT);
        c.drawText(s, x, baseline, P);
        P.setTextAlign(Paint.Align.LEFT);
    }

    /** 圆形图标按钮（首页右上角那种）。 */
    private static void circleButton(Canvas c, float cx, float cy, float r,
                                     int cardColor, int iconColor, int kind) {
        R.set(cx - r, cy - r, cx + r, cy + r);
        shadow(c, R, r, 0x14000000);
        c.drawCircle(cx, cy, r, fill(cardColor));
        icon(c, kind, cx, cy, r * 0.9f, iconColor, dp(1.8f));
    }

    /**
     * 细线图标。全是几何路径，和正式代码里的 VectorDrawable 等价，
     * 用来预演"纯图标工具条"的观感。
     */
    private static void icon(Canvas c, int kind, float cx, float cy, float size,
                             int color, float stroke) {
        float s = size / 2f;
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(stroke);
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setStrokeJoin(Paint.Join.ROUND);
        P.setColor(color);

        switch (kind) {
            case I_PLUS:
                c.drawLine(cx - s, cy, cx + s, cy, P);
                c.drawLine(cx, cy - s, cx, cy + s, P);
                break;
            case I_UP:
                c.drawLine(cx, cy + s * 0.8f, cx, cy - s * 0.8f, P);
                c.drawLine(cx - s * 0.7f, cy - s * 0.1f, cx, cy - s * 0.8f, P);
                c.drawLine(cx + s * 0.7f, cy - s * 0.1f, cx, cy - s * 0.8f, P);
                break;
            case I_GRID: {
                float q = s * 0.55f, g = s * 0.35f;
                for (int i = 0; i < 2; i++) {
                    for (int j = 0; j < 2; j++) {
                        R.set(cx - q - g + i * (q + g), cy - q - g + j * (q + g),
                                cx - g + i * (q + g), cy - g + j * (q + g));
                        c.drawRoundRect(R, dp(1.5f), dp(1.5f), P);
                    }
                }
                break;
            }
            case I_MOON: {
                // 用"外圆减内圆"得到实心月牙；之前用单条弧画，看起来像字母 C
                Path outer = new Path();
                outer.addCircle(cx, cy, s, Path.Direction.CW);
                Path inner = new Path();
                inner.addCircle(cx + s * 0.5f, cy - s * 0.38f, s * 0.92f, Path.Direction.CW);
                outer.op(inner, Path.Op.DIFFERENCE);
                c.drawPath(outer, fill(color));
                break;
            }
            case I_BACK:
                c.drawLine(cx + s * 0.45f, cy - s * 0.7f, cx - s * 0.5f, cy, P);
                c.drawLine(cx - s * 0.5f, cy, cx + s * 0.45f, cy + s * 0.7f, P);
                break;
            case I_TOC: {
                for (int i = -1; i <= 1; i++) {
                    float yy = cy + i * s * 0.6f;
                    P.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx - s * 0.8f, yy, dp(1.6f), P);
                    P.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - s * 0.4f, yy, cx + s * 0.9f, yy, P);
                }
                break;
            }
            case I_SUN:
                c.drawCircle(cx, cy, s * 0.5f, P);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI * 2 * i / 8;
                    float x1 = cx + (float) Math.cos(a) * s * 0.75f;
                    float y1 = cy + (float) Math.sin(a) * s * 0.75f;
                    float x2 = cx + (float) Math.cos(a) * s;
                    float y2 = cy + (float) Math.sin(a) * s;
                    c.drawLine(x1, y1, x2, y2, P);
                }
                break;
            case I_DOTS:
                P.setStyle(Paint.Style.FILL);
                for (int i = -1; i <= 1; i++) {
                    c.drawCircle(cx + i * s * 0.8f, cy, Math.max(1.5f, stroke * 0.9f), P);
                }
                break;
            case I_FOLDER: {
                PATH.reset();
                PATH.moveTo(cx - s, cy - s * 0.5f);
                PATH.lineTo(cx - s * 0.2f, cy - s * 0.5f);
                PATH.lineTo(cx, cy - s * 0.15f);
                PATH.lineTo(cx + s, cy - s * 0.15f);
                PATH.lineTo(cx + s, cy + s * 0.75f);
                PATH.lineTo(cx - s, cy + s * 0.75f);
                PATH.close();
                c.drawPath(PATH, P);
                break;
            }
            case I_FILE: {
                float w = s * 0.78f, h = s;
                R.set(cx - w, cy - h, cx + w, cy + h);
                c.drawRoundRect(R, dp(2f), dp(2f), P);
                c.drawLine(cx - w * 0.45f, cy - h * 0.25f, cx + w * 0.45f, cy - h * 0.25f, P);
                c.drawLine(cx - w * 0.45f, cy + h * 0.2f, cx + w * 0.45f, cy + h * 0.2f, P);
                break;
            }
            case I_SLIDERS:
                c.drawLine(cx - s, cy - s * 0.45f, cx + s, cy - s * 0.45f, P);
                c.drawLine(cx - s, cy + s * 0.45f, cx + s, cy + s * 0.45f, P);
                P.setStyle(Paint.Style.FILL);
                c.drawCircle(cx - s * 0.25f, cy - s * 0.45f, dp(3.4f), P);
                c.drawCircle(cx + s * 0.3f, cy + s * 0.45f, dp(3.4f), P);
                break;
            case I_CLOSE:
                c.drawLine(cx - s * 0.7f, cy - s * 0.7f, cx + s * 0.7f, cy + s * 0.7f, P);
                c.drawLine(cx + s * 0.7f, cy - s * 0.7f, cx - s * 0.7f, cy + s * 0.7f, P);
                break;
            case I_BOOK:
            case I_PAGES: {
                R.set(cx - s * 0.8f, cy - s * 0.7f, cx + s * 0.8f, cy + s * 0.7f);
                c.drawRoundRect(R, dp(2f), dp(2f), P);
                c.drawLine(cx - s * 0.8f, cy - s * 0.2f, cx + s * 0.8f, cy - s * 0.2f, P);
                break;
            }
            case I_LOCK: {
                R.set(cx - s * 0.7f, cy - s * 0.1f, cx + s * 0.7f, cy + s * 0.8f);
                c.drawRoundRect(R, dp(2f), dp(2f), P);
                PATH.reset();
                PATH.addArc(new RectF(cx - s * 0.45f, cy - s * 0.85f, cx + s * 0.45f, cy + s * 0.1f),
                        180, 180);
                c.drawPath(PATH, P);
                break;
            }
            case I_FIT: {
                R.set(cx - s * 0.85f, cy - s * 0.7f, cx + s * 0.85f, cy + s * 0.7f);
                c.drawRoundRect(R, dp(2f), dp(2f), P);
                c.drawLine(cx - s * 0.35f, cy, cx + s * 0.35f, cy, P);
                break;
            }
            case I_JUMP: {
                c.drawLine(cx - s * 0.6f, cy - s * 0.6f, cx + s * 0.5f, cy, P);
                c.drawLine(cx + s * 0.5f, cy, cx - s * 0.6f, cy + s * 0.6f, P);
                break;
            }
            default:
                break;
        }
        P.setStyle(Paint.Style.FILL);
    }

    private static void save(File dir, String name, Bitmap bmp) throws Exception {
        File out = new File(dir, name + ".png");
        FileOutputStream fos = new FileOutputStream(out);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        System.out.println("  " + out.getName() + "  " + bmp.getWidth() + "x" + bmp.getHeight());
        bmp.recycle();
    }
}
