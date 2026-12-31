package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * 设置页（v2.9.9sp2）：隐私政策与用户协议全文；v2.11.5 起增加外观设置——
 * 首页/设置与阅读页各自的夜间模式分开控制，且可选择跟随系统深色模式；
 * v2.11.7 起增加阅读页「默认常亮」开关（默认关）；v2.13.0 补齐「清除缓存 / 清除
 * 阅读记录」与「关于（版本号 / 开源许可）」卡片。
 * 纯本地页面，不申请任何权限。
 */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private Switch switchFollow, switchMain, switchDefaultKeepOn, switchPaper;
    private View rowFollow, rowMainDark, rowDefaultKeepOn, rowPaper;
    private TextView cacheHint;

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

        setupDataAndAbout();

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

    // ------------------------------------------------------------ 存储与数据 / 关于（v2.13.0）

    private void setupDataAndAbout() {
        // 版本：从 PackageManager 取，避免和代码里的版本字符串漂移
        TextView versionHint = (TextView) findViewById(R.id.versionHint);
        if (versionHint != null) {
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ? pi.getLongVersionCode() : pi.versionCode;
                versionHint.setText(getString(R.string.version_value, pi.versionName, code));
            } catch (Exception e) {
                versionHint.setText("");
            }
        }
        View rowLicense = findViewById(R.id.rowLicense);
        if (rowLicense != null) {
            rowLicense.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PrivacyGate.showLicense(SettingsActivity.this);
                }
            });
        }

        cacheHint = (TextView) findViewById(R.id.cacheHint);
        updateCacheHint();

        View rowCache = findViewById(R.id.rowClearCache);
        if (rowCache != null) {
            rowCache.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmClearCache();
                }
            });
        }
        View rowRecords = findViewById(R.id.rowClearRecords);
        if (rowRecords != null) {
            rowRecords.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmClearRecords();
                }
            });
        }
    }

    private void updateCacheHint() {
        if (cacheHint == null) return;
        long bytes = StorageCleanup.sizeBytes(getCacheDir());
        if (bytes <= 0) {
            cacheHint.setText(R.string.no_cache);
        } else {
            cacheHint.setText(getString(R.string.cache_used,
                    Formatter.formatShortFileSize(this, bytes)));
        }
    }

    private void confirmClearCache() {
        final long bytes = StorageCleanup.sizeBytes(getCacheDir());
        if (bytes <= 0) {
            Toast.makeText(this, R.string.no_cache, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_cache_title)
                .setMessage(R.string.clear_cache_msg)
                .setPositiveButton(R.string.clear_action, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        File cache = getCacheDir();
                        StorageCleanup.clearContents(cache);
                        updateCacheHint();
                        Toast.makeText(SettingsActivity.this, R.string.cache_cleared,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmClearRecords() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_records_title)
                .setMessage(R.string.clear_records_msg)
                .setPositiveButton(R.string.clear_action, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        prefs.clearReadingRecords();
                        Toast.makeText(SettingsActivity.this, R.string.records_cleared,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 跟随系统时首页/设置页自己的开关由系统决定，置灰不可改。 */
    private void applyRowsEnabled(boolean follow) {
        if (rowMainDark == null || switchMain == null) return;
        rowMainDark.setAlpha(follow ? 0.45f : 1f);
        switchMain.setEnabled(!follow);
    }
}
