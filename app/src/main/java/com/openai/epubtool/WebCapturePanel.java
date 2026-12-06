package com.openai.epubtool;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebStorage;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 「直式網頁長截圖」分頁：
 * ① 瀏覽網頁並自動向下捲動試作分段 → ② 上下滑動確認、拖曳調整每張分段長度與位置 → ③ 合併 PDF。
 */
final class WebCapturePanel {
    private static final int STEP_BROWSE = 0, STEP_SEGMENT = 1, STEP_MERGE = 2;

    private final Activity act;
    private final MergePanel.Host host;
    private final MergePanel merge;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService saver = Executors.newSingleThreadExecutor();

    private LinearLayout root;
    private final View[] steps = new View[3];
    private final Button[] stepTabs = new Button[3];
    private int step = STEP_BROWSE;

    private EditText urlInput, segInput, segInput2, scrollWaitInput, prefixInput;
    private WebView web;
    private ProgressBar loadBar, captureBar, exportBar;
    private TextView captureStatus, segSummary, exportStatus;
    private CheckBox hideFixed, killPopups;
    private LinearLayout browseCtl;
    private Button panelToggle;
    private Button trialButton, stopButton, finishButton, exportButton;
    private SegmentEditorView editor;

    private boolean busy;
    private boolean stopRequested;
    /** 使用者按「截圖完成」：以目前捲到的位置為網頁底部，進入下一步。 */
    private boolean finishRequested;
    private int captureLimit;
    private int pageWidth;
    private Bitmap overview;

    WebCapturePanel(Activity act, MergePanel.Host host, int reqBase) {
        this.act = act;
        this.host = host;
        this.prefs = act.getSharedPreferences("epubtool", Context.MODE_PRIVATE);
        this.merge = new MergePanel(act, host, reqBase, false, 1);
        build();
    }

    View getView() {
        return root;
    }

    MergePanel getMergePanel() {
        return merge;
    }

    boolean isWorking() {
        return busy || merge.isWorking();
    }

    private int dp(float v) {
        return Ui.dp(act, v);
    }

    // ================================================================ 介面

    private void build() {
        root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.PAGE_BG);

        LinearLayout tabs = Ui.row(act);
        tabs.setPadding(dp(8), dp(6), dp(8), dp(6));
        String[] names = {"① 瀏覽與截圖", "② 調整分段", "③ 合併 PDF"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = Ui.smallButton(act, names[i], Ui.SLATE);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showStep(idx);
                }
            });
            stepTabs[i] = b;
            tabs.addView(b, Ui.weight(act, 42, i == 0 ? 0 : 6));
        }
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout frame = new FrameLayout(act);
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1f));
        steps[0] = buildBrowse();
        steps[1] = buildSegment();
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        LinearLayout mergeWrap = new LinearLayout(act);
        mergeWrap.setOrientation(LinearLayout.VERTICAL);
        mergeWrap.setPadding(dp(14), dp(8), dp(14), dp(28));
        mergeWrap.addView(merge.getView());
        sv.addView(mergeWrap, new FrameLayout.LayoutParams(-1, -2));
        steps[2] = sv;
        for (View v : steps) frame.addView(v, new FrameLayout.LayoutParams(-1, -1));
        showStep(STEP_BROWSE);
    }

    void showStep(int s) {
        step = s;
        for (int i = 0; i < 3; i++) {
            steps[i].setVisibility(i == s ? View.VISIBLE : View.GONE);
            stepTabs[i].setBackgroundTintList(android.content.res.ColorStateList.valueOf(i == s ? Ui.GREEN : Ui.SLATE));
        }
        if (s == STEP_MERGE) merge.rescan(null);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private View buildBrowse() {
        LinearLayout l = new LinearLayout(act);
        l.setOrientation(LinearLayout.VERTICAL);

        LinearLayout urlRow = Ui.row(act);
        urlRow.setPadding(dp(8), 0, dp(8), 0);
        urlInput = new EditText(act);
        urlInput.setSingleLine(true);
        urlInput.setHint("輸入網址，例如 https://example.com");
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlInput.setText(prefs.getString("lastUrl", ""));
        urlInput.setSelectAllOnFocus(true);
        urlInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                go();
                return true;
            }
        });
        urlRow.addView(urlInput, new LinearLayout.LayoutParams(0, -2, 1f));
        Button goBtn = Ui.smallButton(act, "前往", Ui.GREEN);
        goBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                go();
            }
        });
        urlRow.addView(goBtn, new LinearLayout.LayoutParams(dp(58), dp(44)));
        Button loginBtn = Ui.smallButton(act, "登入", Ui.BLUE);
        loginBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showLoginHelp();
            }
        });
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(dp(58), dp(44));
        lbp.setMargins(dp(4), 0, 0, 0);
        urlRow.addView(loginBtn, lbp);
        panelToggle = Ui.smallButton(act, "收合", Ui.SLATE);
        panelToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setPanelVisible(browseCtl.getVisibility() != View.VISIBLE);
            }
        });
        LinearLayout.LayoutParams tgp = new LinearLayout.LayoutParams(dp(58), dp(44));
        tgp.setMargins(dp(4), 0, 0, 0);
        urlRow.addView(panelToggle, tgp);
        l.addView(urlRow);

        loadBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        loadBar.setMax(100);
        l.addView(loadBar, new LinearLayout.LayoutParams(-1, dp(4)));

        web = new WebView(act);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setSupportZoom(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // 去掉 WebView 標記，讓網站把本工具當成一般手機版 Chrome（有些網站會擋 WebView 登入）
        s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")").replaceAll("Version/\\d+(\\.\\d+)* ", ""));
        // 保留登入狀態：接受（含第三方）Cookie，並寫入磁碟，下次開 App 仍維持登入
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                return !("http".equals(scheme) || "https".equals(scheme));
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!urlInput.hasFocus()) urlInput.setText(url);
                CookieManager.getInstance().flush();
                schedulePopupKiller();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int p) {
                loadBar.setProgress(p);
                loadBar.setVisibility(p >= 100 ? View.INVISIBLE : View.VISIBLE);
            }
        });
        l.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout ctl = new LinearLayout(act);
        browseCtl = ctl;
        ctl.setOrientation(LinearLayout.VERTICAL);
        ctl.setPadding(dp(12), dp(8), dp(12), dp(10));
        ctl.setBackgroundColor(Color.WHITE);
        ctl.setElevation(dp(4));
        LinearLayout segRow = Ui.row(act);
        segRow.addView(Ui.text(act, "每張分段高度", 14, Ui.INK, false));
        segInput = numberInput(prefs.getInt("segHeight", 0));
        segInput.setHint("自動");
        segRow.addView(segInput, new LinearLayout.LayoutParams(dp(88), -2));
        segRow.addView(Ui.text(act, "px", 14, Ui.INK, false));
        Button a4 = Ui.smallButton(act, "A4 比例", Ui.SLATE);
        a4.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (web.getWidth() > 0) segInput.setText(String.valueOf(Math.round(web.getWidth() * 842f / 595f)));
            }
        });
        Button screen = Ui.smallButton(act, "一個畫面", Ui.SLATE);
        screen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (web.getHeight() > 0) segInput.setText(String.valueOf(web.getHeight()));
            }
        });
        segRow.addView(a4, Ui.weight(act, 40, 6));
        segRow.addView(screen, Ui.weight(act, 40, 6));
        ctl.addView(segRow);
        LinearLayout waitRow = Ui.row(act);
        waitRow.addView(Ui.text(act, "每次往下捲動後等待", 14, Ui.INK, false));
        scrollWaitInput = new EditText(act);
        scrollWaitInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        scrollWaitInput.setGravity(Gravity.CENTER);
        scrollWaitInput.setSelectAllOnFocus(true);
        scrollWaitInput.setText(prefs.getString("scrollWait", "0.6"));
        waitRow.addView(scrollWaitInput, new LinearLayout.LayoutParams(dp(72), -2));
        waitRow.addView(Ui.text(act, "秒（圖片載入慢就調大）", 13, Ui.MUTED, false));
        ctl.addView(waitRow);
        LinearLayout pfRow = Ui.row(act);
        pfRow.addView(Ui.text(act, "截圖檔名開頭", 14, Ui.INK, false));
        prefixInput = new EditText(act);
        prefixInput.setSingleLine(true);
        prefixInput.setText(prefs.getString("web.prefix", "web"));
        prefixInput.setSelectAllOnFocus(true);
        pfRow.addView(prefixInput, new LinearLayout.LayoutParams(dp(110), -2));
        pfRow.addView(Ui.text(act, "_時間戳_序號.png", 13, Ui.MUTED, false));
        ctl.addView(pfRow);
        killPopups = new CheckBox(act);
        killPopups.setText("自動關閉「登入／在應用程式中查看」等提示視窗");
        killPopups.setChecked(prefs.getBoolean("killPopups", true));
        killPopups.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                prefs.edit().putBoolean("killPopups", on).apply();
                if (on) web.evaluateJavascript(KILL_POPUPS_JS, null);
            }
        });
        ctl.addView(killPopups);
        hideFixed = new CheckBox(act);
        hideFixed.setText("隱藏固定在畫面上的標題列／浮動按鈕（避免重複出現）");
        hideFixed.setChecked(prefs.getBoolean("hideFixed", true));
        ctl.addView(hideFixed);
        captureStatus = Ui.text(act, "載入網頁後，按「自動分段截圖（試作）」：會自動向下捲動到底，再依分段高度切成多張，接著到「② 調整分段」確認。若網頁一直載入廣告捲不完，看到想要的內容都出現後，隨時按「截圖完成」進入下一步。", 12, Ui.MUTED, false);
        ctl.addView(captureStatus);
        captureBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        captureBar.setMax(100);
        ctl.addView(captureBar, Ui.margins(act, -1, -2, 0, 4, 0, 4));
        LinearLayout btns = Ui.row(act);
        trialButton = Ui.button(act, "自動分段截圖（試作）", Ui.GREEN);
        trialButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startTrial();
            }
        });
        stopButton = Ui.button(act, "停止", Ui.RED);
        stopButton.setEnabled(false);
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopRequested = true;
            }
        });
        btns.addView(trialButton, new LinearLayout.LayoutParams(0, dp(48), 2f));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        sp.setMargins(dp(8), 0, 0, 0);
        btns.addView(stopButton, sp);
        ctl.addView(btns);
        finishButton = Ui.button(act, "截圖完成，以目前位置為底 → 下一步", Ui.BLUE);
        finishButton.setEnabled(false);
        finishButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                finishRequested = true;
                captureStatus.setText("收到，正在以目前位置作為網頁底部…");
            }
        });
        ctl.addView(finishButton, Ui.margins(act, -1, dp(46), 0, 6, 0, 0));
        l.addView(ctl, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    private EditText numberInput(int value) {
        EditText e = new EditText(act);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setGravity(Gravity.CENTER);
        e.setSelectAllOnFocus(true);
        if (value > 0) e.setText(String.valueOf(value));
        return e;
    }

    private View buildSegment() {
        LinearLayout l = new LinearLayout(act);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView tip = Ui.text(act, "上下滑動瀏覽整頁；按住紅線或右側 ↕ 把手上下拖曳，調整每張截圖的分界位置與長度。最上與最下的線可裁掉頁首、頁尾。", 12, Ui.MUTED, false);
        tip.setPadding(dp(12), dp(4), dp(12), dp(4));
        l.addView(tip);
        editor = new SegmentEditorView(act);
        editor.setListener(new SegmentEditorView.Listener() {
            @Override public void onCutsChanged(List<Integer> cuts, int selected) {
                updateSegSummary(cuts, selected);
            }
        });
        l.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout ctl = new LinearLayout(act);
        ctl.setOrientation(LinearLayout.VERTICAL);
        ctl.setPadding(dp(12), dp(8), dp(12), dp(10));
        ctl.setBackgroundColor(Color.WHITE);
        ctl.setElevation(dp(4));
        segSummary = Ui.text(act, "尚未試作分段", 13, Ui.INK, true);
        ctl.addView(segSummary);

        LinearLayout r1 = Ui.row(act);
        r1.addView(small("上一條", Ui.SLATE, new Runnable() {
            @Override public void run() {
                editor.selectNext(-1);
            }
        }), Ui.weight(act, 40, 0));
        r1.addView(small("▲ 上移", Ui.SLATE, new Runnable() {
            @Override public void run() {
                editor.nudge(-20);
            }
        }), Ui.weight(act, 40, 4));
        r1.addView(small("▼ 下移", Ui.SLATE, new Runnable() {
            @Override public void run() {
                editor.nudge(20);
            }
        }), Ui.weight(act, 40, 4));
        r1.addView(small("下一條", Ui.SLATE, new Runnable() {
            @Override public void run() {
                editor.selectNext(1);
            }
        }), Ui.weight(act, 40, 4));
        ctl.addView(r1, Ui.margins(act, -1, -2, 0, 4, 0, 0));
        Button preview = Ui.button(act, "預覽前後截圖・對照分界處", Ui.BLUE);
        preview.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openPreview();
            }
        });
        ctl.addView(preview, Ui.margins(act, -1, dp(44), 0, 4, 0, 0));

        LinearLayout r2 = Ui.row(act);
        r2.addView(small("新增分界線", Ui.GREEN, new Runnable() {
            @Override public void run() {
                editor.addCutAtCenter();
            }
        }), Ui.weight(act, 40, 0));
        r2.addView(small("刪除選取分界", Ui.RED, new Runnable() {
            @Override public void run() {
                if (!editor.removeSelected()) Toast.makeText(act, "最上與最下的線不能刪除，可拖曳調整位置。", Toast.LENGTH_SHORT).show();
            }
        }), Ui.weight(act, 40, 4));
        r2.addView(small("第一張長度套用到後續", Ui.BLUE, new Runnable() {
            @Override public void run() {
                List<Integer> c = editor.getCuts();
                if (c.size() < 2) return;
                resegment(c.get(1) - c.get(0));
            }
        }), new LinearLayout.LayoutParams(0, dp(40), 1.6f));
        ((LinearLayout.LayoutParams) r2.getChildAt(2).getLayoutParams()).setMargins(dp(4), 0, 0, 0);
        ctl.addView(r2, Ui.margins(act, -1, -2, 0, 4, 0, 0));

        LinearLayout r3 = Ui.row(act);
        r3.addView(Ui.text(act, "統一分段高度", 13, Ui.INK, false));
        segInput2 = numberInput(0);
        r3.addView(segInput2, new LinearLayout.LayoutParams(dp(88), -2));
        r3.addView(Ui.text(act, "px", 13, Ui.INK, false));
        r3.addView(small("依此高度重新分段", Ui.SLATE, new Runnable() {
            @Override public void run() {
                int h = parseInt(segInput2, 0);
                if (h < SegmentEditorView.MIN_SEGMENT) {
                    Toast.makeText(act, "請輸入至少 " + SegmentEditorView.MIN_SEGMENT + " px", Toast.LENGTH_SHORT).show();
                    return;
                }
                resegment(h);
            }
        }), Ui.weight(act, 40, 6));
        ctl.addView(r3);

        exportStatus = Ui.text(act, "", 12, Ui.MUTED, false);
        ctl.addView(exportStatus);
        exportBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        exportBar.setMax(100);
        ctl.addView(exportBar, Ui.margins(act, -1, -2, 0, 2, 0, 2));
        exportButton = Ui.button(act, "確認分段並輸出截圖 → 合併 PDF", Ui.GREEN);
        exportButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startExport();
            }
        });
        ctl.addView(exportButton, new LinearLayout.LayoutParams(-1, dp(50)));
        l.addView(ctl, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    private Button small(String label, int color, final Runnable r) {
        Button b = Ui.smallButton(act, label, color);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                r.run();
            }
        });
        return b;
    }

    private void updateSegSummary(List<Integer> cuts, int selected) {
        if (cuts.size() < 2) {
            segSummary.setText("尚未試作分段");
            return;
        }
        int n = cuts.size() - 1;
        String sel = "";
        if (selected >= 0 && selected < cuts.size()) {
            sel = "　選取第 " + (selected + 1) + " 條線（位置 " + cuts.get(selected) + " px）";
        }
        segSummary.setText("共 " + n + " 張，涵蓋 " + cuts.get(0) + "–" + cuts.get(cuts.size() - 1) + " px" + sel);
        if (segInput2.getText().length() == 0) segInput2.setText(String.valueOf(cuts.get(1) - cuts.get(0)));
    }

    private void resegment(int h) {
        List<Integer> old = editor.getCuts();
        if (old.size() < 2) return;
        int start = old.get(0), end = old.get(old.size() - 1);
        editor.setCuts(evenCuts(start, end, h));
        segInput2.setText(String.valueOf(h));
        prefs.edit().putInt("segHeight", h).apply();
    }

    private static List<Integer> evenCuts(int start, int end, int h) {
        h = Math.max(SegmentEditorView.MIN_SEGMENT, Math.min(SegmentEditorView.MAX_SEGMENT, h));
        List<Integer> c = new ArrayList<>();
        int y = start;
        c.add(y);
        while (end - y > h) {
            y += h;
            // 最後一段太短時併入前一段
            if (end - y < SegmentEditorView.MIN_SEGMENT) break;
            c.add(y);
        }
        if (c.get(c.size() - 1) != end) c.add(end);
        return c;
    }

    private int parseInt(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return def;
        }
    }

    // ================================================================ 瀏覽

    void loadUrl(String url) {
        urlInput.setText(url);
        go();
    }

    private void go() {
        String u = urlInput.getText().toString().trim();
        if (u.isEmpty()) return;
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) u = "https://" + u;
        prefs.edit().putString("lastUrl", u).apply();
        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(urlInput.getWindowToken(), 0);
        urlInput.clearFocus();
        showStep(STEP_BROWSE);
        web.loadUrl(u);
    }

    boolean onBack() {
        if (step != STEP_BROWSE) {
            showStep(step == STEP_MERGE ? STEP_SEGMENT : STEP_BROWSE);
            return true;
        }
        if (web.canGoBack()) {
            web.goBack();
            return true;
        }
        return false;
    }

    // ================================================================ ① 自動捲動試作

    private int pagePx() {
        @SuppressWarnings("deprecation") float scale = web.getScale();
        return Math.round(web.getContentHeight() * scale);
    }

    private void setBusy(boolean b) {
        busy = b;
        trialButton.setEnabled(!b);
        stopButton.setEnabled(b);
        if (finishButton != null) finishButton.setEnabled(false);
        exportButton.setEnabled(!b);
    }

    private TileStore tiles;
    private long scrollWait = 800;

    private void startTrial() {
        if (busy) return;
        if (web.getUrl() == null || web.getContentHeight() == 0) {
            Toast.makeText(act, "請先輸入網址並等待網頁載入完成。", Toast.LENGTH_LONG).show();
            return;
        }
        prefs.edit().putBoolean("hideFixed", hideFixed.isChecked()).apply();
        stopRequested = false;
        finishRequested = false;
        captureLimit = 0;
        double waitSec = 0.8;
        try {
            waitSec = Double.parseDouble(scrollWaitInput.getText().toString().trim());
        } catch (Exception ignored) {
        }
        scrollWait = Math.max(300, Math.min(30000, Math.round(waitSec * 1000)));
        prefs.edit().putString("scrollWait", String.valueOf(waitSec)).apply();
        setBusy(true);
        finishButton.setEnabled(true);
        if (tiles == null) tiles = new TileStore(act);
        pageWidth = web.getWidth();
        tiles.reset(pageWidth);
        web.setVerticalScrollBarEnabled(false);
        injectCleanup();
        captureStatus.setText("正在一個畫面一個畫面往下截圖…");
        captureBar.setProgress(0);
        web.scrollTo(0, 0);
        final int[] state = new int[4]; // lastTotal, stable, stuck, guard
        state[0] = -1;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (stopRequested) {
                    trialStopped();
                    return;
                }
                final Runnable tick = this;
                final int y = web.getScrollY();
                grabViewport(new BitmapCallback() {
                    @Override public void onBitmap(final Bitmap b) {
                        if (b != null) {
                            saver.execute(new Runnable() {
                                @Override public void run() {
                                    try {
                                        tiles.add(b, y);
                                    } catch (Exception ignored) {
                                    } finally {
                                        b.recycle();
                                    }
                                }
                            });
                        }
                        afterCapture(tick, y, state);
                    }
                });
            }
        }, 500 + scrollWait);
    }

    private void afterCapture(Runnable tick, int y, int[] state) {
        if (stopRequested) {
            trialStopped();
            return;
        }
        int total = pagePx();
        int view = web.getHeight();
        captureBar.setProgress(total <= view ? 100 : Math.min(99, Math.round(100f * (y + view) / total)));
        captureStatus.setText("已截到 " + (y + view) + " / " + total + " px（可隨時按「截圖完成」）");
        if (finishRequested) {
            captureLimit = y + view;
            finishTrial();
            return;
        }
        state[3]++;
        if (y + view >= total - 2 || state[3] > 600) {
            // 已到底：等網頁高度穩定（延遲載入的內容）再結束
            state[1] = (total == state[0]) ? state[1] + 1 : 0;
            state[0] = total;
            if (state[1] >= 1 || state[3] > 600) {
                finishTrial();
                return;
            }
            ui.postDelayed(tick, scrollWait);
            return;
        }
        int target = Math.min(total - view, y + view);
        web.scrollTo(0, target);
        if (web.getScrollY() == y) {
            // 網頁本身捲不動（內容在內層捲動區），視同到底
            if (++state[2] >= 3) {
                finishTrial();
                return;
            }
        } else {
            state[2] = 0;
        }
        injectCleanup();
        ui.postDelayed(tick, scrollWait);
    }

    private void injectCleanup() {
        if (killPopups.isChecked()) web.evaluateJavascript(KILL_POPUPS_JS, null);
        if (hideFixed.isChecked()) web.evaluateJavascript(HIDE_FIXED_JS, null);
    }

    interface BitmapCallback {
        void onBitmap(Bitmap b);
    }

    /** 以 PixelCopy 擷取螢幕上 WebView 的實際畫面（包含 GPU 繪製的內容）。 */
    private void grabViewport(final BitmapCallback cb) {
        int w = web.getWidth(), h = web.getHeight();
        if (w <= 0 || h <= 0) {
            cb.onBitmap(null);
            return;
        }
        int[] loc = new int[2];
        web.getLocationInWindow(loc);
        final Bitmap b;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        } catch (Throwable e) {
            cb.onBitmap(null);
            return;
        }
        try {
            android.view.PixelCopy.request(act.getWindow(), new android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h), b,
                    new android.view.PixelCopy.OnPixelCopyFinishedListener() {
                        @Override public void onPixelCopyFinished(int result) {
                            if (result == android.view.PixelCopy.SUCCESS) {
                                cb.onBitmap(b);
                            } else {
                                // 退回舊方法：直接繪製目前可見範圍
                                try {
                                    Canvas c = new Canvas(b);
                                    c.drawColor(Color.WHITE);
                                    c.translate(-web.getScrollX(), -web.getScrollY());
                                    web.draw(c);
                                    cb.onBitmap(b);
                                } catch (Throwable e) {
                                    b.recycle();
                                    cb.onBitmap(null);
                                }
                            }
                        }
                    }, ui);
        } catch (Throwable e) {
            b.recycle();
            cb.onBitmap(null);
        }
    }

    private void finishTrial() {
        finishButton.setEnabled(false);
        captureStatus.setText("正在拼接整頁預覽…");
        final int limit = captureLimit;
        saver.execute(new Runnable() {
            @Override public void run() {
                ui.post(new Runnable() {
                    @Override public void run() {
                        buildOverview(limit);
                    }
                });
            }
        });
    }

    private void trialStopped() {
        web.setVerticalScrollBarEnabled(true);
        setBusy(false);
        captureStatus.setText("已停止。");
        captureBar.setProgress(0);
    }

    private void buildOverview(final int limit) {
        if (stopRequested) {
            trialStopped();
            return;
        }
        web.setVerticalScrollBarEnabled(true);
        int covered = tiles.coveredHeight();
        final int total = limit > 0 ? Math.min(covered, limit) : covered;
        if (pageWidth <= 0 || total <= 0) {
            setBusy(false);
            captureStatus.setText("沒有截到任何畫面，請確認網頁已載入後再試。");
            return;
        }
        float sc = Math.min(1f, 720f / pageWidth);
        if (total * sc > 14000f) sc = 14000f / total;
        final float s = sc;
        saver.execute(new Runnable() {
            @Override public void run() {
                Bitmap ov = null;
                Throwable err = null;
                try {
                    ov = tiles.compose(0, total, s, Bitmap.Config.RGB_565);
                } catch (Throwable e) {
                    err = e;
                }
                final Bitmap fov = ov;
                final Throwable fe = err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (fe != null || fov == null) {
                            setBusy(false);
                            captureStatus.setText("產生預覽失敗：" + (fe == null ? "" : Ui.friendly(fe)));
                            return;
                        }
                        if (overview != null) overview.recycle();
                        overview = fov;
                        int seg = parseInt(segInput, 0);
                        if (seg <= 0) seg = web.getHeight();
                        prefs.edit().putInt("segHeight", parseInt(segInput, 0)).apply();
                        segInput2.setText(String.valueOf(seg));
                        editor.setData(overview, s, total, evenCuts(0, total, seg));
                        setBusy(false);
                        captureBar.setProgress(100);
                        int n = editor.getCuts().size() - 1;
                        captureStatus.setText((limit > 0 ? "已手動完成：截到 " : "試作完成：整頁 ") + total + " px，先切成 " + n + " 張。請到「② 調整分段」確認。");
                        exportStatus.setText("確認每條分界線沒有切到文字後，按下方按鈕輸出。");
                        showStep(STEP_SEGMENT);
                    }
                });
            }
        });
    }

    // ================================================================ ② 預覽前後截圖

    private boolean previewBoundary = true;
    private int previewIndex;
    private ImageView previewImage;
    private TextView previewTitle;
    private Button previewModeBtn;
    private Bitmap previewBitmap;

    /** 以實際解析度預覽：整張截圖，或分界線上下各一段（上一張結尾＋下一張開頭）。 */
    private void openPreview() {
        if (busy) return;
        if (!editor.hasData()) {
            Toast.makeText(act, "請先在「① 瀏覽與截圖」執行自動分段截圖（試作）。", Toast.LENGTH_LONG).show();
            return;
        }
        List<Integer> cuts = editor.getCuts();
        int sel = editor.getSelected();
        if (cuts.size() >= 3 && sel > 0 && sel < cuts.size() - 1) {
            previewBoundary = true;
            previewIndex = sel;
        } else {
            previewBoundary = cuts.size() >= 3;
            previewIndex = 1;
        }
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(12), 0);
        previewTitle = Ui.text(act, "", 14, Ui.INK, true);
        box.addView(previewTitle);
        ScrollView sv = new ScrollView(act);
        previewImage = new ImageView(act);
        previewImage.setAdjustViewBounds(true);
        previewImage.setScaleType(ImageView.ScaleType.FIT_START);
        previewImage.setBackgroundColor(Ui.LINE);
        sv.addView(previewImage, new FrameLayout.LayoutParams(-1, -2));
        int h = Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.55f);
        box.addView(sv, new LinearLayout.LayoutParams(-1, h));

        LinearLayout nav = Ui.row(act);
        nav.addView(small("◀ 前一個", Ui.SLATE, new Runnable() {
            @Override public void run() {
                previewIndex--;
                renderPreview();
            }
        }), Ui.weight(act, 40, 0));
        previewModeBtn = Ui.smallButton(act, "", Ui.GREEN);
        previewModeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                List<Integer> c = editor.getCuts();
                if (previewBoundary) {
                    // 切到「整張」：顯示分界線上方那一張
                    previewBoundary = false;
                    previewIndex = Math.max(1, previewIndex);
                } else if (c.size() >= 3) {
                    previewBoundary = true;
                    previewIndex = Math.max(1, Math.min(c.size() - 2, previewIndex));
                }
                renderPreview();
            }
        });
        nav.addView(previewModeBtn, Ui.weight(act, 40, 4));
        nav.addView(small("後一個 ▶", Ui.SLATE, new Runnable() {
            @Override public void run() {
                previewIndex++;
                renderPreview();
            }
        }), Ui.weight(act, 40, 4));
        box.addView(nav, Ui.margins(act, -1, -2, 0, 6, 0, 0));

        LinearLayout adj = Ui.row(act);
        adj.addView(small("分界線 ▲ 上移 20px", Ui.SLATE, new Runnable() {
            @Override public void run() {
                moveBoundary(-20);
            }
        }), Ui.weight(act, 40, 0));
        adj.addView(small("分界線 ▼ 下移 20px", Ui.SLATE, new Runnable() {
            @Override public void run() {
                moveBoundary(20);
            }
        }), Ui.weight(act, 40, 4));
        box.addView(adj, Ui.margins(act, -1, -2, 0, 4, 0, 4));

        new AlertDialog.Builder(act)
                .setView(box)
                .setPositiveButton("確認完成", null)
                .setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(android.content.DialogInterface d) {
                        previewImage = null;
                        if (previewBitmap != null) {
                            previewBitmap.recycle();
                            previewBitmap = null;
                        }
                    }
                })
                .show();
        previewTitle.setText("正在產生預覽…");
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                renderPreview();
            }
        }, 350);
    }

    private void moveBoundary(int delta) {
        if (!previewBoundary) {
            Toast.makeText(act, "請先切換到「分界前後」模式再調整分界線。", Toast.LENGTH_SHORT).show();
            return;
        }
        editor.select(previewIndex);
        editor.nudge(delta);
        renderPreview();
    }

    private void renderPreview() {
        if (previewImage == null) return;
        List<Integer> c = editor.getCuts();
        int n = c.size() - 1;
        int y0, h, mark = -1;
        String title;
        if (previewBoundary) {
            previewIndex = Math.max(1, Math.min(n - 1, previewIndex));
            int y = c.get(previewIndex);
            int span = Math.max(300, Math.round(web.getHeight() * 0.45f));
            y0 = Math.max(c.get(0), y - span);
            int y1 = Math.min(c.get(n), y + span);
            h = y1 - y0;
            mark = y - y0;
            title = "分界 " + previewIndex + "／" + (n - 1) + "：上方＝第 " + previewIndex + " 張結尾，下方＝第 " + (previewIndex + 1) + " 張開頭（紅線為切割處，位置 " + y + " px）";
            previewModeBtn.setText("看整張");
        } else {
            previewIndex = Math.max(1, Math.min(n, previewIndex));
            y0 = c.get(previewIndex - 1);
            h = c.get(previewIndex) - y0;
            title = "第 " + previewIndex + "／" + n + " 張（高 " + h + " px）";
            previewModeBtn.setText("看分界前後");
        }
        previewTitle.setText(title);
        editor.select(previewBoundary ? previewIndex : previewIndex - 1);
        try {
            Bitmap b = tiles.compose(y0, Math.max(1, h), 1f, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            if (mark >= 0) {
                android.graphics.Paint p = new android.graphics.Paint();
                p.setColor(Color.rgb(255, 64, 96));
                p.setStrokeWidth(Math.max(3, pageWidth / 270f));
                cv.drawLine(0, mark, pageWidth, mark, p);
                android.graphics.Paint shade = new android.graphics.Paint();
                shade.setColor(Color.argb(28, 255, 64, 96));
                cv.drawRect(0, mark, pageWidth, h, shade);
            }
            previewImage.setImageBitmap(b);
            if (previewBitmap != null) previewBitmap.recycle();
            previewBitmap = b;
        } catch (Throwable e) {
            previewTitle.setText("預覽失敗：" + Ui.friendly(e));
        }
    }

    // ================================================================ ② 輸出分段截圖

    private void startExport() {
        if (busy) return;
        if (!editor.hasData()) {
            Toast.makeText(act, "請先在「① 瀏覽與截圖」執行自動分段截圖（試作）。", Toast.LENGTH_LONG).show();
            return;
        }
        Runnable go = new Runnable() {
            @Override public void run() {
                doExport();
            }
        };
        if (Build.VERSION.SDK_INT < 29) host.ensureLegacyWrite(go);
        else go.run();
    }

    private void doExport() {
        final List<Integer> cuts = editor.getCuts();
        final int n = cuts.size() - 1;
        final String folder = MediaRepo.newWebFolderName();
        final String prefix = MediaRepo.cleanPrefix(prefixInput.getText().toString(), "web");
        prefixInput.setText(prefix);
        prefs.edit().putString("web.prefix", prefix).apply();
        stopRequested = false;
        setBusy(true);
        exportBar.setProgress(0);
        exportStatus.setText("正在輸出分段截圖…");
        ui.postDelayed(new Runnable() {
            int i = 0;

            @Override public void run() {
                if (stopRequested) {
                    exportDone(folder, i, true, null);
                    return;
                }
                if (i >= n) {
                    exportDone(folder, n, false, null);
                    return;
                }
                final int idx = i;
                final int y0 = cuts.get(i), h = cuts.get(i + 1) - y0;
                final Runnable self = this;
                saver.execute(new Runnable() {
                    @Override public void run() {
                        Throwable err = null;
                        Bitmap bmp = null;
                        try {
                            bmp = tiles.compose(y0, h, 1f, Bitmap.Config.ARGB_8888);
                            MediaRepo.saveWebImage(act, bmp, folder, MediaRepo.captureFileName(prefix, folder, idx + 1, "png"));
                        } catch (Throwable e) {
                            err = e;
                        } finally {
                            if (bmp != null) bmp.recycle();
                        }
                        final Throwable fe = err;
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (fe != null) {
                                    exportDone(folder, idx, true, fe);
                                    return;
                                }
                                i = idx + 1;
                                exportBar.setProgress(i * 100 / n);
                                exportStatus.setText("已輸出 " + i + " / " + n + " 張");
                                self.run();
                            }
                        });
                    }
                });
            }
        }, 400);
    }

    private void exportDone(String folder, int saved, boolean aborted, Throwable error) {
        setBusy(false);
        if (error != null) {
            exportStatus.setText("輸出失敗：" + Ui.friendly(error));
            new AlertDialog.Builder(act).setTitle("輸出截圖失敗")
                    .setMessage((error instanceof OutOfMemoryError ? "記憶體不足，請把分段高度調小一點再試。" : Ui.friendly(error))
                            + (saved > 0 ? "\n\n已輸出的 " + saved + " 張仍保留在相簿中。" : ""))
                    .setPositiveButton("確定", null).show();
        } else if (aborted) {
            exportStatus.setText("已停止，已輸出 " + saved + " 張。");
        } else {
            exportStatus.setText("已輸出 " + saved + " 張到 Pictures/" + MediaRepo.APP_FOLDER + "/" + folder);
            Toast.makeText(act, "已輸出 " + saved + " 張分段截圖", Toast.LENGTH_SHORT).show();
        }
        if (saved > 0 && error == null) {
            step = STEP_MERGE;
            for (int i = 0; i < 3; i++) {
                steps[i].setVisibility(i == STEP_MERGE ? View.VISIBLE : View.GONE);
                stepTabs[i].setBackgroundTintList(android.content.res.ColorStateList.valueOf(i == STEP_MERGE ? Ui.GREEN : Ui.SLATE));
            }
            merge.rescan(folder);
        }
    }

    // ================================================================ 登入與提示視窗

    private void setPanelVisible(boolean v) {
        browseCtl.setVisibility(v ? View.VISIBLE : View.GONE);
        panelToggle.setText(v ? "收合" : "設定");
    }

    private void showLoginHelp() {
        new AlertDialog.Builder(act)
                .setTitle("登入會員後再截圖")
                .setMessage("需要會員登入才能看的文章，請直接在上方的瀏覽畫面中登入該網站（例如在 X 點「登入」），登入後再開啟文章並截圖。\n\n"
                        + "• 登入狀態會保存在本 App 中，下次開啟仍維持登入，不需每次重登。\n"
                        + "• 本工具內建瀏覽器與 Chrome 的登入狀態是分開的，需要在這裡另外登入一次。\n"
                        + "• 按「收合」可把下方設定收起來，讓登入畫面變大。\n"
                        + "• 若網站仍跳出「在應用程式中查看」等提示，勾選「自動關閉提示視窗」或按提示視窗的 ✕。")
                .setPositiveButton("收合設定，開始登入", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        setPanelVisible(false);
                    }
                })
                .setNeutralButton("清除所有登入資料", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        CookieManager.getInstance().removeAllCookies(null);
                        CookieManager.getInstance().flush();
                        WebStorage.getInstance().deleteAllData();
                        web.clearCache(true);
                        Toast.makeText(act, "已清除本 App 內所有網站的登入資料", Toast.LENGTH_LONG).show();
                        web.reload();
                    }
                })
                .setNegativeButton("關閉", null)
                .show();
    }

    /** 網頁載入後幾秒內多執行幾次，因為登入提示常常延遲才跳出。 */
    private void schedulePopupKiller() {
        if (killPopups == null || !killPopups.isChecked()) return;
        long[] delays = {300, 1500, 3500, 7000};
        for (long d : delays) {
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (killPopups.isChecked()) web.evaluateJavascript(KILL_POPUPS_JS, null);
                }
            }, d);
        }
    }

    void onPause() {
        CookieManager.getInstance().flush();
    }

    void destroy() {
        CookieManager.getInstance().flush();
        saver.shutdown();
        web.destroy();
    }

    /**
     * 關閉常見的「登入／註冊／在應用程式中查看／下載 App」提示：
     * 對話框（role=dialog、aria-modal）、X 的底部提示與遮罩，以及含這類字樣的浮動元素；並恢復頁面捲動。
     */
    private static final String KILL_POPUPS_JS =
            "(function(){try{" +
            "if(/(login|signin|sign_in|signup|flow|auth|oauth|account|member)/i.test(location.href))return 0;" +
            "var kw=/(在應用程式中查看|在 App 中查看|使用應用程式|開啟應用程式|下載.{0,4}App|登入|註冊|Log in|Sign up|Sign in|Open app|Open in app|View in app|Get the app|Use the app|Continue in app|Not now)/i;" +
            "var sel='[role=dialog],[aria-modal=true],[data-testid=sheetDialog],[data-testid=mask],[data-testid=BottomBar],#credential_picker_container,#credential_picker_iframe';" +
            "var n=0;document.querySelectorAll(sel).forEach(function(e){var t=(e.innerText||'');if(e.querySelector('input[type=password],input[type=email],input[type=text],input[autocomplete]'))return;if(e.matches('[data-testid=mask],#credential_picker_container,#credential_picker_iframe')||kw.test(t)||t.length<400){var host=e;for(var k=0;k<6&&host.parentElement&&host.parentElement!==document.body;k++){var ps=getComputedStyle(host.parentElement).position;if(ps==='fixed'){host=host.parentElement;}else break;}host.style.setProperty('display','none','important');n++;}});" +
            "var all=document.querySelectorAll('body *');for(var i=0;i<all.length;i++){var e=all[i];var cs=getComputedStyle(e);if((cs.position==='fixed'||cs.position==='sticky')&&!e.querySelector('input')&&kw.test((e.innerText||'').slice(0,300))&&(e.innerText||'').length<600){e.style.setProperty('display','none','important');n++;}}" +
            "[document.documentElement,document.body].forEach(function(e){if(!e)return;e.style.setProperty('overflow','auto','important');e.style.setProperty('position','static','important');});" +
            "return n;}catch(x){return -1;}})();";

    /** 把 position:fixed / sticky 的元素改成一般排版，避免每張截圖都出現同一個標題列。 */
    private static final String HIDE_FIXED_JS =
            "(function(){try{var els=document.querySelectorAll('body *');" +
            "for(var i=0;i<els.length;i++){var e=els[i];var p=getComputedStyle(e).position;" +
            "if(p==='fixed'){e.style.setProperty('display','none','important');}" +
            "else if(p==='sticky'||p==='-webkit-sticky'){e.style.setProperty('position','static','important');}}" +
            "}catch(x){}})();";
}
