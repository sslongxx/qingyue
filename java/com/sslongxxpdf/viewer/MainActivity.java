package com.sslongxxpdf.viewer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.widget.Button;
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
    private TextView pathView, emptyView, hintView, titleView;
    private Button btnUp, btnOpen, btnGrant;
    private final List<DocItem> items = new ArrayList<>();
    private Adapter adapter;
    private File current;
    private boolean autoAsked;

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
        hintView = (TextView) findViewById(R.id.hint);
        btnUp = (Button) findViewById(R.id.btnUp);
        btnOpen = (Button) findViewById(R.id.btnOpen);
        btnGrant = (Button) findViewById(R.id.btnGrant);

        adapter = new Adapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < items.size()) onItemClicked(items.get(position));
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
        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestStorageAccess();
            }
        });

        File initial = null;
        String last = prefs.lastDir();
        if (last != null) {
            File f = new File(last);
            if (f.isDirectory()) initial = f;
        }
        current = initial != null ? initial : FileScanner.root();
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQ_STORAGE_LEGACY);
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
                "text/plain"});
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

    private void load(File dir) {
        if (dir == null) dir = FileScanner.root();
        current = dir;

        List<DocItem> found = FileScanner.list(dir);
        boolean readable = dir.listFiles() != null;

        items.clear();
        items.addAll(found);
        adapter.notifyDataSetChanged();

        if (!readable) {
            emptyView.setText(R.string.no_permission_dir);
            emptyView.setVisibility(View.VISIBLE);
        } else if (found.isEmpty()) {
            emptyView.setText(R.string.empty_dir);
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }

        pathView.setText(dir.getAbsolutePath());
        titleView.setText(getString(R.string.app_name) + " · "
                + getString(R.string.file_count, FileScanner.countDocs(found)));
        btnUp.setEnabled(!dir.getAbsolutePath().equals(FileScanner.root().getAbsolutePath()));
    }

    // ---------- 列表适配器 ----------

    private int colorFor(int type) {
        switch (type) {
            case DocItem.TYPE_PDF:
                return getResources().getColor(R.color.badge_pdf);
            case DocItem.TYPE_DOCX:
                return getResources().getColor(R.color.badge_docx);
            case DocItem.TYPE_TXT:
                return getResources().getColor(R.color.badge_doc);
            default:
                return getResources().getColor(R.color.badge_doc);
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    private static String formatDate(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_file, parent, false);
            }
            DocItem it = items.get(position);
            TextView badge = (TextView) v.findViewById(R.id.badge);
            TextView name = (TextView) v.findViewById(R.id.name);
            TextView meta = (TextView) v.findViewById(R.id.meta);

            name.setText(it.name);
            if (it.isDir) {
                badge.setText("目录");
                badge.setTextColor(0xFF616161);
                meta.setText("文件夹");
            } else {
                badge.setText(it.badge());
                badge.setTextColor(colorFor(it.type));
                meta.setText(formatSize(it.size) + "  ·  " + formatDate(it.modified));
            }
            return v;
        }
    }
}
