package com.QingYue.viewer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 文件列表：浏览存储目录 + 系统「打开文件」入口。 */
public class MainActivity extends Activity {

    private static final int REQ_STORAGE_LEGACY = 101;
    private static final int REQ_OPEN_DOCUMENT = 102;

    private Prefs prefs;
    private ListView listView;
    private TextView pathView, emptyView, hintView, titleView, countView;
    private ImageButton btnUp, btnOpen, btnSettings;
    private TextView btnGrant;
    /** 空文件夹时的整块提示（图标 + 文字）。 */
    private View emptyGroup;
    /** 卡片底色：用来给类型图标配一块"淡色底"。 */
    private int cardBgColor;
    /** 次要文字色（路径、元信息、类型标签共用）。 */
    private int subTextColor;
    private final List<DocItem> items = new ArrayList<>();
    private Adapter adapter;
    private File current;
    private boolean autoAsked;
    /** 目录列举请求序号：只让最后一次请求的结果上屏。 */
    private int loadSeq;
    /** 是否已发起过至少一次目录加载；用于 onResume 时避免同目录重复扫描。 */
    private boolean loadedOnce;
    /** 上一次刷新时的存储权限状态；权限变化时即使 onResume 也要重扫。 */
    private boolean lastAccessOk;
    /** 上次加载时已反映的查看记录版本号（按查看时间排序时，返回首页据此刷新）。 */
    private int loadedViewedRev;
    /** 本次加载创建时实际应用的主题是否为深色；返回首页时据此判断要不要重建换主题。 */
    private boolean appliedMainNight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        appliedMainNight = prefs.isMainNight(this);
        setTheme(appliedMainNight ? R.style.AppTheme_Dark : R.style.AppTheme);
        setContentView(R.layout.activity_main);

        titleView = (TextView) findViewById(R.id.title);
        pathView = (TextView) findViewById(R.id.path);
        listView = (ListView) findViewById(R.id.list);
        emptyView = (TextView) findViewById(R.id.empty);
        emptyGroup = findViewById(R.id.emptyGroup);
        hintView = (TextView) findViewById(R.id.hint);
        countView = (TextView) findViewById(R.id.count);
        btnUp = (ImageButton) findViewById(R.id.btnUp);
        btnOpen = (ImageButton) findViewById(R.id.btnOpen);
        btnSettings = (ImageButton) findViewById(R.id.btnSettings);
        btnGrant = (TextView) findViewById(R.id.btnGrant);
        cardBgColor = ThemeColors.resolve(this, R.attr.cardBg, 0xFFFFFFFF);
        subTextColor = ThemeColors.resolve(this, R.attr.subText, 0xFF5F6B7D);

        // Android 15+ 且 targetSdk>=35 时窗口是 edge-to-edge 的：标题区要给状态栏让位，
        // 列表底部要给手势条让位，否则第一行文字贴着时间、最后一行点不到。
        final View header = findViewById(R.id.header);
        final int baseHeaderTop = header == null ? 0 : header.getPaddingTop();
        // 贴着屏幕底的不是列表，是列表下面那行「共 N 个文档」。给列表加底部留白
        // 会在列表和这行之间多出一块空白，反而更怪；让这行自己避让手势条才对。
        final int baseCountBottom = countView == null ? 0 : countView.getPaddingBottom();
        SystemBars.listen(this, new SystemBars.Listener() {
            @Override
            public void onBars(int top, int bottom) {
                if (header != null) {
                    header.setPadding(header.getPaddingLeft(), baseHeaderTop + top,
                            header.getPaddingRight(), header.getPaddingBottom());
                }
                if (countView != null) {
                    countView.setPadding(countView.getPaddingLeft(), countView.getPaddingTop(),
                            countView.getPaddingRight(), baseCountBottom + bottom);
                }
            }
        });
        SystemBars.lightIcons(this, !appliedMainNight);

        adapter = new Adapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                DocItem item = adapter.itemAt(position);
                if (item != null) onItemClicked(item);
            }
        });

        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDocument();
            }
        });
        btnUp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goUp();
            }
        });
        // 长按「上一级」直接回存储根目录（层级很深时少点几下）
        btnUp.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                File root = FileScanner.root();
                if (current != null
                        && !current.getAbsolutePath().equals(root.getAbsolutePath())) {
                    current = root;
                    prefs.setLastDir(current.getAbsolutePath());
                    load(current);
                    Toast.makeText(MainActivity.this, R.string.at_root, Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestStorageAccess();
            }
        });

        // 首次启动先确认隐私政策（v2.9.6）：政策里写的是"点击同意"，实现必须真的是点击，
        // 不能靠"安装即同意"。不同意就退出，见 PrivacyGate 的注释。
        // 放在 onCreate 最后：回调里会用到上面刚建好的视图与 adapter。
        // v2.9.8：用户点「同意并继续」之后才调 refresh() 去申请权限、读目录；在那之前
        // onResume() 会因为 privacyAccepted() 为 false 直接返回，不会碰存储。
        PrivacyGate.askIfNeeded(this, prefs, new PrivacyGate.OnAgreed() {
            @Override
            public void onAgreed() {
                refresh(true);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 隐私政策还没确认（首启弹窗还开着）时什么都不做：不申请权限、不列目录。
        // 点「不同意」会直接 finish()；点「同意并继续」由 PrivacyGate 回调 refresh()。
        if (!prefs.privacyAccepted()) return;
        // 在设置页改了首页夜间开关 / 跟随系统后返回：主题变了就重建首页，
        // 让 setTheme、取色与状态栏图标一起更新（v2.11.5）
        if (prefs.isMainNight(this) != appliedMainNight) {
            recreate();
            return;
        }
        refresh(false);
    }

    /**
     * 隐私确认通过之后的首页刷新：权限提示、首次自动申请存储权限、读当前目录。
     *
     * <p>v2.9.8 从 onResume 抽出来。以前这段直接写在 onResume 里，而 {@code AlertDialog.show()}
     * 不阻塞生命周期——首启时 {@code onCreate} 弹完隐私框，{@code onResume} 立刻执行，
     * 于是用户还没点同意，Android 7–10 就先弹了系统存储权限框（两个框叠在一起），
     * 目录也已经开始读了。隐私政策写的是"点击同意后"，实现必须与它一致。</p>
     */
    private void refresh(boolean forceLoad) {
        if (current == null) current = initialDir();
        boolean ok = hasStorageAccess();
        btnGrant.setVisibility(ok ? View.GONE : View.VISIBLE);
        hintView.setVisibility(ok ? View.GONE : View.VISIBLE);
        if (!ok) hintView.setText(R.string.grant_hint);
        // Android 9 / 10：首次进入自动申请一次存储权限，少一次手动点击
        if (!ok && !autoAsked && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            autoAsked = true;
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQ_STORAGE_LEGACY);
        }
        // v2.10.0：从阅读页/设置页返回时，已加载过且权限状态没变就不再重扫同一目录，
        // 避免列表跳动、滚动位置被重置；首次进入、授权/撤销、切换目录或排序时照常加载。
        boolean accessChanged = ok != lastAccessOk;
        lastAccessOk = ok;
        // 按查看时间排序时，刚打开过文档（查看记录版本号变化）就要重新排序并刷新「查看于」，
        // 否则返回首页仍是旧的「尚未查看」（v2.11.2）
        boolean viewedChanged = prefs.sortMode() == FileScanner.SORT_VIEWED
                && prefs.viewedRev() != loadedViewedRev;
        if (forceLoad || !loadedOnce || accessChanged) {
            load(current);
        } else if (viewedChanged) {
            // 只是查看时间变化导致的重新排序：保留原来的滚动位置（v2.11.5）
            load(current, true);
        }
    }

    /**
     * 起始目录：读上一次停留在哪（仍然存在才用），否则存储根目录。
     *
     * <p>v2.9.8 起从 onCreate 挪到这里按需调用——{@code File.isDirectory()} 对
     * 外置存储是一次 stat，放在 onCreate 里等于用户还没同意隐私政策就先摸了存储。</p>
     */
    private File initialDir() {
        String last = prefs.lastDir();
        if (last != null) {
            File f = new File(last);
            if (f.isDirectory()) return f;
        }
        return FileScanner.root();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh(true);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_DOCUMENT && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
                // 部分 provider 不支持持久化授权，忽略即可
            }
            ReaderActivity.open(this, uri, null);
        }
    }

    @Override
    public void onBackPressed() {
        File root = FileScanner.root();
        if (current != null && !current.getAbsolutePath().equals(root.getAbsolutePath())) {
            goUp();
            return;
        }
        super.onBackPressed();
    }

    // ---------- 权限 ----------

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // "所有文件访问权限"是敏感权限，直接把人甩到系统设置页会让人怀疑；
            // 先说明"为什么需要、会读到什么、不会读到什么"，再跳转。
            new android.app.AlertDialog.Builder(this)
                    .setTitle(R.string.perm_title)
                    .setMessage(R.string.perm_reason)
                    .setPositiveButton(R.string.perm_go, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            openAllFilesSettings();
                        }
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                REQ_STORAGE_LEGACY);
    }

    /** 跳系统的"所有文件访问权限"页面；个别 ROM 没有应用专属页时退回总列表。 */
    private void openAllFilesSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e2) {
                Toast.makeText(this, R.string.forbidden, Toast.LENGTH_LONG).show();
            }
        }
    }

    // ---------- 文件操作 ----------

    private void pickDocument() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/msword",
                "text/plain",
                "application/epub+zip",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.ms-powerpoint"});
        try {
            startActivityForResult(i, REQ_OPEN_DOCUMENT);
        } catch (Exception e) {
            Toast.makeText(this, R.string.forbidden, Toast.LENGTH_LONG).show();
        }
    }

    private void onItemClicked(DocItem item) {
        if (item.isDir) {
            current = item.file;
            prefs.setLastDir(current.getAbsolutePath());
            load(current);
            return;
        }
        if (item.file != null) {
            ReaderActivity.open(this, null, item.file);
        } else if (item.uri != null) {
            ReaderActivity.open(this, item.uri, null);
        }
    }

    private void goUp() {
        File root = FileScanner.root();
        if (current == null) {
            current = root;
        } else {
            File parent = current.getParentFile();
            // 不能用裸 startsWith：/storage/emulated/0xxx 也会被误判成在根目录内
            String rootPath = root.getAbsolutePath();
            if (parent != null && (parent.equals(root)
                    || parent.getAbsolutePath().startsWith(rootPath + File.separator))) {
                current = parent;
            } else {
                current = root;
            }
        }
        prefs.setLastDir(current.getAbsolutePath());
        load(current);
    }

    /** 后台列举目录的结果：条目列表 + 目录是否可读。 */
    private static final class DirList {
        final List<DocItem> items;
        final boolean readable;

        DirList(List<DocItem> items, boolean readable) {
            this.items = items;
            this.readable = readable;
        }
    }

    private void load(final File dirIn) {
        load(dirIn, false);
    }

    private void load(final File dirIn, final boolean keepScroll) {
        // 兜底：隐私政策没确认过就不读存储（正常路径在 onResume / refresh 已经拦过）
        if (!prefs.privacyAccepted()) return;
        final File dir = dirIn == null ? FileScanner.root() : dirIn;
        current = dir;
        loadedOnce = true;
        loadedViewedRev = prefs.viewedRev();
        // 每次请求一个序号：onResume 和连续点目录可能同时有多个列举在跑，
        // 回调时只有最后一次请求的结果能上屏（v2.9.9）。
        final int seq = ++loadSeq;
        final int sortMode = prefs.sortMode();

        pathView.setText(displayPath(dir));
        String dirName = dir.getName();
        titleView.setText(dirName == null || dirName.length() == 0
                ? getString(R.string.app_name) : dirName);
        boolean atRoot = dir.getAbsolutePath().equals(FileScanner.root().getAbsolutePath());
        btnUp.setEnabled(!atRoot);
        btnUp.setAlpha(atRoot ? 0.35f : 1f);

        // 目录列举（listFiles + 每项 isDirectory）挪到后台线程，避免大目录卡 UI
        BackgroundLoad.load("dir-list", new BackgroundLoad.Job<DirList>() {
            @Override
            public DirList run() {
                List<DocItem> found = FileScanner.list(dir, sortMode, prefs);
                boolean readable = dir.listFiles() != null;
                return new DirList(found, readable);
            }
        }, new BackgroundLoad.Done<DirList>() {
            @Override
            public void run(DirList res) {
                if (seq != loadSeq || !prefs.privacyAccepted()) return;
                applyDirList(res, keepScroll);
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                if (seq != loadSeq || !prefs.privacyAccepted()) return;
                applyDirList(new DirList(new ArrayList<DocItem>(), false), keepScroll);
            }
        }, new BackgroundLoad.Poster() {
            @Override
            public void post(Runnable r) {
                runOnUiThread(r);
            }
        }, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return !isFinishing() && !isDestroyed();
            }
        });
    }

    /** 把后台列举结果刷到列表和空状态（已在主线程、且请求序号有效）。 */
    private void applyDirList(DirList res, boolean keepScroll) {
        // 保留滚动位置时记录当前首个可见条目（按文档键定位，查看时间排序重排后仍能找回它）
        int firstPos = 0;
        int topOffset = 0;
        String anchorKey = null;
        if (keepScroll && listView.getChildCount() > 0) {
            firstPos = listView.getFirstVisiblePosition();
            View firstChild = listView.getChildAt(0);
            topOffset = firstChild == null ? 0
                    : firstChild.getTop() - listView.getPaddingTop();
            DocItem anchor = adapter.itemAt(firstPos);
            if (anchor != null) anchorKey = anchor.key();
        }
        items.clear();
        items.addAll(res.items);
        adapter.setItems(res.items);

        if (!res.readable) {
            emptyView.setText(R.string.no_permission_dir);
            emptyGroup.setVisibility(View.VISIBLE);
        } else if (res.items.isEmpty()) {
            emptyView.setText(R.string.empty_dir);
            emptyGroup.setVisibility(View.VISIBLE);
        } else {
            emptyGroup.setVisibility(View.GONE);
        }
        countView.setText(getString(R.string.file_count, FileScanner.countDocs(res.items)));
        // 进入新目录 / 切换排序 / 授权后刷新回到列表顶部；
        // 仅因查看时间变化而重排时保留原来的首个可见条目与像素偏移（v2.11.5）
        if (keepScroll) {
            int pos = anchorKey == null ? firstPos : adapter.indexOfKey(anchorKey);
            if (pos < 0) pos = firstPos;
            listView.setSelectionFromTop(pos, topOffset);
        } else {
            listView.setSelection(0);
        }
    }

    /** 首页路径显示：存储根目录写成「内部存储」，其下用「内部存储 / Download / …」代替长绝对路径。 */
    private String displayPath(File dir) {
        String root = FileScanner.root().getAbsolutePath();
        String full = dir.getAbsolutePath();
        if (full.equals(root)) return getString(R.string.storage_root);
        if (full.startsWith(root + File.separator)) {
            String rel = full.substring(root.length() + 1);
            return getString(R.string.storage_root) + " / " + rel.replace(File.separator, " / ");
        }
        return full;
    }

    /** 点一次换一次：名称 → 查看时间 → 导入时间 → 名称。 */
    private void cycleSort() {
        int cur = prefs.sortMode();
        int next = cur == FileScanner.SORT_NAME ? FileScanner.SORT_VIEWED
                : cur == FileScanner.SORT_VIEWED ? FileScanner.SORT_TIME
                : FileScanner.SORT_NAME;
        prefs.setSortMode(next);
        // 排序状态看分组标题右侧文字即可；不再弹 Toast（连续点会排队刷屏，v2.11.3）
        load(current);
    }

    // ---------- 列表适配器 ----------

    private int colorFor(int type) {
        switch (type) {
            case DocItem.TYPE_PDF:
                return getResources().getColor(R.color.type_pdf);
            case DocItem.TYPE_DOCX:
            case DocItem.TYPE_DOC:
                return getResources().getColor(R.color.type_docx);
            case DocItem.TYPE_TXT:
                return getResources().getColor(R.color.type_txt);
            case DocItem.TYPE_EPUB:
                return getResources().getColor(R.color.type_epub);
            case DocItem.TYPE_PPTX:
            case DocItem.TYPE_PPT:
                return getResources().getColor(R.color.type_pptx);
            default:
                return getResources().getColor(R.color.type_dir);
        }
    }

    /** 把类型色淡化后铺在图标底下（比值越小越淡）。 */
    private int tintOver(int color, float ratio) {
        int r = Math.round(Color.red(color) * ratio + Color.red(cardBgColor) * (1 - ratio));
        int g = Math.round(Color.green(color) * ratio + Color.green(cardBgColor) * (1 - ratio));
        int b = Math.round(Color.blue(color) * ratio + Color.blue(cardBgColor) * (1 - ratio));
        return Color.rgb(r, g, b);
    }

    private GradientDrawable typeTile(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(getResources().getDisplayMetrics().density * 12f);
        d.setColor(tintOver(color, 0.14f));
        return d;
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    private static String formatDate(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(millis));
    }

    private static String formatDateTime(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }

    private static final class Row {
        /** 非空表示这是一个列表项；为空表示分组标题。 */
        final DocItem item;
        final String title;
        /** 0 单行 1 组首 2 组中 3 组尾。 */
        final int bg;
        final boolean divider;

        Row(DocItem item, String title, int bg, boolean divider) {
            this.item = item;
            this.title = title;
            this.bg = bg;
            this.divider = divider;
        }
    }

    private final class Adapter extends BaseAdapter {
        private static final int BG_SINGLE = 0;
        private static final int BG_TOP = 1;
        private static final int BG_MID = 2;
        private static final int BG_BOTTOM = 3;

        private final List<Row> rows = new ArrayList<>();

        /** 把平铺的文件列表按「文件夹 / 文档」分组，生成带首中尾样式的显示行。 */
        void setItems(List<DocItem> src) {
            rows.clear();
            List<DocItem> dirs = new ArrayList<>();
            List<DocItem> docs = new ArrayList<>();
            if (src != null) {
                for (DocItem it : src) {
                    if (it.isDir) dirs.add(it);
                    else docs.add(it);
                }
            }
            if (!dirs.isEmpty()) appendGroup(getString(R.string.folder_label), dirs);
            if (!docs.isEmpty()) appendGroup(getString(R.string.group_docs), docs);
            notifyDataSetChanged();
        }

        private void appendGroup(String title, List<DocItem> group) {
            rows.add(new Row(null, title + " · " + group.size(), 0, false));
            int n = group.size();
            for (int i = 0; i < n; i++) {
                int bg = n == 1 ? BG_SINGLE
                        : (i == 0 ? BG_TOP : (i == n - 1 ? BG_BOTTOM : BG_MID));
                rows.add(new Row(group.get(i), null, bg, i < n - 1));
            }
        }

        /** 位置对应的文档项；分组标题行返回 null。 */
        DocItem itemAt(int position) {
            if (position < 0 || position >= rows.size()) return null;
            return rows.get(position).item;
        }

        /** 按文档键找回重排后的显示位置；找不到返回 -1。 */
        int indexOfKey(String key) {
            if (key == null) return -1;
            for (int i = 0; i < rows.size(); i++) {
                DocItem it = rows.get(i).item;
                if (it != null && key.equals(it.key())) return i;
            }
            return -1;
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).item == null ? 0 : 1;
        }

        private int backgroundFor(int bg) {
            switch (bg) {
                case BG_TOP: return R.drawable.home_row_top;
                case BG_MID: return R.drawable.home_row_mid;
                case BG_BOTTOM: return R.drawable.home_row_bottom;
                default: return R.drawable.home_card_bg;
            }
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = rows.get(position);
            if (row.item == null) {
                View hv = convertView;
                if (hv == null) {
                    hv = LayoutInflater.from(MainActivity.this)
                            .inflate(R.layout.item_header, parent, false);
                }
                ((TextView) hv.findViewById(R.id.headerTitle)).setText(row.title);
                final TextView sort = (TextView) hv.findViewById(R.id.headerSort);
                // 排序按钮只出现在最上方的第一个分组标题行，和「文档 · N」同一行；
                // 整行和按钮都可点，避免 12sp 小字点击区太窄点不中（v2.10.2）
                if (position == 0) {
                    sort.setVisibility(View.VISIBLE);
                    int mode = prefs.sortMode();
                    sort.setText(mode == FileScanner.SORT_VIEWED ? R.string.sort_by_viewed
                            : mode == FileScanner.SORT_TIME ? R.string.sort_by_time
                            : R.string.sort_by_name);
                    View.OnClickListener next = new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            cycleSort();
                        }
                    };
                    sort.setOnClickListener(next);
                    hv.setOnClickListener(next);
                    hv.setClickable(true);
                } else {
                    sort.setVisibility(View.GONE);
                    hv.setOnClickListener(null);
                    hv.setClickable(false);
                }
                return hv;
            }

            // ViewHolder 复用（v2.8.2）：convertView 非空时直接取 tag 里的子视图引用，
            // 不再每行每帧重复 findViewById（列表快速滚动时能明显少掉查找与 GC 压力）。
            View v = convertView;
            ViewHolder h;
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_file, parent, false);
                h = new ViewHolder();
                h.badge = (ImageView) v.findViewById(R.id.badge);
                h.name = (TextView) v.findViewById(R.id.name);
                h.meta = (TextView) v.findViewById(R.id.meta);
                h.typeLabel = (TextView) v.findViewById(R.id.typeLabel);
                h.divider = v.findViewById(R.id.divider);
                v.setTag(h);
            } else {
                h = (ViewHolder) v.getTag();
            }
            DocItem it = row.item;

            int color = it.isDir ? getResources().getColor(R.color.type_dir) : colorFor(it.type);
            h.name.setText(it.name);
            h.badge.setImageResource(it.isDir ? R.drawable.ic_folder : R.drawable.ic_file);
            h.badge.setColorFilter(color);
            h.badge.setBackground(typeTile(color));
            // 左侧色块已经提供类型识别，右侧标签用中性色，避免一屏太多颜色
            h.typeLabel.setTextColor(subTextColor);
            h.divider.setVisibility(row.divider ? View.VISIBLE : View.GONE);
            v.setBackgroundResource(backgroundFor(row.bg));
            if (it.isDir) {
                h.typeLabel.setText("目录");
                h.meta.setText(getString(R.string.folder_label));
            } else {
                h.typeLabel.setText(it.badge());
                if (prefs.sortMode() == FileScanner.SORT_VIEWED) {
                    long seen = prefs.viewedAt(it.key());
                    String when = seen > 0
                            ? getString(R.string.viewed_on, formatDateTime(seen))
                            : getString(R.string.not_viewed);
                    h.meta.setText(formatSize(it.size) + "  ·  " + when);
                } else {
                    h.meta.setText(formatSize(it.size) + "  ·  " + formatDate(it.modified));
                }
            }
            return v;
        }

        /** getView 的复用标签：缓存一行的子视图引用。 */
        private final class ViewHolder {
            ImageView badge;
            TextView name;
            TextView meta;
            TextView typeLabel;
            View divider;
        }
    }
}
