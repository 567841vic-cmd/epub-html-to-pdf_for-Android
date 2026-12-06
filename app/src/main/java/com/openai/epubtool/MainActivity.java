package com.openai.epubtool;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity implements MergePanel.Host {
    private static final int REQ_READ_MEDIA = 3001;
    private static final int REQ_WRITE_LEGACY = 3002;

    private MergePanel shotPanel;
    private WebCapturePanel webPanel;
    private FlipPanel flipPanel;
    private PdfSlimPanel slimPanel;
    private View shotView, webView, slimView;
    private Button tabShot, tabWeb, tabSlim;
    private int currentTab = 0;

    private final List<Runnable> readGranted = new ArrayList<>();
    private final List<Runnable> readDenied = new ArrayList<>();
    private final List<Runnable> writeGranted = new ArrayList<>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        if (!handleShareIntent(getIntent()) && !handleFlipResult(getIntent())) {
            shotPanel.rescan(null);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!handleShareIntent(intent)) handleFlipResult(intent);
    }

    @Override protected void onPause() {
        super.onPause();
        if (webPanel != null) webPanel.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (flipPanel != null) flipPanel.refreshState();
    }

    /** 自動翻拍完成後回到 App：切到 epub 分頁並只勾選這次翻拍的批次。 */
    private boolean handleFlipResult(Intent intent) {
        String folder = intent == null ? null : intent.getStringExtra(FlipService.EXTRA_FOLDER);
        if (folder == null) return false;
        intent.removeExtra(FlipService.EXTRA_FOLDER);
        selectTab(0);
        shotPanel.rescan(folder);
        Toast.makeText(this, "已載入這次翻拍的批次，確認後即可建立 PDF", Toast.LENGTH_LONG).show();
        return true;
    }

    /** 從瀏覽器「分享」網址到本工具時，直接開啟網頁長截圖分頁。 */
    private boolean handleShareIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return false;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return false;
        Matcher m = Pattern.compile("https?://\\S+").matcher(text);
        if (!m.find()) return false;
        selectTab(1);
        webPanel.loadUrl(m.group());
        return true;
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private View buildUi() {
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.PAGE_BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(12), dp(18), dp(4));
        header.addView(Ui.text(this, "EPUB 擷取圖片整合工具", 22, Ui.GREEN_DARK, true));
        header.addView(Ui.text(this, "EPUB 自動翻拍 · 網頁長截圖 · 批次合併 PDF", 13, Ui.MUTED, false));
        root.addView(header);

        LinearLayout tabs = Ui.row(this);
        tabs.setPadding(dp(14), dp(6), dp(14), dp(6));
        tabShot = Ui.button(this, "epub翻拍 to pdf", Ui.GREEN);
        tabWeb = Ui.button(this, "web截圖 to pdf", Ui.SLATE);
        tabShot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectTab(0);
            }
        });
        tabWeb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectTab(1);
            }
        });
        tabSlim = Ui.button(this, "pdf瘦身", Ui.SLATE);
        tabSlim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectTab(2);
            }
        });
        for (Button b : new Button[]{tabShot, tabWeb, tabSlim}) {
            b.setTextSize(13);
            b.setPadding(dp(4), 0, dp(4), 0);
        }
        tabs.addView(tabShot, Ui.weight(this, 46, 0));
        tabs.addView(tabWeb, Ui.weight(this, 46, 6));
        tabs.addView(tabSlim, Ui.weight(this, 46, 6));
        root.addView(tabs);

        FrameLayout frame = new FrameLayout(this);
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1f));

        // ---- 分頁一：截圖合併
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(8), dp(14), dp(28));
        LinearLayout info = Ui.card(this, Ui.GREEN_SOFT);
        info.addView(Ui.text(this, "在閱讀器上自動左右翻頁並截圖，或使用自己截好的圖；偵測到的不同批次可勾選、排序後合併成一份 PDF。", 14, Ui.GREEN, true));
        info.addView(Ui.text(this, "合併完成並確認 PDF 後，可選擇刪除已合併的截圖。", 13, Ui.MUTED, false));
        col.addView(info, Ui.margins(this, -1, -2, 0, 0, 0, 14));
        flipPanel = new FlipPanel(this);
        col.addView(flipPanel.getView(), Ui.margins(this, -1, -2, 0, 0, 0, 14));
        shotPanel = new MergePanel(this, this, 1000, true, 2);
        col.addView(shotPanel.getView());
        TextView ver = Ui.text(this, "v" + versionName() + " · Android 8.0 以上", 12, Ui.MUTED, false);
        ver.setGravity(android.view.Gravity.CENTER);
        col.addView(ver, Ui.margins(this, -1, -2, 0, 18, 0, 0));
        sv.addView(col, new FrameLayout.LayoutParams(-1, -2));
        shotView = sv;

        // ---- 分頁二：網頁長截圖
        webPanel = new WebCapturePanel(this, this, 2000);
        webView = webPanel.getView();

        frame.addView(shotView, new FrameLayout.LayoutParams(-1, -1));
        frame.addView(webView, new FrameLayout.LayoutParams(-1, -1));

        // ---- 分頁三：PDF 瘦身
        slimPanel = new PdfSlimPanel(this, this, 4000);
        slimView = slimPanel.getView();
        frame.addView(slimView, new FrameLayout.LayoutParams(-1, -1));
        selectTab(0);

        // Android 15 起預設滿版顯示，需自行避開狀態列、導覽列與鍵盤
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                    v.setPadding(i.left, i.top, i.right, i.bottom);
                } else {
                    v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                            in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
                }
                return in;
            }
        });
        return root;
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "2.0";
        }
    }

    private void selectTab(int t) {
        currentTab = t;
        shotView.setVisibility(t == 0 ? View.VISIBLE : View.GONE);
        webView.setVisibility(t == 1 ? View.VISIBLE : View.GONE);
        slimView.setVisibility(t == 2 ? View.VISIBLE : View.GONE);
        tabSlim.setBackgroundTintList(ColorStateList.valueOf(t == 2 ? Ui.GREEN : Ui.SLATE));
        tabShot.setBackgroundTintList(ColorStateList.valueOf(t == 0 ? Ui.GREEN : Ui.SLATE));
        tabWeb.setBackgroundTintList(ColorStateList.valueOf(t == 1 ? Ui.GREEN : Ui.SLATE));
    }

    // ================================================================ Host

    @Override public void ensureReadMedia(Runnable granted, Runnable denied) {
        String[] perms;
        if (Build.VERSION.SDK_INT >= 34) {
            perms = new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        } else if (Build.VERSION.SDK_INT >= 33) {
            perms = new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        } else {
            perms = new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        }
        if (hasAnyRead()) {
            granted.run();
            return;
        }
        readGranted.add(granted);
        readDenied.add(denied);
        if (readGranted.size() == 1) requestPermissions(perms, REQ_READ_MEDIA);
    }

    private boolean hasAnyRead() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED) return true;
            return Build.VERSION.SDK_INT >= 34
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void ensureLegacyWrite(Runnable granted) {
        if (Build.VERSION.SDK_INT >= 30
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            granted.run();
            return;
        }
        writeGranted.add(granted);
        if (writeGranted.size() == 1) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE_LEGACY);
        }
    }

    @Override public void startForResult(Intent i, int requestCode) {
        try {
            startActivityForResult(i, requestCode);
        } catch (Exception e) {
            Toast.makeText(this, "無法開啟系統檔案選擇器：" + Ui.friendly(e), Toast.LENGTH_LONG).show();
        }
    }

    @Override public void startSenderForResult(PendingIntent pi, int requestCode) {
        try {
            startIntentSenderForResult(pi.getIntentSender(), requestCode, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException e) {
            Toast.makeText(this, "無法開啟刪除確認視窗：" + Ui.friendly(e), Toast.LENGTH_LONG).show();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_READ_MEDIA) {
            List<Runnable> run = new ArrayList<>(hasAnyRead() ? readGranted : readDenied);
            readGranted.clear();
            readDenied.clear();
            for (Runnable r : run) r.run();
        } else if (requestCode == REQ_WRITE_LEGACY) {
            boolean ok = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            List<Runnable> run = new ArrayList<>(writeGranted);
            writeGranted.clear();
            if (ok) {
                for (Runnable r : run) r.run();
            } else {
                Toast.makeText(this, "未取得儲存權限，無法在 Android 10 以下儲存或刪除相簿圖片。", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (shotPanel.onActivityResult(requestCode, resultCode, data)) return;
        if (slimPanel.onActivityResult(requestCode, resultCode, data)) return;
        webPanel.getMergePanel().onActivityResult(requestCode, resultCode, data);
    }

    @Override public void onBackPressed() {
        if (currentTab == 1 && webPanel.onBack()) return;
        if (shotPanel.isWorking() || webPanel.isWorking() || slimPanel.isWorking()) {
            new AlertDialog.Builder(this)
                    .setTitle("PDF 尚在建立")
                    .setMessage("要停止目前工作並離開嗎？")
                    .setNegativeButton("繼續處理", null)
                    .setPositiveButton("停止並離開", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            shotPanel.stop();
                            webPanel.getMergePanel().stop();
                            slimPanel.stop();
                            finish();
                        }
                    })
                    .show();
            return;
        }
        if (currentTab != 0) {
            selectTab(0);
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        webPanel.destroy();
        slimPanel.destroy();
        super.onDestroy();
    }
}
