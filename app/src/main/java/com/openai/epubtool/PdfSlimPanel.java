package com.openai.epubtool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 「pdf瘦身」分頁：選取手機中的 PDF → 選擇瘦身程度 → 預覽原始與瘦身後的效果、估算大小 → 另存新檔。
 * 作法是把每頁以設定的解析度重新繪製，再以 JPEG 壓縮存成新的 PDF。
 */
final class PdfSlimPanel {
    private static final int[][] PRESETS = {
            {150, 85}, // 輕度
            {110, 70}, // 中度
            {80, 55},  // 強力
    };
    private static final String[] PRESET_LABELS = {
            "輕度：150 dpi・畫質 85（文字清楚，縮小較少）",
            "中度：110 dpi・畫質 70（建議，一般閱讀）",
            "強力：80 dpi・畫質 55（檔案最小，細字可能模糊）",
            "自訂"
    };
    /** 每頁最多像素數，避免長頁面記憶體不足。 */
    private static final int MAX_PIXELS = 10_000_000;

    static final class Settings {
        int dpi;
        int quality;
        boolean gray;

        String describe() {
            return dpi + " dpi・畫質 " + quality + (gray ? "・灰階" : "");
        }
    }

    private final Activity act;
    private final MergePanel.Host host;
    private final int reqOpen, reqSave;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** PdfRenderer 不能同時多執行緒使用，所有繪製都排在這個執行緒。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicInteger previewGen = new AtomicInteger();
    private final AtomicBoolean cancel = new AtomicBoolean();

    private ScrollView root;
    private TextView fileInfo, customLabel, estimateText, pageLabel, previewInfo, statusText;
    private RadioGroup presets;
    private LinearLayout customBox;
    private SeekBar dpiBar, qualityBar;
    private CheckBox grayBox, zoomBox;
    private Button showOrig, showSlim, prevBtn, nextBtn, saveBtn, cancelBtn, shareBtn;
    private ImageView previewImage;
    private ProgressBar progress;

    private Uri srcUri;
    private String srcName;
    private long srcSize;
    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    private int pageCount;
    private int page;
    private boolean showingSlim = true;
    private boolean working;
    private Uri lastOutput;
    private Bitmap shownBitmap;

    PdfSlimPanel(Activity act, MergePanel.Host host, int reqBase) {
        this.act = act;
        this.host = host;
        this.reqOpen = reqBase + 1;
        this.reqSave = reqBase + 2;
        this.prefs = act.getSharedPreferences("epubtool", Context.MODE_PRIVATE);
        build();
    }

    View getView() {
        return root;
    }

    boolean isWorking() {
        return working;
    }

    void stop() {
        cancel.set(true);
    }

    private int dp(float v) {
        return Ui.dp(act, v);
    }

    // ================================================================ 介面

    private void build() {
        root = new ScrollView(act);
        root.setFillViewport(true);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(8), dp(14), dp(28));
        root.addView(col, new FrameLayout.LayoutParams(-1, -2));

        // ---- 1 選擇 PDF
        LinearLayout c1 = Ui.card(act, Color.WHITE);
        c1.addView(Ui.stepTitle(act, "1", "選擇要瘦身的 PDF"));
        Button pick = Ui.button(act, "從手機選取 PDF", Ui.GREEN);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (working) return;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/pdf");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                host.startForResult(i, reqOpen);
            }
        });
        c1.addView(pick, Ui.margins(act, -1, dp(48), 0, 4, 0, 6));
        fileInfo = Ui.text(act, "尚未選取 PDF", 13, Ui.MUTED, false);
        c1.addView(fileInfo);
        col.addView(c1, Ui.margins(act, -1, -2, 0, 0, 0, 14));

        // ---- 2 瘦身程度
        LinearLayout c2 = Ui.card(act, Color.WHITE);
        c2.addView(Ui.stepTitle(act, "2", "選擇瘦身程度"));
        c2.addView(Ui.text(act, "每頁會依設定的解析度重新繪製並以 JPEG 壓縮。瘦身後文字會變成圖片（無法選取、搜尋），適合截圖、掃描類 PDF。", 13, Ui.MUTED, false));
        presets = new RadioGroup(act);
        for (int i = 0; i < PRESET_LABELS.length; i++) {
            RadioButton rb = new RadioButton(act);
            rb.setId(3000 + i);
            rb.setText(PRESET_LABELS[i]);
            presets.addView(rb);
        }
        presets.check(3000 + Math.max(0, Math.min(3, prefs.getInt("slim.preset", 1))));
        presets.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int id) {
                customBox.setVisibility(id == 3003 ? View.VISIBLE : View.GONE);
                settingsChanged();
            }
        });
        c2.addView(presets);

        customBox = new LinearLayout(act);
        customBox.setOrientation(LinearLayout.VERTICAL);
        customLabel = Ui.text(act, "", 13, Ui.INK, true);
        customBox.addView(customLabel);
        customBox.addView(Ui.text(act, "解析度（50–200 dpi）", 12, Ui.MUTED, false));
        dpiBar = new SeekBar(act);
        dpiBar.setMax(150);
        dpiBar.setProgress(prefs.getInt("slim.dpi", 110) - 50);
        customBox.addView(dpiBar);
        customBox.addView(Ui.text(act, "JPEG 畫質（30–95）", 12, Ui.MUTED, false));
        qualityBar = new SeekBar(act);
        qualityBar.setMax(65);
        qualityBar.setProgress(prefs.getInt("slim.quality", 70) - 30);
        customBox.addView(qualityBar);
        SeekBar.OnSeekBarChangeListener sl = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                updateCustomLabel();
            }

            @Override public void onStartTrackingTouch(SeekBar s) {
            }

            @Override public void onStopTrackingTouch(SeekBar s) {
                settingsChanged();
            }
        };
        dpiBar.setOnSeekBarChangeListener(sl);
        qualityBar.setOnSeekBarChangeListener(sl);
        customBox.setVisibility(presets.getCheckedRadioButtonId() == 3003 ? View.VISIBLE : View.GONE);
        c2.addView(customBox);
        grayBox = new CheckBox(act);
        grayBox.setText("轉成灰階（黑白文件可再縮小）");
        grayBox.setChecked(prefs.getBoolean("slim.gray", false));
        grayBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                settingsChanged();
            }
        });
        c2.addView(grayBox);
        estimateText = Ui.text(act, "", 14, Ui.GREEN_DARK, true);
        c2.addView(estimateText, Ui.margins(act, -1, -2, 0, 6, 0, 0));
        col.addView(c2, Ui.margins(act, -1, -2, 0, 0, 0, 14));
        updateCustomLabel();

        // ---- 3 預覽
        LinearLayout c3 = Ui.card(act, Color.WHITE);
        c3.addView(Ui.stepTitle(act, "3", "預覽確認效果"));
        LinearLayout tg = Ui.row(act);
        showOrig = Ui.button(act, "原始", Ui.SLATE);
        showOrig.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showingSlim = false;
                refreshPreview();
            }
        });
        showSlim = Ui.button(act, "瘦身後", Ui.GREEN);
        showSlim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showingSlim = true;
                refreshPreview();
            }
        });
        tg.addView(showOrig, Ui.weight(act, 44, 0));
        tg.addView(showSlim, Ui.weight(act, 44, 8));
        c3.addView(tg);
        zoomBox = new CheckBox(act);
        zoomBox.setText("放大 2 倍檢視細節（可左右上下捲動）");
        zoomBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                refreshPreview();
            }
        });
        c3.addView(zoomBox);

        LinearLayout pv = Ui.row(act);
        prevBtn = Ui.smallButton(act, "◀", Ui.SLATE);
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                goPage(page - 1);
            }
        });
        nextBtn = Ui.smallButton(act, "▶", Ui.SLATE);
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                goPage(page + 1);
            }
        });
        ScrollView vs = new ScrollView(act);
        vs.setBackgroundColor(Color.rgb(20, 28, 42));
        HorizontalScrollView hs = new HorizontalScrollView(act);
        previewImage = new ImageView(act);
        previewImage.setAdjustViewBounds(true);
        previewImage.setScaleType(ImageView.ScaleType.FIT_START);
        hs.addView(previewImage, new FrameLayout.LayoutParams(-2, -2));
        vs.addView(hs, new FrameLayout.LayoutParams(-1, -2));
        pv.addView(prevBtn, new LinearLayout.LayoutParams(dp(40), dp(96)));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, dp(420), 1f);
        vp.setMargins(dp(4), 0, dp(4), 0);
        pv.addView(vs, vp);
        pv.addView(nextBtn, new LinearLayout.LayoutParams(dp(40), dp(96)));
        c3.addView(pv, Ui.margins(act, -1, -2, 0, 6, 0, 4));
        pageLabel = Ui.text(act, "", 13, Ui.INK, true);
        pageLabel.setGravity(Gravity.CENTER);
        c3.addView(pageLabel);
        previewInfo = Ui.text(act, "選取 PDF 後即可預覽", 12, Ui.MUTED, false);
        previewInfo.setGravity(Gravity.CENTER);
        c3.addView(previewInfo);
        col.addView(c3, Ui.margins(act, -1, -2, 0, 0, 0, 14));

        // ---- 4 另存新檔
        LinearLayout c4 = Ui.card(act, Color.WHITE);
        c4.addView(Ui.stepTitle(act, "4", "另存新檔"));
        c4.addView(Ui.text(act, "原始 PDF 不會被修改，瘦身結果另存成新檔案。", 13, Ui.MUTED, false));
        saveBtn = Ui.button(act, "選擇儲存位置並另存瘦身 PDF", Ui.GREEN);
        saveBtn.setEnabled(false);
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestSave();
            }
        });
        c4.addView(saveBtn, Ui.margins(act, -1, dp(50), 0, 10, 0, 6));
        progress = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        c4.addView(progress);
        statusText = Ui.text(act, "", 13, Ui.MUTED, false);
        c4.addView(statusText);
        LinearLayout br = Ui.row(act);
        cancelBtn = Ui.button(act, "停止", Ui.RED);
        cancelBtn.setEnabled(false);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cancel.set(true);
                statusText.setText("正在停止…");
            }
        });
        shareBtn = Ui.button(act, "分享 PDF", Ui.BLUE);
        shareBtn.setEnabled(false);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                share();
            }
        });
        br.addView(cancelBtn, Ui.weight(act, 46, 0));
        br.addView(shareBtn, Ui.weight(act, 46, 8));
        c4.addView(br, Ui.margins(act, -1, -2, 0, 8, 0, 0));
        col.addView(c4);
        updateNav();
    }

    private void updateCustomLabel() {
        customLabel.setText("自訂：" + (dpiBar.getProgress() + 50) + " dpi・畫質 " + (qualityBar.getProgress() + 30));
    }

    private Settings settings() {
        Settings s = new Settings();
        int id = presets.getCheckedRadioButtonId() - 3000;
        if (id >= 0 && id < PRESETS.length) {
            s.dpi = PRESETS[id][0];
            s.quality = PRESETS[id][1];
        } else {
            s.dpi = dpiBar.getProgress() + 50;
            s.quality = qualityBar.getProgress() + 30;
        }
        s.gray = grayBox.isChecked();
        return s;
    }

    private void settingsChanged() {
        Settings s = settings();
        prefs.edit().putInt("slim.preset", presets.getCheckedRadioButtonId() - 3000)
                .putInt("slim.dpi", dpiBar.getProgress() + 50).putInt("slim.quality", qualityBar.getProgress() + 30)
                .putBoolean("slim.gray", s.gray).apply();
        showingSlim = true;
        refreshPreview();
        estimate();
    }

    private void updateNav() {
        prevBtn.setEnabled(renderer != null && page > 0);
        nextBtn.setEnabled(renderer != null && page < pageCount - 1);
        showOrig.setBackgroundTintList(android.content.res.ColorStateList.valueOf(showingSlim ? Ui.SLATE : Ui.GREEN));
        showSlim.setBackgroundTintList(android.content.res.ColorStateList.valueOf(showingSlim ? Ui.GREEN : Ui.SLATE));
        pageLabel.setText(renderer == null ? "" : "第 " + (page + 1) + " / " + pageCount + " 頁・" + (showingSlim ? "瘦身後" : "原始"));
    }

    // ================================================================ 開啟

    private void open(final Uri uri) {
        closeRenderer();
        srcUri = uri;
        srcName = MediaRepo.queryDisplayName(act, uri);
        srcSize = querySize(uri);
        fileInfo.setText("正在開啟…");
        try {
            pfd = act.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) throw new IOException("無法開啟檔案");
            if (srcSize <= 0) srcSize = pfd.getStatSize();
            renderer = new PdfRenderer(pfd);
            pageCount = renderer.getPageCount();
        } catch (SecurityException e) {
            closeRenderer();
            fail("此 PDF 有密碼保護或加密，無法瘦身。");
            return;
        } catch (Exception e) {
            closeRenderer();
            fail("無法開啟 PDF：" + Ui.friendly(e));
            return;
        }
        page = 0;
        fileInfo.setText(srcName + "\n" + pageCount + " 頁・" + fmtSize(srcSize));
        fileInfo.setTextColor(Ui.INK);
        saveBtn.setEnabled(pageCount > 0);
        shareBtn.setEnabled(false);
        lastOutput = null;
        statusText.setText("");
        progress.setProgress(0);
        showingSlim = true;
        refreshPreview();
        estimate();
    }

    private void fail(String msg) {
        fileInfo.setText(msg);
        fileInfo.setTextColor(Ui.RED);
        saveBtn.setEnabled(false);
        updateNav();
    }

    private void closeRenderer() {
        final PdfRenderer r = renderer;
        final ParcelFileDescriptor f = pfd;
        renderer = null;
        pfd = null;
        pageCount = 0;
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (r != null) r.close();
                } catch (Exception ignored) {
                }
                try {
                    if (f != null) f.close();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private long querySize(Uri uri) {
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }

    static String fmtSize(long b) {
        if (b < 0) return "大小未知";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        return String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024.0);
    }

    // ================================================================ 繪製（只在 worker 執行緒）

    /** 以 dpi 繪製第 i 頁（白底）。 */
    private static Bitmap renderPage(PdfRenderer r, int i, float dpi) {
        PdfRenderer.Page p = r.openPage(i);
        try {
            float s = dpi / 72f;
            int w = Math.max(1, Math.round(p.getWidth() * s));
            int h = Math.max(1, Math.round(p.getHeight() * s));
            long px = (long) w * h;
            if (px > MAX_PIXELS) {
                float k = (float) Math.sqrt(MAX_PIXELS / (double) px);
                w = Math.max(1, Math.round(w * k));
                h = Math.max(1, Math.round(h * k));
            }
            if (h > 65000) {
                w = Math.max(1, Math.round(w * 65000f / h));
                h = 65000;
            }
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return b;
        } finally {
            p.close();
        }
    }

    private static void toGray(Bitmap b) {
        int w = b.getWidth();
        int[] row = new int[w];
        for (int y = 0; y < b.getHeight(); y++) {
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int c = row[x];
                int g = (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 150 + (c & 0xFF) * 29) >> 8;
                row[x] = 0xFF000000 | (g << 16) | (g << 8) | g;
            }
            b.setPixels(row, 0, w, 0, y, w, 1);
        }
    }

    static final class Slimmed {
        byte[] jpeg;
        int w, h;
        float wPt, hPt;
    }

    private static Slimmed slimPage(PdfRenderer r, int i, Settings s) {
        float wPt, hPt;
        PdfRenderer.Page p = r.openPage(i);
        try {
            wPt = p.getWidth();
            hPt = p.getHeight();
        } finally {
            p.close();
        }
        Bitmap b = renderPage(r, i, s.dpi);
        try {
            if (s.gray) toGray(b);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, s.quality, bos);
            Slimmed out = new Slimmed();
            out.jpeg = bos.toByteArray();
            out.w = b.getWidth();
            out.h = b.getHeight();
            out.wPt = wPt;
            out.hPt = hPt;
            return out;
        } finally {
            b.recycle();
        }
    }

    // ================================================================ 預覽

    private void goPage(int p) {
        if (renderer == null) return;
        page = Math.max(0, Math.min(pageCount - 1, p));
        refreshPreview();
    }

    private void refreshPreview() {
        updateNav();
        final PdfRenderer r = renderer;
        if (r == null) return;
        final int gen = previewGen.incrementAndGet();
        final int idx = page;
        final boolean slim = showingSlim;
        final Settings s = settings();
        final int viewW = Math.max(dp(200), previewImage.getRootView().getWidth() - dp(120));
        final int targetW = zoomBox.isChecked() ? viewW * 2 : viewW;
        previewInfo.setText("正在產生預覽…");
        worker.execute(new Runnable() {
            @Override public void run() {
                if (gen != previewGen.get() || r != renderer) return;
                Bitmap shown = null;
                String info;
                try {
                    if (slim) {
                        Slimmed sp = slimPage(r, idx, s);
                        shown = BitmapFactory.decodeByteArray(sp.jpeg, 0, sp.jpeg.length);
                        info = "此頁瘦身後約 " + fmtSize(sp.jpeg.length) + "（" + sp.w + "×" + sp.h + " px，" + s.describe() + "）";
                    } else {
                        // 原始：以足夠高的解析度繪製（約 200 dpi）
                        shown = renderPage(r, idx, 200);
                        info = "原始頁面（以約 200 dpi 顯示）";
                    }
                } catch (Throwable e) {
                    info = "預覽失敗：" + Ui.friendly(e);
                }
                final Bitmap fb = shown;
                final String fi = info;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (gen != previewGen.get()) {
                            if (fb != null) fb.recycle();
                            return;
                        }
                        if (fb != null) {
                            // 以「畫面寬度」或「2 倍寬」顯示，同一頁原始／瘦身後大小一致，方便比較
                            int h = Math.round(fb.getHeight() * (targetW / (float) fb.getWidth()));
                            previewImage.setLayoutParams(new FrameLayout.LayoutParams(targetW, h));
                            previewImage.setScaleType(ImageView.ScaleType.FIT_XY);
                            previewImage.setImageBitmap(fb);
                            if (shownBitmap != null) shownBitmap.recycle();
                            shownBitmap = fb;
                        }
                        previewInfo.setText(fi);
                    }
                });
            }
        });
    }

    /** 抽樣最多 5 頁壓縮，推估整份大小。 */
    private void estimate() {
        final PdfRenderer r = renderer;
        if (r == null) {
            estimateText.setText("");
            return;
        }
        final int gen = previewGen.get();
        final Settings s = settings();
        final int n = pageCount;
        estimateText.setText("正在估算瘦身後大小…");
        worker.execute(new Runnable() {
            @Override public void run() {
                if (r != renderer) return;
                int samples = Math.min(5, n);
                long sum = 0;
                try {
                    for (int k = 0; k < samples; k++) {
                        if (previewGen.get() - gen > 3) return;
                        int idx = samples == 1 ? 0 : Math.round(k * (n - 1) / (float) (samples - 1));
                        sum += slimPage(r, idx, s).jpeg.length;
                    }
                } catch (final Throwable e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            estimateText.setText("無法估算：" + Ui.friendly(e));
                        }
                    });
                    return;
                }
                final long est = sum * n / samples + n * 400L + 1000;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (r != renderer) return;
                        String t = "預估：" + fmtSize(srcSize) + " → 約 " + fmtSize(est);
                        if (srcSize > 0) {
                            long pct = Math.round(100.0 * (srcSize - est) / srcSize);
                            t += pct >= 0 ? "（約減少 " + pct + "%）" : "（約增加 " + (-pct) + "%，建議選更強的瘦身程度）";
                        }
                        estimateText.setText(t);
                        estimateText.setTextColor(srcSize > 0 && est >= srcSize ? Ui.RED : Ui.GREEN_DARK);
                    }
                });
            }
        });
    }

    // ================================================================ 另存新檔

    private void requestSave() {
        if (renderer == null || working) return;
        String base = srcName == null ? "document" : srcName.replaceAll("(?i)\\.pdf$", "");
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        i.putExtra(Intent.EXTRA_TITLE, base + "_瘦身.pdf");
        host.startForResult(i, reqSave);
    }

    private void startSave(final Uri out) {
        final PdfRenderer r = renderer;
        if (r == null) return;
        if (out.equals(srcUri)) {
            Toast.makeText(act, "不能覆蓋原始檔案，請另存成新檔名。", Toast.LENGTH_LONG).show();
            return;
        }
        final Settings s = settings();
        final int n = pageCount;
        working = true;
        cancel.set(false);
        saveBtn.setEnabled(false);
        cancelBtn.setEnabled(true);
        shareBtn.setEnabled(false);
        progress.setProgress(0);
        statusText.setText("準備瘦身…");
        worker.execute(new Runnable() {
            @Override public void run() {
                long written = -1;
                Throwable err = null;
                OutputStream os = null;
                try {
                    os = act.getContentResolver().openOutputStream(out, "w");
                    if (os == null) throw new IOException("無法開啟輸出檔案");
                    os = new BufferedOutputStream(os, 256 * 1024);
                    JpegPdfWriter w = new JpegPdfWriter(os);
                    for (int i = 0; i < n; i++) {
                        if (cancel.get()) throw new PdfMaker.CancelledException();
                        Slimmed sp = slimPage(r, i, s);
                        w.addPage(sp.wPt, sp.hPt, sp.jpeg, sp.w, sp.h);
                        final int done = i + 1;
                        final long now = w.bytesWritten();
                        ui.post(new Runnable() {
                            @Override public void run() {
                                progress.setProgress(done * 100 / n);
                                statusText.setText("正在處理第 " + done + " / " + n + " 頁（目前 " + fmtSize(now) + "）");
                            }
                        });
                    }
                    w.finish();
                    written = w.bytesWritten();
                } catch (Throwable e) {
                    err = e;
                } finally {
                    try {
                        if (os != null) os.close();
                    } catch (Exception ignored) {
                    }
                }
                if (err != null) {
                    try {
                        android.provider.DocumentsContract.deleteDocument(act.getContentResolver(), out);
                    } catch (Exception ignored) {
                    }
                }
                final Throwable fe = err;
                final long fw = written;
                ui.post(new Runnable() {
                    @Override public void run() {
                        saveDone(out, fw, fe);
                    }
                });
            }
        });
    }

    private void saveDone(Uri out, long size, Throwable e) {
        working = false;
        cancelBtn.setEnabled(false);
        saveBtn.setEnabled(renderer != null);
        if (e != null) {
            progress.setProgress(0);
            if (e instanceof PdfMaker.CancelledException) {
                statusText.setText("已停止，未保留不完整的檔案。");
            } else {
                String msg = e instanceof OutOfMemoryError ? "記憶體不足，請選擇較低的解析度再試。" : Ui.friendly(e);
                statusText.setText("瘦身失敗：" + msg);
                new AlertDialog.Builder(act).setTitle("瘦身失敗").setMessage(msg).setPositiveButton("確定", null).show();
            }
            return;
        }
        lastOutput = out;
        shareBtn.setEnabled(true);
        progress.setProgress(100);
        String msg = "完成！" + fmtSize(srcSize) + " → " + fmtSize(size);
        if (srcSize > 0) {
            long pct = Math.round(100.0 * (srcSize - size) / srcSize);
            msg += pct >= 0 ? "（減少 " + pct + "%）" : "（反而增加 " + (-pct) + "%）";
        }
        statusText.setText(msg);
        AlertDialog.Builder d = new AlertDialog.Builder(act).setTitle("瘦身完成")
                .setMessage(msg + (srcSize > 0 && size >= srcSize
                        ? "\n\n新檔案沒有比較小，原始 PDF 可能已經很精簡。可改用更強的瘦身程度，或保留原始檔案。" : "")
                        + "\n\n原始 PDF 未被修改。")
                .setPositiveButton("分享 PDF", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) {
                        share();
                    }
                })
                .setNegativeButton("完成", null);
        d.show();
    }

    private void share() {
        if (lastOutput == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("application/pdf");
        i.putExtra(Intent.EXTRA_STREAM, lastOutput);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        act.startActivity(Intent.createChooser(i, "分享 PDF"));
    }

    boolean onActivityResult(int req, int res, Intent data) {
        if (req == reqOpen) {
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) open(data.getData());
            return true;
        }
        if (req == reqSave) {
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) startSave(data.getData());
            return true;
        }
        return false;
    }

    void destroy() {
        closeRenderer();
        worker.shutdown();
    }
}
