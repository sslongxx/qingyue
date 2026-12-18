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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        setTheme(prefs.dark() ? R.style.AppTheme_Dark : R.style.AppTheme);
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
        SystemBars.lightIcons(this, !prefs.dark());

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
                refresh();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 隐私政策还没确认（首启弹窗还开着）时什么都不做：不申请权限、不列目录。
        // 点「不同意」会直接 finish()；点「同意并继续」由 PrivacyGate 回调 refresh()。
        if (!prefs.privacyAccepted()) return;
        refresh();
    }

    /**
     * 隐私确认通过之后的首页刷新：权限提示、首次自动申请存储权限、读当前目录。
     *
     * <p>v2.9.8 从 onResume 抽出来。以前这段直接写在 onResume 里，而 {@code AlertDialog.show()}
     * 不阻塞生命周期——首启时 {@code onCreate} 弹完隐私框，{@code onResume} 立刻执行，
     * 于是用户还没点同意，Android 7–10 就先弹了系统存储权限框（两个框叠在一起），
     * 目录也已经开始读了。隐私政策写的是"点击同意后"，实现必须与它一致。</p>
     */
    private void refresh() {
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
        load(current);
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
        load(current);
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
            if (parent != null && parent.getAbsolutePath().startsWith(root.getAbsolutePath())) {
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
        // 兜底：隐私政策没确认过就不读存储（正常路径在 onResume / refresh 已经拦过）
        if (!prefs.privacyAccepted()) return;
        final File dir = dirIn == null ? FileScanner.root() : dirIn;
        current = dir;
        // 每次请求一个序号：onResume 和连续点目录可能同时有多个列举在跑，
        // 回调时只有最后一次请求的结果能上屏（v2.9.9）。
        final int seq = ++loadSeq;

        pathView.setText(dir.getAbsolutePath());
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
                List<DocItem> found = FileScanner.list(dir);
                boolean readable = dir.listFiles() != null;
                return new DirList(found, readable);
            }
        }, new BackgroundLoad.Done<DirList>() {
            @Override
            public void run(DirList res) {
                if (seq != loadSeq || !prefs.privacyAccepted()) return;
                applyDirList(res);
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                if (seq != loadSeq || !prefs.privacyAccepted()) return;
                applyDirList(new DirList(new ArrayList<DocItem>(), false));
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
    private void applyDirList(DirList res) {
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
                h.meta.setText(formatSize(it.size) + "  ·  " + formatDate(it.modified));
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
