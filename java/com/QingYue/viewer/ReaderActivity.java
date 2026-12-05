package com.QingYue.viewer;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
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
    private LinearLayout morePanel;
    private ReaderMorePanel morePanelUi;
    /** 页面总览（v2.4）：盖在最上面的缩略图网格。 */
    private PageOverviewView overview;

    // ---------- 左上角快捷调节条（v1.7）----------
    private static final int QUICK_NONE = 0;
    private static final int QUICK_FONT = 1;
    private static final int QUICK_ZOOM = 2;
    /** PDF 倍率档位（滑块）。 */
    /** v2.6.4：统一成 16%~400%（和捏合缩放的范围一致）。 */
    private static final float[] ZOOM_STEPS = {
            0.16f, 0.25f, 0.4f, 0.6f, 0.8f, 1f, 1.3f, 1.6f, 2f, 2.5f, 3.2f, 4f};
    /** TXT 字号档位（sp）。 */
    private static final float[] FONT_STEPS = {12f, 14f, 16f, 18f, 20f, 22f, 24f, 27f, 30f, 34f, 38f, 40f};

    private View quickBar;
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
        night = prefs.dark();
        setTheme(night ? R.style.AppTheme_Dark : R.style.AppTheme);
        setContentView(R.layout.activity_reader);

        pageView = (PdfPageView) findViewById(R.id.pageView);
        docxView = (DocxView) findViewById(R.id.docxView);
        txtView = (TxtView) findViewById(R.id.txtView);
        quickBar = findViewById(R.id.quickBar);
        quickLabel = (TextView) findViewById(R.id.quickLabel);
        quickSeek = (SeekBar) findViewById(R.id.quickSeek);
        moreScrim = findViewById(R.id.moreScrim);
        morePanel = (LinearLayout) findViewById(R.id.morePanel);
        morePanelUi = new ReaderMorePanel(this, morePanel, moreScrim);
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
                    float z = ZOOM_STEPS[clampIndex(progress, ZOOM_STEPS.length)];
                    quickLabel.setText(getString(R.string.quick_zoom, Math.round(z * 100)));
                    pageView.setZoomLevel(z);
                    prefs.setPdfZoom(docKey, z);
                } else if (quickMode == QUICK_FONT) {
                    float sp = FONT_STEPS[clampIndex(progress, FONT_STEPS.length)];
                    quickLabel.setText(getString(R.string.quick_font, Math.round(sp)));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                quickSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                quickSeeking = false;
                if (quickMode == QUICK_FONT) {
                    float sp = FONT_STEPS[clampIndex(seekBar.getProgress(), FONT_STEPS.length)];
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
                onOverviewButton();
            }
        });
        // 页码胶囊点一下就跳页（省掉原来那个「跳页」按钮）
        pageInfoView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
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
        pageView.setNightMode(prefs.nightMode());
        txtView.setNight(night);
        txtView.setFontSizeSp(prefs.txtFontSize());
        applyNightIcon();
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am != null) pageView.setMemoryClass(am.getMemoryClass());
        topBar.post(new Runnable() {
            @Override
            public void run() {
                // 顶栏现在是悬浮胶囊（上边距 26dp + 高 46dp），留白按它算
                float d = getResources().getDisplayMetrics().density;
                int barInset = topBar.getHeight() + (int) (32 * d);
                pageView.setTopInset(barInset);
                // 右侧快速滚动条同样从胶囊下沿开始，顶端滑块才抓得到
                pageView.setFastBarInset(barInset);
                docxView.setFastBarInset(barInset);
                txtView.setFastBarInset(barInset);
            }
        });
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
                    quickSeek.setProgress(nearestIndex(ZOOM_STEPS, zoom));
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
                toggleNight();
            }
        });

        resolveAndOpen();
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

        if (type == DocItem.TYPE_DOCX) {
            epubMode = false;
            setOverviewButton(0, null);
            showReader(docxView);
            updateControls();
            if (file != null) openDocx(file);
            else openDocxUri(uri);
            return;
        }
        if (type == DocItem.TYPE_TXT) {
            epubMode = false;
            setOverviewButton(0, null);
            showReader(txtView);
            pageInfoView.setText("0%");
            if (file != null) openTxt(file);
            else openTxtUri(uri);
            updateControls();
            return;
        }
        if (type == DocItem.TYPE_EPUB) {
            showReader(txtView);
            setOverviewButton(R.drawable.ic_toc, getString(R.string.toc));
            epubMode = true;
            epubToc = null;
            pageInfoView.setText("…");
            if (file != null) openEpub(file);
            else openEpubUri(uri);
            updateControls();
            return;
        }
        if (type == DocItem.TYPE_PPTX) {
            epubMode = false;
            setOverviewButton(0, null);
            showReader(docxView);
            pageInfoView.setText("…");
            if (file != null) openPptx(file);
            else openPptxUri(uri);
            updateControls();
            Toast.makeText(this, R.string.pptx_hint, Toast.LENGTH_LONG).show();
            return;
        }
        if (type == DocItem.TYPE_PPT) {
            showUnsupported(getString(R.string.ppt_unsupported));
            return;
        }
        if (type == DocItem.TYPE_DOC) {
            showUnsupported(getString(R.string.unsupported_doc));
            return;
        }
        if (type != DocItem.TYPE_PDF) {
            showUnsupported(getString(R.string.unsupported_other));
            return;
        }

        lastPage = prefs.lastPage(docKey);
        epubMode = false;
        setOverviewButton(R.drawable.ic_grid, getString(R.string.overview));
        showReader(pageView);
        updateControls();
        if (file != null) {
            pageView.openFile(file);
        } else {
            openUri(uri);
        }
    }

    // ------------------------------------------------------------ 左上角快捷条 / 倍率锁定（v1.7）

    /** 按当前打开的文档类型切换快捷条：TXT 调字号、PDF 调倍率、docx 不显示。 */
    private void updateControls() {
        boolean pdf = pageView.getVisibility() == View.VISIBLE;
        boolean txt = txtView.getVisibility() == View.VISIBLE;
        quickMode = pdf ? QUICK_ZOOM : (txt ? QUICK_FONT : QUICK_NONE);
        applyQuickMode();
        applyNightIcon();      // 夜间按钮显示的是"当前状态"，换格式要跟着换
    }

    private void applyQuickMode() {
        if (quickBar == null) return;
        if (quickMode == QUICK_NONE) {
            quickBar.setVisibility(View.GONE);
            return;
        }
        quickSeeking = true;
        if (quickMode == QUICK_ZOOM) {
            quickSeek.setMax(ZOOM_STEPS.length - 1);
            float z = pageView.currentZoom();
            quickSeek.setProgress(nearestIndex(ZOOM_STEPS, z));
            quickLabel.setText(getString(R.string.quick_zoom, Math.round(z * 100)));
        } else {
            quickSeek.setMax(FONT_STEPS.length - 1);
            float sp = txtView.fontSizeSp();
            quickSeek.setProgress(nearestIndex(FONT_STEPS, sp));
            quickLabel.setText(getString(R.string.quick_font, Math.round(sp)));
        }
        quickSeeking = false;
        quickBar.setVisibility(topBar.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    /** 单击内容区：显示 / 隐藏顶栏与快捷条。 */
    private void toggleBars() {
        if (morePanelUi != null && morePanelUi.isShowing()) {
            hideMorePanel();
            return;
        }
        boolean show = topBar.getVisibility() != View.VISIBLE;
        topBar.setVisibility(show ? View.VISIBLE : View.GONE);
        quickBar.setVisibility(show && quickMode != QUICK_NONE ? View.VISIBLE : View.GONE);
    }

    private static int nearestIndex(float[] steps, float value) {
        int best = 0;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < steps.length; i++) {
            float d = Math.abs(steps[i] - value);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    private static int clampIndex(int i, int size) {
        return i < 0 ? 0 : (i >= size ? size - 1 : i);
    }

    /** TXT：打开本地文件（排版在视图后台线程做）。 */
    private void openTxt(File f) {
        txtView.openFile(f);
    }

    private void openTxtUri(Uri uri) {
        try {
            File tmp = new File(getCacheDir(), "incoming.txt");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showUnsupported(getString(R.string.forbidden));
                return;
            }
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            openTxt(tmp);
        } catch (Exception e) {
            showUnsupported(getString(R.string.txt_failed, String.valueOf(e.getMessage())));
        }
    }

    /** 优先直接使用可定位的文件描述符；不可用时复制到缓存目录再打开。 */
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
        try {
            File tmp = new File(getCacheDir(), "incoming.pdf");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showUnsupported(getString(R.string.forbidden));
                return;
            }
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            pageView.openFile(tmp);
        } catch (Exception e) {
            showUnsupported(getString(R.string.pdf_failed, String.valueOf(e.getMessage())));
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "document.pdf";
        return name;
    }

    private void showUnsupported(String message) {
        placeholder.setText(message);
        placeholder.setVisibility(View.VISIBLE);
    }

    private void showJumpDialog() {
        if (pageView.pageCount() <= 0) return;
        final EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER);
        edit.setText(String.valueOf(pageView.currentPage() + 1));
        edit.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.jump_title, pageView.pageCount()))
                .setView(edit)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            int p = Integer.parseInt(edit.getText().toString().trim());
                            pageView.jumpToPage(p - 1);
                        } catch (Exception e) {
                            Toast.makeText(ReaderActivity.this, R.string.jump, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void toggleNight() {
        if (txtView.getVisibility() == View.VISIBLE) {
            boolean n = !txtView.isNight();
            prefs.setDark(n);
            txtView.setNight(n);
            night = n;
            applyNightIcon();
            syncOverviewNight();
            return;
        }
        if (docxView.getVisibility() == View.VISIBLE) {
            boolean n = !docxView.isNight();
            prefs.setDark(n);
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

    private void openPptx(final File f) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final DocxModel model = PptxLoader.load(f);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxModel = model;      // PPTX 也走 DocxView，复制文字共用
                            docxView.setDocument(model);
                            pageInfoView.setText("0%");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxView.setError(getString(R.string.pptx_failed,
                                    String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        }, "pptx-load").start();
    }

    private void openPptxUri(Uri uri) {
        try {
            File tmp = new File(getCacheDir(), "incoming.pptx");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showUnsupported(getString(R.string.forbidden));
                return;
            }
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            openPptx(tmp);
        } catch (Exception e) {
            docxView.setError(getString(R.string.pptx_failed, String.valueOf(e.getMessage())));
        }
    }

    // ------------------------------------------------------------ EPUB（v1.9）

    /** 解析 EPUB 到缓存 txt，再用 TXT 视图显示（分块读取、字号、夜间都复用）。 */
    private void openEpub(final File f) {
        final File out = new File(getCacheDir(),
                "epub-" + Integer.toHexString(f.getAbsolutePath().hashCode()) + ".txt");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final EpubLoader.Result r = EpubLoader.load(f, out);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            epubToc = r.toc;
                            if (r.title != null && !r.title.isEmpty()) fileNameView.setText(r.title);
                            txtView.openFile(out);
                            pageInfoView.setText("0%");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showUnsupported(getString(R.string.epub_failed,
                                    String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        }, "epub-load").start();
    }

    private void openEpubUri(Uri uri) {
        try {
            File tmp = new File(getCacheDir(), "incoming.epub");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showUnsupported(getString(R.string.forbidden));
                return;
            }
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            openEpub(tmp);
        } catch (Exception e) {
            showUnsupported(getString(R.string.epub_failed, String.valueOf(e.getMessage())));
        }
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
        List<ReaderMorePanel.Row> rows = new ArrayList<>();
        boolean pdf = pageView.getVisibility() == View.VISIBLE;
        boolean docx = docxView.getVisibility() == View.VISIBLE;

        if (pdf) {
            rows.add(ReaderMorePanel.row(R.drawable.ic_grid, getString(R.string.overview),
                    "缩略图网格，一眼找到要跳的页", new Runnable() {
                        @Override
                        public void run() {
                            openOverview();
                        }
                    }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_jump, getString(R.string.jump),
                    "直接输入页码跳过去", new Runnable() {
                        @Override
                        public void run() {
                            showJumpDialog();
                        }
                    }));
            boolean atFitWidth = Math.abs(pageView.currentZoom() - 1f) < 0.01f;
            rows.add(new ReaderMorePanel.Row(R.drawable.ic_fit, getString(R.string.fit_width),
                    "页面宽度铺满屏幕（倍率回到 100%）", false, atFitWidth, new Runnable() {
                @Override
                public void run() {
                    pageView.setZoomLevel(1f);
                    prefs.setPdfZoom(docKey, 1f);
                }
            }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_keepon, getString(prefs.keepScreenOn()
                            ? R.string.keep_screen_on_off : R.string.keep_screen_on),
                    "阅读时不让屏幕自动熄灭", new Runnable() {
                        @Override
                        public void run() {
                            prefs.setKeepScreenOn(!prefs.keepScreenOn());
                            applyKeepScreenOn();
                        }
                    }));
            rows.add(ReaderMorePanel.row(R.drawable.ic_lock, getString(zoomLocked
                            ? R.string.locked_zoom : R.string.lock_zoom),
                    "固定缩放倍率，防止翻页时误触改大小", new Runnable() {
                        @Override
                        public void run() {
                            zoomLocked = !zoomLocked;
                            pageView.setZoomLocked(zoomLocked);
                        }
                    }));
        }
        if (docx) {
            rows.add(ReaderMorePanel.row(R.drawable.ic_copy, getString(R.string.copy_all),
                    "把整篇文字复制到剪贴板", new Runnable() {
                        @Override
                        public void run() {
                            copyAllText();
                        }
                    }));
        }
        rows.add(new ReaderMorePanel.Row(R.drawable.ic_close, getString(R.string.close_doc),
                "回到文件列表", true, false, new Runnable() {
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
    }

    private void applyKeepScreenOn() {
        if (prefs.keepScreenOn()) {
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
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final DocxModel model = DocxLoader.load(f);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxModel = model;
                            docxView.setDocument(model);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxModel = null;
                            docxView.setError(getString(R.string.docx_failed,
                                    String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        }, "docx-load").start();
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
        try {
            File tmp = new File(getCacheDir(), "incoming.docx");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showUnsupported(getString(R.string.forbidden));
                return;
            }
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            openDocx(tmp);
        } catch (Exception e) {
            docxView.setError(getString(R.string.docx_failed, String.valueOf(e.getMessage())));
        }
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
        if (overview != null && overview.isOpen()) {
            closeOverview();
            return;
        }
        super.onBackPressed();
    }
}
