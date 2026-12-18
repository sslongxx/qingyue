package com.QingYue.viewer;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ScrollView;

/**
 * 设置页（v2.9.9sp2）：把隐私政策与用户协议从阅读页的 ⋯ 菜单挪到这里，
 * 从首页右上角的齿轮进入。纯本地页面，不申请任何权限。
 */
public class SettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs prefs = new Prefs(this);
        setTheme(prefs.dark() ? R.style.AppTheme_Dark : R.style.AppTheme);
        setContentView(R.layout.activity_settings);

        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.rowPrivacy).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrivacyGate.showPrivacyPolicy(SettingsActivity.this);
            }
        });
        findViewById(R.id.rowAgreement).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PrivacyGate.showUserAgreement(SettingsActivity.this);
            }
        });

        SystemBars.lightIcons(this, !prefs.dark());
        final View header = findViewById(R.id.header);
        final ScrollView scroll = (ScrollView) findViewById(R.id.settingsScroll);
        final int baseHeaderTop = header.getPaddingTop();
        final int baseScrollBottom = scroll.getPaddingBottom();
        SystemBars.listen(this, new SystemBars.Listener() {
            @Override
            public void onBars(int top, int bottom) {
                header.setPadding(header.getPaddingLeft(), baseHeaderTop + top,
                        header.getPaddingRight(), header.getPaddingBottom());
                scroll.setPadding(scroll.getPaddingLeft(), scroll.getPaddingTop(),
                        scroll.getPaddingRight(), baseScrollBottom + bottom);
            }
        });
    }
}
