package com.QingYue.viewer;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.view.Window;
import android.view.MenuItem;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 阅读界面。当前版本渲染 PDF；docx / doc 走占位提示（后续版本迭代）。
 * 同时作为系统「打开方式 / 分享」的接收入口。
 */
public class ReaderActivity extends Activity implements PdfPageView.PdfListener {

    public static final String EXTRA_PATH = "path";

    private Prefs prefs;
    private PdfPageView pageView;
    private DocxView docxView;
    private TxtView txtView;
    /** 当前 docx 的模型：点段落复制、复制全文都从这里取文字。 */
    private DocxModel docxModel;
    private ImageButton btnOverview;
    private ImageButton btnMore;
    /** 危险操作（关闭文档）用的红。 */
    private static final int DANGER = 0xFFE0524D;
    private TextView fileNameView, pageInfoView, placeholder;
    private View topBar;
    private ImageButton btnNight;
    /** ⋯ 浮层（v2.6）：遮罩 + 面板；面板的行由 ReaderMorePanel 负责摆。 */
    private View moreScrim;
    /** 外层滚动容器（v2.9.5 起）：PDF 有 8 项，矮屏上放不下时必须能滚。 */
    private ScrollView morePanel;
    private LinearLayout morePanelContent;
    /** XML 里的原始留白 + 当前系统栏高度：每次都从这个基数重算，不累加。 */
    private int baseBarTop = -1;
    private int baseQuickBottom = -1;
    private int basePanelTop = -1;
    private int basePanelBottom = -1;
    private int appliedTop = -1;
    private int appliedBottom = -1;
    private ReaderMorePanel morePanelUi;
    /** 页面总览（v2.4）：盖在最上面的缩略图网格。 */
    private PageOverviewView overview;

    // ---------- 左上角快捷调节条（v1.7）----------
    private static final int QUICK_NONE = 0;
    private static final int QUICK_FONT = 1;
    private static final int QUICK_ZOOM = 2;
    // 档位表和换算在 QuickSteps（v2.8.2 抽出），这里只保留引用名
    private static final float[] ZOOM_STEPS = QuickSteps.ZOOM;
    private static final float[] FONT_STEPS = QuickSteps.FONT;

    private View quickBar;
    private ImageView quickIcon;
    private TextView quickLabel;
    private SeekBar quickSeek;
    private int quickMode = QUICK_NONE;
    private boolean quickSeeking;
    /** 倍率锁定：默认关，重新打开文档不继承（但倍率本身记在 Prefs 里）。 */
    private boolean zoomLocked;

    private String docKey;
    private String docName;
    private List<EpubLoader.Toc> epubToc;
    private boolean epubMode;
    private int lastPage;
    private boolean ready;
    private boolean night;
    /** 当前文档是否保持屏幕常亮：打开时取设置里的「默认常亮」，菜单里可临时切换。 */
    private boolean keepScreenOn;

    public static void open(Context c, Uri uri, File file) {
        Intent i = new Intent(c, ReaderActivity.class);
        if (file != null) i.putExtra(EXTRA_PATH, file.getAbsolutePath());
        if (uri != null) i.setData(uri);
        try {
            c.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        keepScreenOn = prefs.defaultKeepScreenOn();
        // 阅读页夜间：跟随系统时看系统；否则看阅读页自己的开关，与首页/设置互不影响（v2.11.5）
        night = prefs.isReaderNight(this);
        setTheme(night ? R.style.AppTheme_Dark : R.style.AppTheme);
        setContentView(R.layout.activity_reader);

        pageView = (PdfPageView) findViewById(R.id.pageView);
        docxView = (DocxView) findViewById(R.id.docxView);
        txtView = (TxtView) findViewById(R.id.txtView);
        quickBar = findViewById(R.id.quickBar);
        quickIcon = (ImageView) findViewById(R.id.quickIcon);
        quickLabel = (TextView) findViewById(R.id.quickLabel);
        quickSeek = (SeekBar) findViewById(R.id.quickSeek);
        moreScrim = findViewById(R.id.moreScrim);
        morePanel = (ScrollView) findViewById(R.id.morePanel);
        morePanelContent = (LinearLayout) findViewById(R.id.morePanelContent);
        morePanelUi = new ReaderMorePanel(this, morePanel, morePanelContent, moreScrim);
        txtView.setTxtListener(new TxtView.TxtListener() {
            @Override
            public void onLoaded(int lineCount) {
                pageInfoView.setText("0%");
            }

            @Override
            public void onError(String message) {
                pageInfoView.setText("");
            }
        });
        txtView.setListener(new ZoomScrollView.Listener() {
            @Override
            public void onScrollProgress(float fraction) {
                if (txtView.getVisibility() == View.VISIBLE) {
                    pageInfoView.setText(Math.round(fraction * 100) + "%");
                }
            }

            @Override
            public void onTap() {
                toggleBars();
            }
        });
        quickSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                if (quickMode == QUICK_ZOOM) {
                    float z = ZOOM_STEPS[QuickSteps.clampIndex(progress, ZOOM_STEPS.length)];
                    quickLabel.setText(getString(R.string.quick_zoom, Math.round(z * 100)));
                    pageView.setZoomLevel(z);
                    prefs.setPdfZoom(docKey, z);
                } else if (quickMode == QUICK_FONT) {
                    float sp = FONT_STEPS[QuickSteps.clampIndex(progress, FONT_STEPS.length)];
                    quickLabel.setText(getString(R.string.quick_font, Math.round(sp)));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                quickSeeking = true;
                if (morePanelUi != null && morePanelUi.isShowing()) hideMorePanel();
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                quickSeeking = false;
                if (quickMode == QUICK_FONT) {
                    float sp = FONT_STEPS[QuickSteps.clampIndex(seekBar.getProgress(), FONT_STEPS.length)];
                    txtView.setFontSizeSp(sp);
                    prefs.setTxtFontSize(sp);
                }
            }
        });
        docxView.setListener(new ZoomScrollView.Listener() {
            @Override
            public void onScrollProgress(float fraction) {
                if (docxView.getVisibility() == View.VISIBLE) {
                    pageInfoView.setText(Math.round(fraction * 100) + "%");
                }
            }

            @Override
            public void onTap() {
                toggleBars();
            }
        });
        fileNameView = (TextView) findViewById(R.id.fileName);
        pageInfoView = (TextView) findViewById(R.id.pageInfo);
        placeholder = (TextView) findViewById(R.id.placeholder);
        topBar = findViewById(R.id.topBar);
        btnNight = (ImageButton) findViewById(R.id.btnNight);
        btnMore = (ImageButton) findViewById(R.id.btnMore);
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMorePanel();
            }
        });
        btnOverview = (ImageButton) findViewById(R.id.btnOverview);
        btnOverview.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (morePanelUi != null && morePanelUi.isShowing()) hideMorePanel();
                onOverviewButton();
            }
        });
        // 页码胶囊点一下就跳页（省掉原来那个「跳页」按钮）
        pageInfoView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (morePanelUi != null && morePanelUi.isShowing()) hideMorePanel();
                if (pageView.getVisibility() == View.VISIBLE) showJumpDialog();
            }
        });
        moreScrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideMorePanel();
            }
        });
        overview = (PageOverviewView) findViewById(R.id.overview);
        overview.setListener(new PageOverviewView.Listener() {
            @Override
            public void onPickPage(int page0) {
                pageView.jumpToPage(page0);
                closeOverview();
            }

            @Override
            public void onCloseRequested() {
                closeOverview();
            }
        });
        // 恢复上次的阅读偏好
        pageView.setNightMode(prefs.readerPdfNightMode(this));
        docxView.setNight(night);
        txtView.setNight(night);
        txtView.setFontSizeSp(prefs.txtFontSize());
        applyNightIcon();
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am != null) pageView.setMemoryClass(am.getMemoryClass());
        // 记住 XML 里的原始留白，之后在它上面叠加系统栏高度：
        // Android 15+ 且 targetSdk>=35 时窗口是 edge-to-edge 的，系统不会替我们躲开状态栏。
        baseBarTop = ((ViewGroup.MarginLayoutParams) topBar.getLayoutParams()).topMargin;
        if (quickBar != null) {
            baseQuickBottom = ((ViewGroup.MarginLayoutParams) quickBar.getLayoutParams()).bottomMargin;
        }
        if (morePanel != null) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) morePanel.getLayoutParams();
            basePanelTop = lp.topMargin;
            basePanelBottom = lp.bottomMargin;
        }
        SystemBars.listen(this, new SystemBars.Listener() {
            @Override
            public void onBars(int top, int bottom) {
                applyBars(top, bottom);
            }
        });
        SystemBars.lightIcons(this, !night);
        applyKeepScreenOn();
        docxView.setParaTapListener(new DocxView.ParaTapListener() {
            @Override
            public void onParagraphTap(int paraIndex) {
                showParagraphText(paraIndex);
            }
        });

        pageView.setZoomListener(new ZoomScrollView.ZoomListener() {
            @Override
            public void onZoomSettled(float zoom) {
                if (pageView.getVisibility() != View.VISIBLE) return;
                prefs.setPdfZoom(docKey, zoom);
                if (!quickSeeking && quickMode == QUICK_ZOOM) {
                    quickSeeking = true;
                    quickSeek.setProgress(QuickSteps.nearestIndex(ZOOM_STEPS, zoom));
                    quickLabel.setText(getString(R.string.quick_zoom, Math.round(zoom * 100)));
                    quickSeeking = false;
                }
            }
        });
        pageView.setPdfListener(this);
        // 通用手势回调（基类）：单击切换工具栏
        pageView.setListener(new ZoomScrollView.Listener() {
            @Override
            public void onScrollProgress(float fraction) {
                // PDF 的进度用页码表示，这里不处理
            }

            @Override
            public void onTap() {
                toggleBars();
            }
        });
        btnNight.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (morePanelUi != null && morePanelUi.isShowing()) hideMorePanel();
                toggleNight();
            }
        });

        // 从微信/文件管理器「打开方式 / 分享」冷启动时直接进本页、不经过 MainActivity，
        // 所以这里也要先确认隐私政策，同意之后才能去解析、复制外部文件（P1，v2.9.8）。
        if (prefs.privacyAccepted()) {
            resolveAndOpen();
        } else {
            PrivacyGate.askIfNeeded(this, prefs, new PrivacyGate.OnAgreed() {
                @Override
                public void onAgreed() {
                    resolveAndOpen();
                }
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        recreate();
    }

    private void resolveAndOpen() {
        // 换文档时先把总览收起来，免得面板还挂着上一本的缩略图
        closeOverview();
        Intent it = getIntent();
        String path = it.getStringExtra(EXTRA_PATH);
        Uri uri = it.getData();
        if (uri == null) {
            uri = it.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        File file = null;

        if (uri != null && "file".equals(uri.getScheme())) {
            File f = new File(uri.getPath() == null ? "" : uri.getPath());
            if (f.canRead()) {
                file = f;
            }
        }
        if (file == null && path != null) {
            File f = new File(path);
            if (f.canRead()) file = f;
        }

        if (file != null) {
            docName = file.getName();
            docKey = file.getAbsolutePath();
        } else if (uri != null) {
            docName = queryDisplayName(uri);
            docKey = uri.toString();
        } else {
            showUnsupported(getString(R.string.unsupported_other));
            return;
        }

        fileNameView.setText(docName);
        // 先看扩展名，认不出来才 sniff MIME；规则本身有探针钉着（DocTypesProbe）
        String intentMime = it != null ? it.getType() : getIntent().getType();
        int type = DocTypes.resolve(docName, intentMime);
        routeByType(type, file, uri);
    }

    /**
     * 按文档类型把内容分发到对应视图（v2.8.2 从 resolveAndOpen 的 if 链整理而来）。
     *
     * 每种格式要做的都是三件事：进不进 EPUB 模式、左上角按钮显示什么、用哪个视图承载。
     * 以前五个 if 分支各抄一遍，改一处漏一处。这里按格式只写差异，
     * 认不出 / 明确不支持的类型在这里直接给出提示。
     *
     * 注意 updateControls 放在 open 之前：它只看各视图当前的 visibility 决定快捷条模式，
     * 而 openXxx 都是异步的（后台线程），调用顺序对它没有影响。
     */
    private void routeByType(int type, File file, Uri uri) {
        // v2.11.0：首页可按「查看时间」排序，打开支持的文档时记下本次查看时间
        if (docKey != null && (type == DocItem.TYPE_PDF || type == DocItem.TYPE_DOCX
                || type == DocItem.TYPE_TXT || type == DocItem.TYPE_EPUB
                || type == DocItem.TYPE_PPTX)) {
            prefs.setViewedAt(docKey, System.currentTimeMillis());
        }
        switch (type) {
            case DocItem.TYPE_DOCX:
                epubMode = false;
                setOverviewButton(0, null);
                showReader(docxView);
                updateControls();
                if (file != null) openDocx(file);
                else openDocxUri(uri);
                break;
            case DocItem.TYPE_TXT:
                epubMode = false;
                setOverviewButton(0, null);
                showReader(txtView);
                pageInfoView.setText("0%");
                updateControls();
                if (file != null) openTxt(file);
                else openTxtUri(uri);
                break;
            case DocItem.TYPE_EPUB:
                // EPUB 解析成 txt 后复用 TXT 视图；左上角按钮变成目录
                epubMode = true;
                epubToc = null;
                setOverviewButton(R.drawable.ic_toc, getString(R.string.toc));
                showReader(txtView);
                pageInfoView.setText("…");
                updateControls();
                if (file != null) openEpub(file);
                else openEpubUri(uri);
                break;
            case DocItem.TYPE_PPTX:
                epubMode = false;
                setOverviewButton(0, null);
                showReader(docxView);
                pageInfoView.setText("…");
                updateControls();
                if (file != null) openPptx(file);
                else openPptxUri(uri);
                Toast.makeText(this, R.string.pptx_hint, Toast.LENGTH_LONG).show();
                break;
            case DocItem.TYPE_PDF:
                lastPage = prefs.lastPage(docKey);
                epubMode = false;
                setOverviewButton(R.drawable.ic_grid, getString(R.string.overview));
                showReader(pageView);
                updateControls();
                if (file != null) pageView.openFile(file);
                else openUri(uri);
                break;
            case DocItem.TYPE_PPT:
                showUnsupported(getString(R.string.ppt_unsupported));
                break;
            case DocItem.TYPE_DOC:
                showUnsupported(getString(R.string.unsupported_doc));
                break;
            default:
                showUnsupported(getString(R.string.unsupported_other));
                break;
        }
    }

    // ------------------------------------------------------------ 后台解析（docx / pptx / epub 共用）

    /**
     * 在后台线程执行 job，成功回 ok、失败回 fail，两者都在主线程。
     * 页面已退出（isFinishing / isDestroyed）时回调直接丢弃，不再碰已销毁的视图。
     * 模板本身在 BackgroundLoad，这里只负责把 Activity 的线程与生命周期接进去。
     */
    private <T> void loadInBackground(String threadName, final BackgroundLoad.Job<T> job,
                                      final BackgroundLoad.Done<T> ok,
                                      final BackgroundLoad.Done<Exception> fail) {
        BackgroundLoad.load(threadName, job, ok, fail,
                new BackgroundLoad.Poster() {
                    @Override
                    public void post(Runnable r) {
                        runOnUiThread(r);
                    }
                },
                new BackgroundLoad.Alive() {
                    @Override
                    public boolean get() {
                        return !isFinishing() && !isDestroyed();
                    }
                });
    }

    /**
     * 把外部 Uri 复制到缓存文件，完成后再回主线程交给 onDone（失败/异常时传 null）。
     *
     * <p>v2.11.8：以前 openTxtUri / openUri / openPptxUri / openEpubUri / openDocxUri
     * 都在 onCreate 的主线程里同步复制。TXT/DOCX/EPUB/PPTX 从系统「打开方式」进来时
     * 必然走完整复制，大文件或云盘 provider 会把界面卡住甚至 ANR。现在交给
     * BackgroundLoad 的后台线程 + 页面存活判断；缓存名与「写 .part 再 rename」的
     * 语义保持不变（见 IncomingFiles）。</p>
     */
    private void copyIncoming(final Uri uri, final String cacheName,
                              final BackgroundLoad.Done<File> onDone) {
        loadInBackground("incoming-" + cacheName, new BackgroundLoad.Job<File>() {
            @Override
            public File run() {
                return IncomingFiles.copyToCache(getContentResolver(), getCacheDir(), uri, cacheName);
            }
        }, onDone, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                onDone.run(null);
            }
        });
    }

    // ------------------------------------------------------------ 左上角快捷条 / 倍率锁定（v1.7）

    /**
     * 按当前打开的文档类型切换快捷条：TXT 调字号、PDF 调倍率、docx/pptx 只有页码胶囊。
     * v2.9.9sp 起页码从顶栏挪到底部胶囊里，把顶栏的宽度留给文件名。
     */
    private void updateControls() {
        boolean pdf = pageView.getVisibility() == View.VISIBLE;
        boolean txt = txtView.getVisibility() == View.VISIBLE;
        quickMode = pdf ? QUICK_ZOOM : (txt ? QUICK_FONT : QUICK_NONE);
        applyQuickMode();
        applyNightIcon();      // 夜间按钮显示的是"当前状态"，换格式要跟着换
    }

    private void applyQuickMode() {
        if (quickBar == null) return;
        boolean slider = quickMode != QUICK_NONE;
        quickSeeking = true;
        if (quickMode == QUICK_ZOOM) {
            quickSeek.setMax(ZOOM_STEPS.length - 1);
            float z = pageView.currentZoom();
            quickSeek.setProgress(QuickSteps.nearestIndex(ZOOM_STEPS, z));
            quickLabel.setText(getString(R.string.quick_zoom, Math.round(z * 100)));
        } else if (quickMode == QUICK_FONT) {
            quickSeek.setMax(FONT_STEPS.length - 1);
            float sp = txtView.fontSizeSp();
            quickSeek.setProgress(QuickSteps.nearestIndex(FONT_STEPS, sp));
            quickLabel.setText(getString(R.string.quick_font, Math.round(sp)));
        }
        quickSeeking = false;
        int vis = slider ? View.VISIBLE : View.GONE;
        if (quickIcon != null) quickIcon.setVisibility(vis);
        quickLabel.setVisibility(vis);
        quickSeek.setVisibility(vis);
        // 只剩页码胶囊时收紧左右留白，不要宽宽一条空胶囊
        int padH = Math.round((slider ? 14f : 8f) * getResources().getDisplayMetrics().density);
        quickBar.setPadding(padH, quickBar.getPaddingTop(), padH, quickBar.getPaddingBottom());
        quickBar.setVisibility(topBar.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    /** 单击内容区：显示 / 隐藏顶栏与底部胶囊。 */
    private void toggleBars() {
        if (morePanelUi != null && morePanelUi.isShowing()) {
            hideMorePanel();
            return;
        }
        boolean show = topBar.getVisibility() != View.VISIBLE;
        topBar.setVisibility(show ? View.VISIBLE : View.GONE);
        quickBar.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** TXT：打开本地文件（排版在视图后台线程做）。 */
    private void openTxt(File f) {
        txtView.openFile(f);
    }

    private void openTxtUri(Uri uri) {
        // 复制到缓存统一走 IncomingFiles（含资源关闭），v2.11.8 起在后台线程完成
        copyIncoming(uri, "incoming.txt", new BackgroundLoad.Done<File>() {
            @Override
            public void run(File tmp) {
                if (tmp == null) {
                    showUnsupported(getString(R.string.forbidden));
                    return;
                }
                openTxt(tmp);
            }
        });
    }

    /**
     * 优先直接使用可定位的文件描述符（PdfRenderer 需要 seek，能省一次完整复制）；
     * provider 不支持随机读取时（statSize<=0，例如某些云文档）退回复制到缓存再打开。
     */
    private void openUri(Uri uri) {
        try {
            ParcelFileDescriptor p = getContentResolver().openFileDescriptor(uri, "r");
            if (p != null && p.getStatSize() > 0) {
                pageView.openDescriptor(p);
                return;
            }
            if (p != null) p.close();
        } catch (Exception ignored) {
        }
        copyIncoming(uri, "incoming.pdf", new BackgroundLoad.Done<File>() {
            @Override
            public void run(File tmp) {
                if (tmp == null) {
                    showUnsupported(getString(R.string.forbidden));
                    return;
                }
                pageView.openFile(tmp);
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        // 兜底名不写死 .pdf（NOTES 坑 3）：认不出扩展名时交给 DocTypes 按 MIME 判定
        return IncomingFiles.displayName(getContentResolver(), uri);
    }

    private void showUnsupported(String message) {
        placeholder.setText(message);
        placeholder.setVisibility(View.VISIBLE);
    }

    /**
     * 跳转页码对话框（v2.9.9sp2）：一行「页码 / 总页数 + 跳转」的紧凑卡片。
     * 输入不合法时在卡片内就地显示红字，不弹 Toast —— Toast 会排队，
     * 连点几十次后旧提示能在屏幕上滞留几十秒。
     */
    private void showJumpDialog() {
        if (pageView.pageCount() <= 0) return;
        final int total = pageView.pageCount();
        final Dialog dlg = new Dialog(this);
        // 用 Activity 的 Context 解析布局：对话框自带的主题里没有 cardBg / subText 这些自定义属性
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_jump, null);
        dlg.setContentView(content);
        final EditText edit = (EditText) content.findViewById(R.id.jumpInput);
        TextView totalView = (TextView) content.findViewById(R.id.jumpTotal);
        final TextView error = (TextView) content.findViewById(R.id.jumpError);
        totalView.setText(getString(R.string.jump_total, total));
        edit.setText(String.valueOf(pageView.currentPage() + 1));
        edit.setSelectAllOnFocus(true);

        final Runnable submit = new Runnable() {
            @Override
            public void run() {
                int p;
                try {
                    p = Integer.parseInt(edit.getText().toString().trim());
                } catch (Exception e) {
                    p = -1;
                }
                if (p < 1 || p > total) {
                    error.setText(getString(R.string.jump_range_error, total));
                    error.setVisibility(View.VISIBLE);
                    return;
                }
                dlg.dismiss();
                pageView.jumpToPage(p - 1);
            }
        };
        content.findViewById(R.id.jumpOk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit.run();
            }
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (error.getVisibility() == View.VISIBLE) error.setVisibility(View.GONE);
            }
        });
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submit.run();
                    return true;
                }
                return false;
            }
        });
        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    // ------------------------------------------------------------ 书签（v2.9）

    /** 当前页有书签就删，没有就弹输入框起个名字。 */
    private void toggleBookmark() {
        if (!pageView.isReady()) {
            // 静默返回会让人以为按钮坏了；这里明确说一句
            Toast.makeText(this, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        int page = pageView.currentPage();
        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
        if (Bookmarks.has(list, page)) {
            Bookmarks.remove(list, page);
            Bookmarks.save(prefs, docKey, list);
            Toast.makeText(this, R.string.bookmark_deleted, Toast.LENGTH_SHORT).show();
            return;
        }
        askBookmarkName(page);
    }

    /**
     * 加书签：预填「第 N 页」，可以直接确定，也可以改成「第三章 傅里叶变换」这种。
     * 名称只存在本机，跟着文档的地址走（换路径就是另一份书签）。
     */
    private void askBookmarkName(final int page) {
        final EditText edit = new EditText(this);
        edit.setText(getString(R.string.bookmark_page_default, page + 1));
        edit.setSelectAllOnFocus(true);
        edit.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.bookmark_name_title)
                .setView(edit)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String name = edit.getText() == null ? "" : edit.getText().toString().trim();
                        if (name.isEmpty()) {
                            name = getString(R.string.bookmark_page_default, page + 1);
                        }
                        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
                        Bookmarks.add(list, page, name);
                        Bookmarks.save(prefs, docKey, list);
                        Toast.makeText(ReaderActivity.this, R.string.bookmark_added,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 书签列表：点一条跳过去，长按删除。 */
    private void showBookmarkList() {
        final List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
        if (list.isEmpty()) {
            Toast.makeText(this, R.string.bookmark_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Bookmarks.Mark m = list.get(i);
            String name = m.name.isEmpty()
                    ? getString(R.string.bookmark_page_default, m.page + 1) : m.name;
            // 页码用全角空格对齐，长名称会被列表项自己省略
            items[i] = (m.page + 1) + "\u3000" + name;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, items);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.bookmark_list)
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        pageView.jumpToPage(list.get(which).page);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dlg.show();
        // setAdapter 的列表没法直接挂长按，拿到内部的 ListView 自己接
        dlg.getListView().setOnItemLongClickListener(
                new android.widget.AdapterView.OnItemLongClickListener() {
                    @Override
                    public boolean onItemLongClick(android.widget.AdapterView<?> parent,
                                                   View view, int position, long id) {
                        if (position < 0 || position >= list.size()) return false;
                        confirmDeleteBookmark(dlg, list.get(position));
                        return true;
                    }
                });
    }

    private void confirmDeleteBookmark(final AlertDialog owner, final Bookmarks.Mark mark) {
        String name = mark.name.isEmpty()
                ? getString(R.string.bookmark_page_default, mark.page + 1) : mark.name;
        new AlertDialog.Builder(this)
                .setTitle(R.string.bookmark_delete_title)
                .setMessage(getString(R.string.bookmark_delete_msg, name))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        List<Bookmarks.Mark> list = Bookmarks.load(prefs, docKey);
                        Bookmarks.remove(list, mark.page);
                        Bookmarks.save(prefs, docKey, list);
                        if (owner != null) owner.dismiss();
                        Toast.makeText(ReaderActivity.this, R.string.bookmark_deleted,
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void toggleNight() {
        if (prefs.followSystem()) {
            // 跟随系统时用户手动切阅读页夜间：退出「跟随系统」，首页保持当前系统外观，
            // 阅读页再取反（下面按各视图当前实际状态切换）
            boolean system = prefs.isSystemDark(this);
            prefs.setFollowSystem(false);
            prefs.setMainDark(system);
            prefs.setReaderDark(system);
        }
        if (txtView.getVisibility() == View.VISIBLE) {
            boolean n = !txtView.isNight();
            prefs.setReaderDark(n);
            txtView.setNight(n);
            night = n;
            applyNightIcon();
            syncOverviewNight();
            return;
        }
        if (docxView.getVisibility() == View.VISIBLE) {
            boolean n = !docxView.isNight();
            prefs.setReaderDark(n);
            docxView.setNight(n);
            night = n;
            applyNightIcon();
            syncOverviewNight();
            return;
        }
        // PDF：日间 → 智能反色 → 暗色 → 日间
        int mode = (pageView.nightModeValue() + 1) % 3;
        pageView.setNightMode(mode);
        prefs.setNightMode(mode);
        night = mode != PdfPageView.NIGHT_OFF;
        applyNightIcon();
        syncOverviewNight();
    }

    /** 总览面板开着时切夜间：缩略图的配色和反色规则都跟着变，得重来一遍。 */
    private void syncOverviewNight() {
        if (overview != null && overview.isOpen()) overview.setNight(night || pageView.nightModeValue() != PdfPageView.NIGHT_OFF);
    }

    /** PPTX 解析放后台线程；PPTX 也走 DocxView 显示。 */
    private void openPptx(final File f) {
        loadInBackground("pptx-load", new BackgroundLoad.Job<DocxModel>() {
            @Override
            public DocxModel run() throws Exception {
                return PptxLoader.load(f);
            }
        }, new BackgroundLoad.Done<DocxModel>() {
            @Override
            public void run(DocxModel model) {
                docxModel = model;      // PPTX 也走 DocxView，复制文字共用
                docxView.setDocument(model);
                pageInfoView.setText("0%");
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                docxView.setError(getString(R.string.pptx_failed, String.valueOf(e.getMessage())));
            }
        });
    }

    private void openPptxUri(Uri uri) {
        copyIncoming(uri, "incoming.pptx", new BackgroundLoad.Done<File>() {
            @Override
            public void run(File tmp) {
                if (tmp == null) {
                    docxView.setError(getString(R.string.forbidden));
                    return;
                }
                openPptx(tmp);
            }
        });
    }

    // ------------------------------------------------------------ EPUB（v1.9）

    /** 解析 EPUB 到缓存 txt，再用 TXT 视图显示（分块读取、字号、夜间都复用）。 */
    private void openEpub(final File f) {
        // 缓存名用 64 位摘要而不是 hashCode：hashCode 撞了会「打开 A 书读到 B 书」，
        // 而且这里一旦撞车是直接显示错内容，比位置错更严重。
        final File out = new File(getCacheDir(),
                "epub-" + Keys.digest(f.getAbsolutePath()) + ".txt");
        loadInBackground("epub-load", new BackgroundLoad.Job<EpubLoader.Result>() {
            @Override
            public EpubLoader.Result run() throws Exception {
                return EpubLoader.load(f, out);
            }
        }, new BackgroundLoad.Done<EpubLoader.Result>() {
            @Override
            public void run(EpubLoader.Result r) {
                epubToc = r.toc;
                if (r.title != null && !r.title.isEmpty()) fileNameView.setText(r.title);
                txtView.openFile(out);
                pageInfoView.setText("0%");
                if (r.truncated) {
                    Toast.makeText(ReaderActivity.this, R.string.epub_truncated,
                            Toast.LENGTH_LONG).show();
                }
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                showUnsupported(getString(R.string.epub_failed, String.valueOf(e.getMessage())));
            }
        });
    }

    private void openEpubUri(Uri uri) {
        copyIncoming(uri, "incoming.epub", new BackgroundLoad.Done<File>() {
            @Override
            public void run(File tmp) {
                if (tmp == null) {
                    showUnsupported(getString(R.string.forbidden));
                    return;
                }
                openEpub(tmp);
            }
        });
    }

    private void showToc() {
        if (epubToc == null) {
            Toast.makeText(this, R.string.epub_parsing, Toast.LENGTH_SHORT).show();
            return;
        }
        if (epubToc.isEmpty()) {
            Toast.makeText(this, R.string.epub_no_toc, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[epubToc.size()];
        for (int i = 0; i < items.length; i++) {
            items[i] = (i + 1) + ". " + epubToc.get(i).label;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.toc)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (txtView.isReady()) {
                            txtView.jumpToCharOffset(epubToc.get(which).charOffset);
                        }
                    }
                })
                .show();
    }

    // ------------------------------------------------------------ ⋯ 浮层面板（v2.6）

    /** 按当前文档类型列出菜单项；视图构建交给 {@link ReaderMorePanel}。 */
    private void showMorePanel() {
        if (morePanel == null) return;
        // 已经显示时再点「更多」不再重建行、不重播入场动画（否则每点一次闪一下）。
        // 面板会一直留着，直到点击遮罩、正文或其他按钮。
        if (morePanelUi.isShowing()) return;
        // 总览盖住整屏时「更多」不该从底下钻出来
        if (overview != null && overview.isOpen()) return;
        List<ReaderMorePanel.Row> rows = new ArrayList<>();
        boolean pdf = pageView.getVisibility() == View.VISIBLE;
        boolean docx = docxView.getVisibility() == View.VISIBLE;

        if (pdf) {
            rows.add(ReaderMorePanel.row(R.drawable.ic_grid, getString(R.string.overview),
                    new Runnable() {
                        @Override
                        public void run() {
                            openOverview();
                        }
                    }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_jump, getString(R.string.jump),
                    new Runnable() {
                        @Override
                        public void run() {
                            showJumpDialog();
                        }
                    }));
            final int curPage = pageView.currentPage();
            // 文档还没就绪时 currentPage() 仍是 0（它一直非负，不能拿负数判断），
            // 必须问 PdfPageView 自己的就绪状态，否则会误给「第 1 页」建书签。
            final boolean pageReady = pageView.isReady();
            final boolean marked = pageReady && Bookmarks.has(Bookmarks.load(prefs, docKey), curPage);
            rows.add(ReaderMorePanel.row(R.drawable.ic_bookmark,
                    getString(marked ? R.string.bookmark_remove : R.string.bookmark_add),
                    new Runnable() {
                        @Override
                        public void run() {
                            toggleBookmark();
                        }
                    }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_bookmarks, getString(R.string.bookmark_list),
                    new Runnable() {
                        @Override
                        public void run() {
                            showBookmarkList();
                        }
                    }));
            boolean atFitWidth = Math.abs(pageView.currentZoom() - 1f) < 0.01f;
            rows.add(new ReaderMorePanel.Row(R.drawable.ic_fit, getString(R.string.fit_width),
                    false, atFitWidth, new Runnable() {
                @Override
                public void run() {
                    pageView.setZoomLevel(1f);
                    prefs.setPdfZoom(docKey, 1f);
                }
            }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_keepon, getString(keepScreenOn
                            ? R.string.keep_screen_on_off : R.string.keep_screen_on),
                    new Runnable() {
                        @Override
                        public void run() {
                            keepScreenOn = !keepScreenOn;
                            applyKeepScreenOn();
                        }
                    }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_lock, getString(zoomLocked
                            ? R.string.locked_zoom : R.string.lock_zoom),
                    new Runnable() {
                        @Override
                        public void run() {
                            zoomLocked = !zoomLocked;
                            pageView.setZoomLocked(zoomLocked);
                        }
                    }));
        }
        if (docx) {
            rows.add(ReaderMorePanel.row(R.drawable.ic_copy, getString(R.string.copy_all),
                    new Runnable() {
                        @Override
                        public void run() {
                            copyAllText();
                        }
                    }));
        }
        rows.add(new ReaderMorePanel.Row(R.drawable.ic_close, getString(R.string.close_doc),
                true, false, new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }));
        morePanelUi.show(rows);
    }

    private void hideMorePanel() {
        morePanelUi.hide();
    }

    /** ⋯ 右边的那个图标按钮：PDF 是总览、EPUB 是目录、docx/PPTX 不显示（只读）。 */
    private void setOverviewButton(int iconRes, String desc) {
        if (btnOverview == null) return;
        if (iconRes == 0) {
            btnOverview.setVisibility(View.GONE);
            return;
        }
        btnOverview.setVisibility(View.VISIBLE);
        btnOverview.setImageResource(iconRes);
        btnOverview.setContentDescription(desc);
    }

    private void onOverviewButton() {
        if (pageView.getVisibility() == View.VISIBLE) {
            openOverview();
        } else if (epubMode) {
            showToc();
        }
    }

    /**
     * 把系统栏高度补到悬浮控件上。
     *
     * <p>只改「贴着屏幕边缘」的几处：顶栏胶囊、底部调节条、⋯ 面板、正文顶部留白、总览标题栏。
     * 每次都用「XML 原始值 + 系统栏高度」重算，而不是在当前值上累加 ——
     * insets 在转屏、手势切换时会反复回调，累加会越滑越往下。</p>
     */
    private void applyBars(int top, int bottom) {
        if (top == appliedTop && bottom == appliedBottom) return;
        appliedTop = top;
        appliedBottom = bottom;
        float d = getResources().getDisplayMetrics().density;

        if (topBar != null && baseBarTop >= 0) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) topBar.getLayoutParams();
            lp.topMargin = baseBarTop + top;
            topBar.setLayoutParams(lp);
        }
        if (quickBar != null && baseQuickBottom >= 0) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) quickBar.getLayoutParams();
            lp.bottomMargin = baseQuickBottom + bottom;
            quickBar.setLayoutParams(lp);
        }
        if (morePanel != null && basePanelTop >= 0) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) morePanel.getLayoutParams();
            lp.topMargin = basePanelTop + top;
            // 面板现在是可滚动的，可能一直伸到屏幕底：底部也要避开手势条，
            // 否则最后一项仍然压在导航栏上，只是从「被裁掉」变成「点不到」
            if (basePanelBottom >= 0) lp.bottomMargin = basePanelBottom + bottom;
            morePanel.setLayoutParams(lp);
        }
        // 正文顶部留白 = 顶栏高 + 32dp 间隙 + 状态栏。顶栏还没测量出来时按 48dp 算。
        int barH = topBar != null && topBar.getHeight() > 0
                ? topBar.getHeight() : (int) (48 * d);
        int barInset = barH + (int) (32 * d) + top;
        pageView.setTopInset(barInset);
        // 右侧快速滚动条同样从胶囊下沿开始，顶端滑块才抓得到
        pageView.setFastBarInset(barInset);
        docxView.setFastBarInset(barInset);
        txtView.setFastBarInset(barInset);
        overview.setTopInset(top);
    }

    /** 夜间按钮显示"当前状态"：日间太阳、智能反色月亮、暗色半明。 */
    private void applyNightIcon() {
        if (btnNight == null) return;
        int icon;
        if (pageView.getVisibility() == View.VISIBLE) {
            int mode = pageView.nightModeValue();
            icon = mode == PdfPageView.NIGHT_INVERT ? R.drawable.ic_moon
                    : (mode == PdfPageView.NIGHT_DIM ? R.drawable.ic_contrast : R.drawable.ic_sun);
        } else if (docxView.getVisibility() == View.VISIBLE) {
            icon = docxView.isNight() ? R.drawable.ic_moon : R.drawable.ic_sun;
        } else if (txtView.getVisibility() == View.VISIBLE) {
            icon = txtView.isNight() ? R.drawable.ic_moon : R.drawable.ic_sun;
        } else {
            icon = R.drawable.ic_sun;
        }
        btnNight.setImageResource(icon);
        // edge-to-edge 下状态栏是透明的，图标深浅要跟着页面底色走
        SystemBars.lightIcons(this, !night);
    }

    private void applyKeepScreenOn() {
        if (keepScreenOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    /** 只显示指定阅读视图（PDF 与 docx 共用同一套界面框架）。 */
    private void showReader(View target) {
        pageView.setVisibility(target == pageView ? View.VISIBLE : View.GONE);
        docxView.setVisibility(target == docxView ? View.VISIBLE : View.GONE);
        txtView.setVisibility(target == txtView ? View.VISIBLE : View.GONE);
        placeholder.setVisibility(View.GONE);
    }

    /** docx 解析放后台线程，避免大文档卡住界面（v2.7.0 起只读：不做备份、不建编辑会话）。 */
    private void openDocx(final File f) {
        loadInBackground("docx-load", new BackgroundLoad.Job<DocxModel>() {
            @Override
            public DocxModel run() throws Exception {
                return DocxLoader.load(f);
            }
        }, new BackgroundLoad.Done<DocxModel>() {
            @Override
            public void run(DocxModel model) {
                docxModel = model;
                docxView.setDocument(model);
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                docxModel = null;
                docxView.setError(getString(R.string.docx_failed, String.valueOf(e.getMessage())));
            }
        });
    }

    // ------------------------------------------------------------ 复制（v2.7.0）

    /** 点某一段：弹窗显示整段文字（可选中），「复制」写进剪贴板。 */
    private void showParagraphText(int idx) {
        if (docxModel == null) return;
        List<DocxModel.Para> paras = docxModel.flattenParas();
        if (idx < 0 || idx >= paras.size()) return;
        final String txt = DocxText.paraText(paras.get(idx));
        if (txt.trim().length() == 0) {
            Toast.makeText(this, R.string.copy_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setTextIsSelectable(true);
        tv.setTextSize(16);
        tv.setLineSpacing(0f, 1.15f);
        int pad = (int) (18 * d);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 固定高度上限：长段落自己滚，按钮不会被顶出屏幕
        int maxH = Math.max((int) (120 * d),
                (int) (getResources().getDisplayMetrics().heightPixels * 0.6f));
        sv.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.para_title, idx + 1))
                .setView(sv)
                .setPositiveButton(R.string.copy_para, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int w) {
                        copyToClipboard(txt);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** ⋯ → 复制全文：整篇（含表格里的段落）一次复制。 */
    private void copyAllText() {
        if (docxModel == null) return;
        String all = DocxText.allText(docxModel);
        if (all.trim().length() == 0) {
            Toast.makeText(this, R.string.copy_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        copyToClipboard(all);
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text));
        // Android 13+ 系统自己会弹「已复制」，再弹自己的就重了
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void openDocxUri(Uri uri) {
        copyIncoming(uri, "incoming.docx", new BackgroundLoad.Done<File>() {
            @Override
            public void run(File tmp) {
                if (tmp == null) {
                    docxView.setError(getString(R.string.forbidden));
                    return;
                }
                openDocx(tmp);
            }
        });
    }

    private void updatePageInfo(int page0, int count) {
        pageInfoView.setText(getString(R.string.page_of, page0 + 1, count));
    }

    // ---------- PdfPageView.Listener ----------

    @Override
    public void onReady(int count) {
        ready = true;
        // 恢复上次的倍率（锁定状态不恢复，默认不锁）
        float saved = prefs.pdfZoom(docKey);
        if (saved > 0.1f) pageView.setZoomLevel(saved);
        if (lastPage > 0 && lastPage < count) pageView.jumpToPage(lastPage);
        updatePageInfo(pageView.currentPage(), count);
        applyQuickMode();
    }

    @Override
    public void onPageChanged(int page0, int count) {
        updatePageInfo(page0, count);
        if (ready && docKey != null) prefs.setLastPage(docKey, page0);
    }

    @Override
    public void onError(String message) {
        // PdfPageView 自身会把错误信息画在页面上；顶栏按钮保持可用即可
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (docKey != null && pageView != null && pageView.pageCount() > 0) {
            prefs.setLastPage(docKey, pageView.currentPage());
            prefs.setPdfZoom(docKey, pageView.currentZoom());
        }
    }

    @Override
    protected void onDestroy() {
        if (overview != null) overview.close();
        if (pageView != null) pageView.close();
        if (txtView != null) txtView.close();
        super.onDestroy();
    }

    // ------------------------------------------------------------ 页面总览（v2.4）

    private void openOverview() {
        if (overview == null || pageView.getVisibility() != View.VISIBLE) return;
        if (pageView.pageCount() <= 0) {
            Toast.makeText(this, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        // 面板盖住整屏，正文那边的渲染就没必要排队了
        if (morePanelUi != null && morePanelUi.isShowing()) hideMorePanel();
        pageView.setPaused(true);
        overview.open(pageView, night);
        overview.setAlpha(0f);
        overview.animate().alpha(1f).setDuration(140).start();
    }

    private void closeOverview() {
        if (overview == null || !overview.isOpen()) return;
        overview.animate().cancel();
        overview.setAlpha(1f);
        overview.close();
        pageView.setPaused(false);
    }

    @Override
    public void onBackPressed() {
        // 浮层面板盖在阅读页上时，返回键先关面板，不能直接把整个文档退了
        if (morePanelUi != null && morePanelUi.isShowing()) {
            hideMorePanel();
            return;
        }
        if (overview != null && overview.isOpen()) {
            closeOverview();
            return;
        }
        super.onBackPressed();
    }
}
