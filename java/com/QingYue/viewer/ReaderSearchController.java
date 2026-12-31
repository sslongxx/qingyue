package com.QingYue.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 阅读页全文搜索条（v2.12.0，v2.12.1 从 ReaderActivity 抽出）。
 *
 * <p>负责搜索条显隐、输入防抖、后台查找、命中高亮与上下切换。只做 TXT/EPUB
 * （走 {@link TxtView}）与 DOCX/PPTX（走 {@link DocxView}）；PDF 没有文字层，
 * 不会进入这里。所有后台回调都过 {@code seq} 与页面存活判断，防止旧任务
 * 覆盖新结果或写入已销毁的 Activity。</p>
 */
final class ReaderSearchController {

    private static final int MAX_MATCHES = 500;

    private final Activity host;
    private final View searchBar;
    private final View topBar;
    private final View quickBar;
    private final TxtView txtView;
    private final DocxView docxView;
    private final EditText input;
    private final TextView countView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean active;
    private boolean barsBefore;
    private int seq;
    private int activeIndex;
    private int matchCount;
    private boolean truncated;
    private int baseTop = -1;
    private Runnable pending;
    private final List<String> snippets = new ArrayList<String>();
    private TextSearch.Cancel activeCancel;

    ReaderSearchController(Activity host, View searchBar, View topBar, View quickBar,
                           TxtView txtView, DocxView docxView) {
        this.host = host;
        this.searchBar = searchBar;
        this.topBar = topBar;
        this.quickBar = quickBar;
        this.txtView = txtView;
        this.docxView = docxView;
        this.input = (EditText) searchBar.findViewById(R.id.searchInput);
        this.countView = (TextView) searchBar.findViewById(R.id.searchCount);
        if (searchBar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            baseTop = ((ViewGroup.MarginLayoutParams) searchBar.getLayoutParams()).topMargin;
        }
        bind();
    }

    // ------------------------------------------------------------ 对外 API

    boolean isActive() {
        return active;
    }

    /** 把搜索条顶边距按系统栏高度重算（与顶栏同一套逻辑）。 */
    void applyTopInset(int insetPx) {
        if (searchBar == null || baseTop < 0) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) searchBar.getLayoutParams();
        lp.topMargin = baseTop + insetPx;
        searchBar.setLayoutParams(lp);
    }

    void open() {
        if (!searchableDoc()) return;
        if (txtView.getVisibility() == View.VISIBLE && !txtView.isReady()) {
            Toast.makeText(host, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (docxView.getVisibility() == View.VISIBLE && docxView.modelNow() == null) {
            Toast.makeText(host, R.string.overview_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        active = true;
        barsBefore = topBar.getVisibility() == View.VISIBLE;
        topBar.setVisibility(View.GONE);
        quickBar.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        input.setText("");
        countView.setText("");
        input.requestFocus();
        input.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!active) return;
                InputMethodManager imm = (InputMethodManager) host.getSystemService(
                        Activity.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 120);
    }

    void close() {
        if (!active) return;
        active = false;
        seq++;
        if (activeCancel != null) activeCancel.cancel();
        if (pending != null) handler.removeCallbacks(pending);
        input.setText("");
        countView.setText("");
        matchCount = 0;
        activeIndex = 0;
        snippets.clear();
        txtView.clearSearch();
        docxView.clearSearch();
        searchBar.setVisibility(View.GONE);
        topBar.setVisibility(barsBefore ? View.VISIBLE : View.GONE);
        quickBar.setVisibility(barsBefore ? View.VISIBLE : View.GONE);
        hideKeyboard();
    }

    /** 返回 true 表示返回键已被搜索条消费。 */
    boolean handleBack() {
        if (!active) return false;
        close();
        return true;
    }

    void destroy() {
        seq++;
        active = false;
        if (activeCancel != null) activeCancel.cancel();
        if (pending != null) handler.removeCallbacks(pending);
        handler.removeCallbacksAndMessages(null);
    }

    // ------------------------------------------------------------ 内部

    private void bind() {
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!active) return;
                scheduleSearch(260);
            }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    if (pending != null) handler.removeCallbacks(pending);
                    runSearchNow();
                    hideKeyboard();
                    return true;
                }
                return false;
            }
        });
        countView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showResults();
            }
        });
        View prev = searchBar.findViewById(R.id.searchPrev);
        View next = searchBar.findViewById(R.id.searchNext);
        View close = searchBar.findViewById(R.id.searchClose);
        if (prev != null) {
            prev.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stepMatch(-1);
                }
            });
        }
        if (next != null) {
            next.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stepMatch(1);
                }
            });
        }
        if (close != null) {
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close();
                }
            });
        }
    }

    private boolean searchableDoc() {
        return txtView.getVisibility() == View.VISIBLE || docxView.getVisibility() == View.VISIBLE;
    }

    private void hideKeyboard() {
        if (input == null) return;
        InputMethodManager imm = (InputMethodManager) host.getSystemService(
                Activity.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void scheduleSearch(long delayMs) {
        if (pending == null) {
            pending = new Runnable() {
                @Override
                public void run() {
                    runSearchNow();
                }
            };
        }
        handler.removeCallbacks(pending);
        String q = input.getText().toString().trim();
        if (q.length() == 0) {
            seq++;
            if (activeCancel != null) activeCancel.cancel();
            matchCount = 0;
            activeIndex = 0;
            snippets.clear();
            countView.setText("");
            txtView.clearSearch();
            docxView.clearSearch();
            return;
        }
        handler.postDelayed(pending, delayMs);
    }

    private void runSearchNow() {
        if (!active) return;
        final String query = input.getText().toString().trim();
        if (query.length() == 0) return;
        final int mySeq = ++seq;
        if (activeCancel != null) activeCancel.cancel();
        final TextSearch.Cancel cancel = new TextSearch.Cancel();
        activeCancel = cancel;
        countView.setText("…");
        if (txtView.getVisibility() == View.VISIBLE) {
            final TxtDocument doc = txtView.documentNow();
            if (doc == null || !txtView.isReady()) {
                countView.setText(host.getString(R.string.overview_unavailable));
                return;
            }
            loadInBackground("search-txt", new BackgroundLoad.Job<TxtDocument.SearchOutcome>() {
                @Override
                public TxtDocument.SearchOutcome run() {
                    return doc.findMatches(query, MAX_MATCHES, cancel);
                }
            }, new BackgroundLoad.Done<TxtDocument.SearchOutcome>() {
                @Override
                public void run(TxtDocument.SearchOutcome r) {
                    if (!active || mySeq != seq) return;
                    matchCount = r.starts.length;
                    truncated = r.truncated;
                    activeIndex = 0;
                    snippets.clear();
                    for (int i = 0; i < r.snippets.length; i++) snippets.add(r.snippets[i]);
                    txtView.setSearch(query, r.starts, r.starts.length == 0 ? -1 : 0);
                    if (r.starts.length > 0) txtView.setActiveSearchMatch(0);
                    updateCount();
                }
            }, new BackgroundLoad.Done<Exception>() {
                @Override
                public void run(Exception e) {
                    if (!active || mySeq != seq) return;
                    matchCount = 0;
                    updateCount();
                }
            });
        } else if (docxView.getVisibility() == View.VISIBLE) {
            final DocxModel model = docxView.modelNow();
            if (model == null) {
                countView.setText(host.getString(R.string.overview_unavailable));
                return;
            }
            loadInBackground("search-docx", new BackgroundLoad.Job<DocxSearch.Result>() {
                @Override
                public DocxSearch.Result run() {
                    return DocxSearch.search(model, query, MAX_MATCHES, cancel);
                }
            }, new BackgroundLoad.Done<DocxSearch.Result>() {
                @Override
                public void run(DocxSearch.Result r) {
                    if (!active || mySeq != seq) return;
                    matchCount = r.hits.size();
                    truncated = r.truncated;
                    activeIndex = 0;
                    snippets.clear();
                    snippets.addAll(r.snippets);
                    docxView.setSearch(query, r.hits, r.hits.isEmpty() ? -1 : 0);
                    updateCount();
                }
            }, new BackgroundLoad.Done<Exception>() {
                @Override
                public void run(Exception e) {
                    if (!active || mySeq != seq) return;
                    matchCount = 0;
                    updateCount();
                }
            });
        }
    }

    private void stepMatch(int delta) {
        if (!active || matchCount <= 0) return;
        jumpTo((activeIndex + delta + matchCount) % matchCount);
    }

    private void jumpTo(int index) {
        if (!active || matchCount <= 0) return;
        if (index < 0) index = 0;
        if (index >= matchCount) index = matchCount - 1;
        activeIndex = index;
        if (txtView.getVisibility() == View.VISIBLE) {
            txtView.setActiveSearchMatch(activeIndex);
        } else if (docxView.getVisibility() == View.VISIBLE) {
            docxView.setActiveSearchHit(activeIndex);
        }
        updateCount();
    }

    /** 点搜索计数弹出结果列表：显示上下文片段，点一条直接跳过去。 */
    private void showResults() {
        if (!active || matchCount <= 0 || snippets.isEmpty()) return;
        final String[] items = new String[snippets.size()];
        for (int i = 0; i < items.length; i++) {
            items[i] = (i + 1) + ". " + snippets.get(i);
        }
        String title = host.getString(truncated ? R.string.search_results_capped
                : R.string.search_results_count, matchCount);
        new AlertDialog.Builder(host)
                .setTitle(title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        jumpTo(which);
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void updateCount() {
        if (matchCount <= 0) {
            countView.setText(host.getString(R.string.search_no_result));
            return;
        }
        String text = host.getString(R.string.search_count, activeIndex + 1, matchCount);
        if (truncated) text = text + "+";
        countView.setText(text);
    }

    private <T> void loadInBackground(String name, final BackgroundLoad.Job<T> job,
                                      final BackgroundLoad.Done<T> ok,
                                      final BackgroundLoad.Done<Exception> fail) {
        BackgroundLoad.load(name, job, ok, fail, new BackgroundLoad.Poster() {
            @Override
            public void post(Runnable r) {
                host.runOnUiThread(r);
            }
        }, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return !host.isFinishing() && !host.isDestroyed();
            }
        });
    }
}
