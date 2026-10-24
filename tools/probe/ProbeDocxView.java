package com.sslongxxpdf.viewer.probe;

import android.content.Context;
import android.graphics.Typeface;
import android.util.AttributeSet;

import com.sslongxxpdf.viewer.DocxView;

import java.io.File;

/**
 * 探针专用 DocxView。
 *
 * app_process 里的字体表没有初始化（Typeface.DEFAULT 会触发 Skia 断言直接 abort），
 * 因此这里改用 Typeface.createFromFile 得到的字体文件，粗体/斜体用伪粗、伪斜表现。
 * 生产代码不受影响：框架在真实应用进程里会正常初始化字体。
 */
public final class ProbeDocxView extends DocxView {

    private static final String[] CANDIDATES = {
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/NotoSansSC-Regular.otf",
            "/system/fonts/MiSansL3.otf",
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/DroidSans.ttf",
    };

    private static Typeface sRegular;

    private static Typeface regular() {
        if (sRegular == null) {
            for (String p : CANDIDATES) {
                try {
                    if (new File(p).exists()) {
                        sRegular = Typeface.createFromFile(p);
                        break;
                    }
                } catch (Throwable ignored) {
                    // 换下一个候选
                }
            }
        }
        return sRegular;
    }

    public ProbeDocxView(Context c) {
        super(c);
        regular();
    }

    public ProbeDocxView(Context c, AttributeSet a) {
        super(c, a);
        regular();
    }

    @Override
    protected Typeface baseTypeface() {
        return regular();
    }

    @Override
    protected Object fontSpanFor(boolean bold, boolean italic) {
        // 只有一份字体文件：粗/斜用伪样式表现
        return new FontSpan(regular(), bold, italic ? -0.25f : 0f);
    }
}
