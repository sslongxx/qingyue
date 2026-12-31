package com.QingYue.viewer;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.Switch;

/**
 * 设置页（v2.9.9sp2）：隐私政策与用户协议全文；v2.11.5 起增加外观设置——
 * 首页/设置与阅读页各自的夜间模式分开控制，且可选择跟随系统深色模式；
 * v2.11.7 起增加阅读页「默认常亮」开关（默认关）。
 * 纯本地页面，不申请任何权限。
 */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private Switch switchFollow, switchMain, switchDefaultKeepOn, switchPaper;
    private View rowFollow, rowMainDark, rowDefaultKeepOn, rowPaper;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        // 设置页属于「外面」，跟随首页的夜间状态
        setTheme(prefs.isMainNight(this) ? R.style.AppTheme_Dark : R.style.AppTheme);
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

        // 外观：先按当前状态填好再挂监听，避免初始化触发写偏好 / 重建
        switchFollow = (Switch) findViewById(R.id.switchFollow);
        switchMain = (Switch) findViewById(R.id.switchMain);
        rowFollow = findViewById(R.id.rowFollow);
        rowMainDark = findViewById(R.id.rowMainDark);
        boolean follow = prefs.followSystem();
        switchFollow.setChecked(follow);
        switchMain.setChecked(prefs.isMainNight(this));
        applyRowsEnabled(follow);

        rowFollow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchFollow.toggle();
            }
        });
        rowMainDark.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!prefs.followSystem()) switchMain.toggle();
            }
        });
        switchFollow.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.setFollowSystem(isChecked);
                // 主题 / 开关状态都变了，直接重建本页
                recreate();
            }
        });
        switchMain.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.setMainDark(isChecked);
                recreate();
            }
        });

        // 阅读页默认常亮（默认关）：只决定打开文档时的初始状态，阅读中仍可在「更多」里临时切换
        switchDefaultKeepOn = (Switch) findViewById(R.id.switchDefaultKeepOn);
        rowDefaultKeepOn = findViewById(R.id.rowDefaultKeepOn);
        switchDefaultKeepOn.setChecked(prefs.defaultKeepScreenOn());
        rowDefaultKeepOn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchDefaultKeepOn.toggle();
            }
        });
        switchDefaultKeepOn.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.setDefaultKeepScreenOn(isChecked);
            }
        });

        // 纸张护眼（v2.12.0）：仅影响阅读页正文配色，夜间模式下不生效
        switchPaper = (Switch) findViewById(R.id.switchPaper);
        rowPaper = findViewById(R.id.rowPaper);
        switchPaper.setChecked(prefs.paperReader());
        rowPaper.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchPaper.toggle();
            }
        });
        switchPaper.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.setPaperReader(isChecked);
            }
        });

        SystemBars.lightIcons(this, !prefs.isMainNight(this));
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

    /** 跟随系统时首页/设置页自己的开关由系统决定，置灰不可改。 */
    private void applyRowsEnabled(boolean follow) {
        if (rowMainDark == null || switchMain == null) return;
        rowMainDark.setAlpha(follow ? 0.45f : 1f);
        switchMain.setEnabled(!follow);
    }
}
