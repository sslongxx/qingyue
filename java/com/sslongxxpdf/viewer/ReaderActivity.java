package com.sslongxxpdf.viewer;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * 阅读界面。当前版本渲染 PDF；docx / doc 走占位提示（后续版本迭代）。
 * 同时作为系统「打开方式 / 分享」的接收入口。
 */
public class ReaderActivity extends Activity implements PdfPageView.PdfListener {

    public static final String EXTRA_PATH = "path";

    private Prefs prefs;
    private DocxSaver saver;
    private PdfPageView pageView;
    private DocxView docxView;
    private TxtView txtView;
    private DocxEditSession editSession;
    private File docxSource;
    private Button btnEdit;
    private Button btnMore;
    private static final int REQ_SAVE_DOCX = 201;
    private TextView fileNameView, pageInfoView, placeholder;
    private View topBar;
    private Button btnJump, btnNight, btnClose, btnLock;

    // ---------- 左上角快捷调节条（v1.7）----------
    private static final int QUICK_NONE = 0;
    private static final int QUICK_FONT = 1;
    private static final int QUICK_ZOOM = 2;
    /** PDF 倍率档位（滑块）。 */
    private static final float[] ZOOM_STEPS = {0.5f, 0.8f, 1f, 1.2f, 1.5f, 2f};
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
        saver = new DocxSaver(this);
        night = prefs.dark();
        setTheme(night ? R.style.AppTheme_Dark : R.style.AppTheme);
        setContentView(R.layout.activity_reader);

        pageView = (PdfPageView) findViewById(R.id.pageView);
        docxView = (DocxView) findViewById(R.id.docxView);
        txtView = (TxtView) findViewById(R.id.txtView);
        quickBar = findViewById(R.id.quickBar);
        quickLabel = (TextView) findViewById(R.id.quickLabel);
        quickSeek = (SeekBar) findViewById(R.id.quickSeek);
        btnLock = (Button) findViewById(R.id.btnLock);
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
                    prefs.setPdfZoom(z);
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
        btnLock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomLocked = !zoomLocked;
                pageView.setZoomLocked(zoomLocked);
                btnLock.setText(zoomLocked ? R.string.locked_zoom : R.string.lock_zoom);
                btnLock.setAlpha(zoomLocked ? 1f : 0.8f);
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
        btnJump = (Button) findViewById(R.id.btnJump);
        btnNight = (Button) findViewById(R.id.btnNight);
        btnClose = (Button) findViewById(R.id.btnClose);
        btnEdit = (Button) findViewById(R.id.btnEdit);
        btnEdit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onEditButton();
            }
        });
        btnMore = (Button) findViewById(R.id.btnMore);
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMoreMenu();
            }
        });
        // 恢复上次的阅读偏好
        pageView.setFitMode(prefs.fitMode());
        pageView.setNightMode(prefs.nightMode());
        txtView.setNight(night);
        txtView.setFontSizeSp(prefs.txtFontSize());
        btnNight.setText(nightLabel(prefs.nightMode()));
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am != null) pageView.setMemoryClass(am.getMemoryClass());
        topBar.post(new Runnable() {
            @Override
            public void run() {
                pageView.setTopInset(topBar.getHeight());
                // 快捷条是浮层（GONE 时量不到高度），给它预留一个固定高度，
                // 免得 TXT 第一行被字号滑块挡住
                float d = getResources().getDisplayMetrics().density;
                txtView.setTopInset(topBar.getHeight() + (int) (42 * d));
                // 快捷条贴在顶栏下沿
                android.view.ViewGroup.LayoutParams lp = quickBar.getLayoutParams();
                if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                    ((android.widget.FrameLayout.LayoutParams) lp).topMargin =
                            topBar.getHeight() + (int) (4 * d);
                    quickBar.setLayoutParams(lp);
                }
            }
        });
        applyKeepScreenOn();
        docxView.setParaTapListener(new DocxView.ParaTapListener() {
            @Override
            public void onParagraphTap(int paraIndex) {
                editParagraph(paraIndex);
            }

            @Override
            public void onParagraphLongPress(int paraIndex) {
                paragraphMenu(paraIndex);
            }
        });

        pageView.setZoomListener(new ZoomScrollView.ZoomListener() {
            @Override
            public void onZoomSettled(float zoom) {
                if (pageView.getVisibility() != View.VISIBLE) return;
                prefs.setPdfZoom(zoom);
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
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnJump.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showJumpDialog();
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
        int type = DocItem.typeOf(docName);
        if (type == DocItem.TYPE_OTHER) {
            // 有些分享方给的名字没扩展名，只能看 MIME
            String mime = it != null ? it.getType() : getIntent().getType();
            if (mime != null) {
                if (mime.startsWith("text/")) type = DocItem.TYPE_TXT;
                else if ("application/pdf".equals(mime)) type = DocItem.TYPE_PDF;
            }
        }

        if (type == DocItem.TYPE_DOCX) {
            showReader(docxView);
            btnJump.setVisibility(View.GONE);
            btnEdit.setVisibility(View.VISIBLE);
            updateControls();
            if (file != null) openDocx(file);
            else openDocxUri(uri);
            return;
        }
        if (type == DocItem.TYPE_TXT) {
            showReader(txtView);
            btnJump.setVisibility(View.GONE);
            btnEdit.setVisibility(View.GONE);
            btnMore.setVisibility(View.GONE);
            pageInfoView.setText("0%");
            if (file != null) openTxt(file);
            else openTxtUri(uri);
            updateControls();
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
        btnMore.setVisibility(View.VISIBLE);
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
        btnLock.setVisibility(pdf ? View.VISIBLE : View.GONE);
        quickMode = pdf ? QUICK_ZOOM : (txt ? QUICK_FONT : QUICK_NONE);
        applyQuickMode();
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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SAVE_DOCX && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            writeTo(data.getData());
        }
    }

    private void showUnsupported(String message) {
        placeholder.setText(message);
        placeholder.setVisibility(View.VISIBLE);
        btnJump.setEnabled(false);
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
            btnNight.setText(n ? R.string.day : R.string.night);
            return;
        }
        if (docxView.getVisibility() == View.VISIBLE) {
            boolean n = !docxView.isNight();
            prefs.setDark(n);
            docxView.setNight(n);
            night = n;
            btnNight.setText(n ? R.string.day : R.string.night);
            return;
        }
        // PDF：日间 → 智能反色 → 暗色 → 日间
        int mode = (pageView.nightModeValue() + 1) % 3;
        pageView.setNightMode(mode);
        prefs.setNightMode(mode);
        night = mode != PdfPageView.NIGHT_OFF;
        btnNight.setText(nightLabel(mode));
    }

    /** 按钮显示"下一个模式"的名字，和「跳页/关闭」的动作式文案保持一致。 */
    private int nightLabel(int mode) {
        if (mode == PdfPageView.NIGHT_INVERT) return R.string.night_dim;
        if (mode == PdfPageView.NIGHT_DIM) return R.string.day;
        return R.string.night;
    }

    private void showMoreMenu() {
        PopupMenu m = new PopupMenu(this, btnMore);
        m.getMenu().add(0, 1, 0, R.string.fit_width);
        m.getMenu().add(0, 2, 1, R.string.fit_page);
        m.getMenu().add(0, 3, 2, prefs.keepScreenOn()
                ? R.string.keep_screen_on_off : R.string.keep_screen_on);
        m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                int id = item.getItemId();
                if (id == 1) {
                    pageView.setFitMode(PdfPageView.FIT_WIDTH);
                    prefs.setFitMode(PdfPageView.FIT_WIDTH);
                } else if (id == 2) {
                    pageView.setFitMode(PdfPageView.FIT_PAGE);
                    prefs.setFitMode(PdfPageView.FIT_PAGE);
                } else if (id == 3) {
                    prefs.setKeepScreenOn(!prefs.keepScreenOn());
                    applyKeepScreenOn();
                }
                return true;
            }
        });
        m.show();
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

    /** docx 解析放后台线程，避免大文档卡住界面。 */
    private void openDocx(final File f) {
        docxSource = f;
        backupOriginal(f);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final DocxModel model = DocxLoader.load(f);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxView.setDocument(model);
                            editSession = new DocxEditSession(model);
                            docxView.setSession(editSession);
                            btnEdit.setVisibility(View.VISIBLE);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            docxView.setError(getString(R.string.docx_failed,
                                    String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        }, "docx-load").start();
    }

    /** 打开时把原文件备份到应用私有目录（实现见 DocxSaver）：改坏了也能找回。 */
    private void backupOriginal(File src) {
        saver.backup(src, docName);
    }

    // ------------------------------------------------------------ 编辑（v1.3）

    private void onEditButton() {
        if (docxView == null || docxView.getVisibility() != View.VISIBLE) return;
        if (!docxView.editMode()) {
            docxView.setEditMode(true);
            btnEdit.setText(R.string.edit_done);
            Toast.makeText(this, R.string.edit_hint, Toast.LENGTH_LONG).show();
            return;
        }
        final boolean canUndo = editSession != null && editSession.canUndo();
        final boolean canRedo = editSession != null && editSession.canRedo();
        final boolean dirty = editSession != null && editSession.isDirty();
        final String[] items = {
                getString(R.string.edit_undo) + (canUndo ? "" : "（—）"),
                getString(R.string.edit_redo) + (canRedo ? "" : "（—）"),
                getString(R.string.edit_save_as),
                getString(R.string.edit_exit)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.edit_menu_title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            if (canUndo) {
                                editSession.undo();
                                docxView.setSession(editSession);
                            }
                        } else if (which == 1) {
                            if (canRedo) {
                                editSession.redo();
                                docxView.setSession(editSession);
                            }
                        } else if (which == 2) {
                            saveAs();
                        } else {
                            exitEdit(dirty);
                        }
                    }
                })
                .show();
    }

    private void exitEdit(boolean dirty) {
        if (dirty) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.edit_discard_title)
                    .setMessage(R.string.edit_discard_msg)
                    .setPositiveButton(R.string.discard, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            leaveEditMode(true);
                        }
                    })
                    .setNeutralButton(R.string.edit_save_as, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            saveAs();
                        }
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        } else {
            leaveEditMode(false);
        }
    }

    private void leaveEditMode(boolean discard) {
        if (discard && editSession != null) {
            editSession.reset();
            docxView.setSession(editSession);
        }
        docxView.setEditMode(false);
        btnEdit.setText(R.string.edit);
    }

    private void editParagraph(final int idx) {
        if (editSession == null) return;
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(3);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setText(editSession.textOf(idx));
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.edit_para_title, idx + 1))
                .setView(et)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        editSession.setText(idx, et.getText().toString());
                        docxView.setSession(editSession);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void paragraphMenu(final int idx) {
        if (editSession == null) return;
        final boolean top = editSession.isTopLevel(idx);
        final String[] items = {
                getString(R.string.edit_text),
                getString(R.string.edit_insert_after),
                getString(R.string.edit_delete),
                getString(R.string.align_title)
        };
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.edit_para_title, idx + 1))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            editParagraph(idx);
                        } else if (which == 1) {
                            insertParagraph(idx, top);
                        } else if (which == 2) {
                            deleteParagraph(idx, top);
                        } else {
                            alignMenu(idx);
                        }
                    }
                })
                .show();
    }

    private void insertParagraph(final int idx, boolean top) {
        if (!top) {
            Toast.makeText(this, R.string.edit_not_top_level, Toast.LENGTH_LONG).show();
            return;
        }
        final int id = editSession.insertAfter(idx);
        docxView.setSession(editSession);
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(2);
        new AlertDialog.Builder(this)
                .setTitle(R.string.edit_new_para_title)
                .setView(et)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        editSession.setInsertText(id, et.getText().toString());
                        docxView.setSession(editSession);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteParagraph(int idx, boolean top) {
        if (!top) {
            Toast.makeText(this, R.string.edit_not_top_level, Toast.LENGTH_LONG).show();
            return;
        }
        if (idx >= editSession.paragraphCount() - 1) {
            Toast.makeText(this, R.string.edit_last_para_keep, Toast.LENGTH_SHORT).show();
            return;
        }
        editSession.setDeleted(idx, true);
        docxView.setSession(editSession);
    }

    private void alignMenu(final int idx) {
        final String[] items = {
                getString(R.string.align_left),
                getString(R.string.align_center),
                getString(R.string.align_right),
                getString(R.string.align_justify)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.align_title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        int align = which == 0 ? DocxModel.ALIGN_LEFT
                                : which == 1 ? DocxModel.ALIGN_CENTER
                                : which == 2 ? DocxModel.ALIGN_RIGHT
                                : DocxModel.ALIGN_JUSTIFY;
                        editSession.setAlign(idx, align);
                        docxView.setSession(editSession);
                    }
                })
                .show();
    }

    private void saveAs() {
        if (docxSource == null || editSession == null) return;
        if (!editSession.isDirty()) {
            Toast.makeText(this, R.string.save_nothing, Toast.LENGTH_SHORT).show();
            return;
        }
        String name = DocxSaver.suggestName(docName);
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        i.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(i, REQ_SAVE_DOCX);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.save_failed, String.valueOf(e)),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 生成新文件 → 回读校验 → 通过后才写到你选的位置（实现见 DocxSaver）。 */
    private void writeTo(Uri target) {
        Toast.makeText(this, R.string.save_running, Toast.LENGTH_SHORT).show();
        saver.saveTo(docxSource, editSession, target, new DocxSaver.Callback() {
            @Override
            public void onFinished(String error) {
                if (error == null) {
                    Toast.makeText(ReaderActivity.this, R.string.save_ok, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(ReaderActivity.this,
                            getString(R.string.save_failed, error), Toast.LENGTH_LONG).show();
                }
            }
        });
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
        float saved = prefs.pdfZoom();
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
        // PdfPageView 自身会把错误信息画在页面上；这里只收拢按钮状态
        btnJump.setEnabled(false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (docKey != null && pageView != null && pageView.pageCount() > 0) {
            prefs.setLastPage(docKey, pageView.currentPage());
            prefs.setPdfZoom(pageView.currentZoom());
        }
    }

    @Override
    protected void onDestroy() {
        if (pageView != null) pageView.close();
        if (txtView != null) txtView.close();
        super.onDestroy();
    }
}
