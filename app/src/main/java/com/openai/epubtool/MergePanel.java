package com.openai.epubtool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 合併面板（兩個分頁共用）：
 * 偵測批次 → 勾選／排序 → 指定封面 →（裁切）→ 建立 PDF → 確認後刪除已合併截圖。
 */
final class MergePanel {
    interface Host {
        void ensureReadMedia(Runnable granted, Runnable denied);

        void ensureLegacyWrite(Runnable granted);

        void startForResult(Intent i, int requestCode);

        void startSenderForResult(android.app.PendingIntent pi, int requestCode);
    }

    private final Activity act;
    private final Host host;
    private final int reqPick, reqCreate, reqCover, reqDelete;
    private final boolean screenshotMode;
    private final String prefKey;
    private final SharedPreferences prefs;

    private final List<Batch> batches = new ArrayList<>();
    private int manualCounter = 0;
    private ImageItem cover;
    private RectF crop = new RectF(0, 0, 1, 1);
    private Uri previewUri;
    private Uri lastOutput;
    private final List<ImageItem> lastMerged = new ArrayList<>();
    private int lastPageCount;
    private int pendingDeleteCount;
    private boolean working;
    private final AtomicBoolean cancel = new AtomicBoolean();
    private boolean scanning;
    private String selectAfterScan;

    private LinearLayout root;
    private LinearLayout batchList;
    private TextView batchStatus, selectionSummary, coverName, cropSummary, statusText;
    private EditText gapInput;
    private CheckBox allAlbums, systemShots, reverseOrder, useCover, coverNoDup, fitToImage;
    private ImageView coverThumb;
    private CropView cropView;
    private CheckBox cropCover;
    private TextView previewPosLabel;
    private Button prevShot, nextShot;
    /** 框選預覽目前顯示的是 PDF 第幾頁（0 起算）。 */
    private int previewPos;
    private Button createButton, cancelButton, shareButton, deleteButton;
    private ProgressBar progress;

    private final int firstStep;

    MergePanel(Activity act, Host host, int reqBase, boolean screenshotMode, int firstStep) {
        this.firstStep = firstStep;
        this.act = act;
        this.host = host;
        this.reqPick = reqBase + 1;
        this.reqCreate = reqBase + 2;
        this.reqCover = reqBase + 3;
        this.reqDelete = reqBase + 4;
        this.screenshotMode = screenshotMode;
        this.prefKey = screenshotMode ? "shot" : "web";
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
        root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int n = firstStep;

        // ---- 1 批次
        LinearLayout c1 = Ui.card(act, Color.WHITE);
        c1.addView(Ui.stepTitle(act, String.valueOf(n++), screenshotMode ? "選擇截圖批次" : "選擇網頁截圖批次"));
        c1.addView(Ui.text(act, screenshotMode
                ? "自動偵測上方自動翻拍產生的批次；勾選下方選項也可納入手機系統截圖（依拍攝時間間隔分批）。勾選要合併的批次，用 ▲▼ 調整順序（由上到下即 PDF 頁序）。"
                : "網頁長截圖每次輸出為一個批次（存於 Pictures/" + MediaRepo.APP_FOLDER + "）。勾選要合併的批次並用 ▲▼ 調整順序。",
                13, Ui.MUTED, false));
        LinearLayout r = Ui.row(act);
        Button rescan = Ui.button(act, "重新偵測批次", Ui.GREEN);
        rescan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rescan(null);
            }
        });
        Button pick = Ui.button(act, "手動選取圖片", Ui.SLATE);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pickImages();
            }
        });
        r.addView(rescan, Ui.weight(act, 46, 0));
        r.addView(pick, Ui.weight(act, 46, 8));
        c1.addView(r, Ui.margins(act, -1, -2, 0, 10, 0, 4));

        if (screenshotMode) {
            LinearLayout g = Ui.row(act);
            g.addView(Ui.text(act, "相隔超過", 14, Ui.INK, false));
            gapInput = new EditText(act);
            gapInput.setInputType(InputType.TYPE_CLASS_NUMBER);
            gapInput.setText(String.valueOf(prefs.getInt("gap", 3)));
            gapInput.setGravity(Gravity.CENTER);
            gapInput.setSelectAllOnFocus(true);
            g.addView(gapInput, new LinearLayout.LayoutParams(dp(64), -2));
            g.addView(Ui.text(act, "分鐘就分成新批次", 14, Ui.INK, false));
            c1.addView(g);
            systemShots = new CheckBox(act);
            systemShots.setText("也偵測手機系統截圖（檔名 Screenshot 開頭）");
            systemShots.setChecked(prefs.getBoolean("systemShots", false));
            systemShots.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                    rescan(null);
                }
            });
            c1.addView(systemShots);
            allAlbums = new CheckBox(act);
            allAlbums.setText("也顯示其他相簿的圖片（不只截圖）");
            allAlbums.setChecked(prefs.getBoolean("allAlbums", false));
            c1.addView(allAlbums);
        }
        batchStatus = Ui.text(act, "按「重新偵測批次」讀取相簿中的截圖。", 13, Ui.MUTED, false);
        c1.addView(batchStatus, Ui.margins(act, -1, -2, 0, 6, 0, 6));
        batchList = new LinearLayout(act);
        batchList.setOrientation(LinearLayout.VERTICAL);
        c1.addView(batchList);
        reverseOrder = new CheckBox(act);
        reverseOrder.setText("反轉頁面順序");
        reverseOrder.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                selectionChanged();
            }
        });
        c1.addView(reverseOrder);
        selectionSummary = Ui.text(act, "尚未勾選批次", 14, Ui.INK, true);
        c1.addView(selectionSummary, Ui.margins(act, -1, -2, 0, 4, 0, 0));
        root.addView(c1, Ui.margins(act, -1, -2, 0, 0, 0, 14));

        // ---- 2 封面
        LinearLayout c2 = Ui.card(act, Color.WHITE);
        c2.addView(Ui.stepTitle(act, String.valueOf(n++), "指定 PDF 封面"));
        useCover = new CheckBox(act);
        useCover.setText("指定合併後 PDF 的封面（第 1 頁）");
        useCover.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                if (on && cover == null) chooseCoverFromBatches();
                refreshCover();
                selectionChanged();
            }
        });
        c2.addView(useCover);
        LinearLayout cr = Ui.row(act);
        coverThumb = new ImageView(act);
        coverThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverThumb.setBackgroundColor(Ui.LINE);
        cr.addView(coverThumb, new LinearLayout.LayoutParams(dp(64), dp(88)));
        coverName = Ui.text(act, "尚未選擇封面", 13, Ui.MUTED, false);
        LinearLayout.LayoutParams cnp = new LinearLayout.LayoutParams(0, -2, 1f);
        cnp.setMargins(dp(12), 0, 0, 0);
        cr.addView(coverName, cnp);
        c2.addView(cr, Ui.margins(act, -1, -2, 0, 6, 0, 6));
        LinearLayout cb = Ui.row(act);
        Button fromBatch = Ui.smallButton(act, "從已勾選批次選擇", Ui.GREEN);
        fromBatch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseCoverFromBatches();
            }
        });
        Button fromFile = Ui.smallButton(act, "從檔案選擇", Ui.SLATE);
        fromFile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                host.startForResult(i, reqCover);
            }
        });
        cb.addView(fromBatch, Ui.weight(act, 44, 0));
        cb.addView(fromFile, Ui.weight(act, 44, 8));
        c2.addView(cb);
        coverNoDup = new CheckBox(act);
        coverNoDup.setText("封面圖片不再重複出現在內頁");
        coverNoDup.setChecked(true);
        coverNoDup.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                selectionChanged();
            }
        });
        c2.addView(coverNoDup);
        root.addView(c2, Ui.margins(act, -1, -2, 0, 0, 0, 14));

        // ---- 3 裁切（只有截圖分頁）
        if (screenshotMode) {
            LinearLayout c3 = Ui.card(act, Color.WHITE);
            c3.addView(Ui.stepTitle(act, String.valueOf(n++), "框選要保留的內容"));
            c3.addView(Ui.text(act, "在預覽圖上拖曳紅框，裁切範圍會依比例套用到全部頁面。用左右兩側的 ◀ ▶ 切換同批前後截圖，逐張確認紅框位置正確。", 13, Ui.MUTED, false));
            cropView = new CropView(act);
            cropView.setVisibility(View.GONE);
            cropView.setListener(new CropView.Listener() {
                @Override public void onCropChanged(RectF c) {
                    crop = c;
                    updateCropSummary();
                }
            });
            LinearLayout pr = Ui.row(act);
            prevShot = Ui.smallButton(act, "◀", Ui.SLATE);
            prevShot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showPreviewAt(previewPos - 1);
                }
            });
            nextShot = Ui.smallButton(act, "▶", Ui.SLATE);
            nextShot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showPreviewAt(previewPos + 1);
                }
            });
            pr.addView(prevShot, new LinearLayout.LayoutParams(dp(40), dp(96)));
            LinearLayout.LayoutParams cvp = new LinearLayout.LayoutParams(0, dp(360), 1f);
            cvp.setMargins(dp(4), 0, dp(4), 0);
            pr.addView(cropView, cvp);
            pr.addView(nextShot, new LinearLayout.LayoutParams(dp(40), dp(96)));
            c3.addView(pr, Ui.margins(act, -1, -2, 0, 10, 0, 4));
            previewPosLabel = Ui.text(act, "", 13, Ui.MUTED, false);
            previewPosLabel.setGravity(Gravity.CENTER);
            c3.addView(previewPosLabel, Ui.margins(act, -1, -2, 0, 0, 0, 6));
            cropCover = new CheckBox(act);
            cropCover.setText("封面也套用同樣的裁切");
            cropCover.setChecked(prefs.getBoolean("cropCover", true));
            cropCover.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                    prefs.edit().putBoolean("cropCover", on).apply();
                }
            });
            c3.addView(cropCover);
            cropSummary = Ui.text(act, "尚未載入預覽圖片", 13, Ui.INK, true);
            c3.addView(cropSummary);
            LinearLayout cr2 = Ui.row(act);
            Button full = Ui.button(act, "使用完整圖片", Ui.SLATE);
            full.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cropView.setCrop(new RectF(0, 0, 1, 1));
                }
            });
            Button inset = Ui.button(act, "建議內縮 3%", Ui.SLATE);
            inset.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cropView.setCrop(new RectF(0.03f, 0.03f, 0.97f, 0.97f));
                }
            });
            cr2.addView(full, Ui.weight(act, 46, 0));
            cr2.addView(inset, Ui.weight(act, 46, 8));
            c3.addView(cr2, Ui.margins(act, -1, -2, 0, 10, 0, 0));
            root.addView(c3, Ui.margins(act, -1, -2, 0, 0, 0, 14));
        }

        // ---- 4 建立 PDF
        LinearLayout c4 = Ui.card(act, Color.WHITE);
        c4.addView(Ui.stepTitle(act, String.valueOf(n), "建立、儲存與分享 PDF"));
        fitToImage = new CheckBox(act);
        fitToImage.setText("頁面高度依圖片比例（不留白，適合長截圖）");
        fitToImage.setChecked(prefs.getBoolean(prefKey + ".fit", !screenshotMode));
        c4.addView(fitToImage);
        c4.addView(Ui.text(act, "未勾選時輸出 A4 直式或橫式，自動保持圖片比例；圖片逐張處理，降低記憶體用量。", 13, Ui.MUTED, false));
        createButton = Ui.button(act, "選擇儲存位置並建立 PDF", Ui.GREEN);
        createButton.setEnabled(false);
        createButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestOutput();
            }
        });
        c4.addView(createButton, Ui.margins(act, -1, dp(50), 0, 12, 0, 8));
        progress = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        c4.addView(progress, Ui.margins(act, -1, -2, 0, 6, 0, 6));
        statusText = Ui.text(act, "準備就緒", 13, Ui.MUTED, false);
        c4.addView(statusText);
        LinearLayout br = Ui.row(act);
        cancelButton = Ui.button(act, "停止", Ui.RED);
        cancelButton.setEnabled(false);
        cancelButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cancel.set(true);
                statusText.setText("正在安全停止…");
            }
        });
        shareButton = Ui.button(act, "分享 PDF", Ui.BLUE);
        shareButton.setEnabled(false);
        shareButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                share();
            }
        });
        br.addView(cancelButton, Ui.weight(act, 46, 0));
        br.addView(shareButton, Ui.weight(act, 46, 8));
        c4.addView(br, Ui.margins(act, -1, -2, 0, 12, 0, 0));
        deleteButton = Ui.button(act, "刪除已合併的截圖…", Ui.RED);
        deleteButton.setEnabled(false);
        deleteButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete();
            }
        });
        c4.addView(deleteButton, Ui.margins(act, -1, -2, 0, 8, 0, 0));
        root.addView(c4);
    }

    // ================================================================ 批次

    /** 重新讀取相簿；selectFolder 不為 null 時，只勾選本工具輸出的該資料夾批次並放到最上面。 */
    void rescan(final String selectFolder) {
        if (scanning) return;
        selectAfterScan = selectFolder;
        host.ensureReadMedia(new Runnable() {
            @Override public void run() {
                doScan();
            }
        }, new Runnable() {
            @Override public void run() {
                batchStatus.setText("未取得相簿讀取權限，無法自動偵測批次；仍可使用「手動選取圖片」。");
            }
        });
    }

    private void doScan() {
        scanning = true;
        batchStatus.setText("正在偵測相簿中的截圖…");
        int gap = 3;
        if (gapInput != null) {
            try {
                gap = Math.max(1, Integer.parseInt(gapInput.getText().toString().trim()));
            } catch (Exception ignored) {
            }
        }
        final int fGap = gap;
        final boolean all = allAlbums != null && allAlbums.isChecked();
        final boolean sys = systemShots != null && systemShots.isChecked();
        prefs.edit().putInt("gap", gap).putBoolean("allAlbums", all).putBoolean("systemShots", sys).apply();
        new Thread(new Runnable() {
            @Override public void run() {
                List<Batch> found;
                try {
                    found = MediaRepo.scan(act, fGap, all, sys);
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            scanning = false;
                            batchStatus.setText("偵測失敗：" + Ui.friendly(e));
                        }
                    });
                    return;
                }
                // EPUB 分頁：截圖＋自動翻拍；web 分頁：只看網頁長截圖
                List<Batch> filtered = new ArrayList<>();
                for (Batch b : found) {
                    if ((b.kind == Batch.KIND_WEB) != screenshotMode) filtered.add(b);
                }
                found = filtered;
                final List<Batch> f = found;
                act.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        scanning = false;
                        applyScan(f);
                    }
                });
            }
        }, "batch-scan").start();
    }

    private void applyScan(List<Batch> found) {
        Map<String, Batch> byKey = new HashMap<>();
        for (Batch b : found) byKey.put(b.key, b);
        List<Batch> merged = new ArrayList<>();
        Set<String> used = new HashSet<>();
        // 新出現的批次放最上面
        Set<String> oldKeys = new HashSet<>();
        for (Batch b : batches) oldKeys.add(b.key);
        for (Batch b : found) {
            if (!oldKeys.contains(b.key)) {
                merged.add(b);
                used.add(b.key);
            }
        }
        // 舊批次保留使用者排列的順序與勾選
        for (Batch old : batches) {
            if (old.kind == Batch.KIND_MANUAL) {
                merged.add(old);
                continue;
            }
            Batch nb = byKey.get(old.key);
            if (nb != null && !used.contains(nb.key)) {
                nb.selected = old.selected;
                merged.add(nb);
                used.add(nb.key);
            }
        }
        if (selectAfterScan != null) {
            Batch target = null;
            for (Batch b : merged) {
                b.selected = false;
                if (b.key.equals(MediaRepo.folderKey(selectAfterScan))) target = b;
            }
            if (target != null) {
                target.selected = true;
                merged.remove(target);
                merged.add(0, target);
            }
            selectAfterScan = null;
        }
        batches.clear();
        batches.addAll(merged);
        int auto = 0;
        for (Batch b : batches) if (b.kind != Batch.KIND_MANUAL) auto++;
        batchStatus.setText(auto == 0
                ? (screenshotMode ? "尚未找到批次。可先用上方「自動翻拍」、改用「手動選取圖片」，或勾選「也偵測手機系統截圖」。" : "尚未有網頁長截圖批次，請先在「① 瀏覽與截圖」完成截圖。")
                : "偵測到 " + auto + " 個批次（最新的在最上面）。");
        renderBatches();
    }

    private void pickImages() {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        host.startForResult(i, reqPick);
    }

    private void receivePicked(Intent data) {
        final List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        for (Uri u : uris) {
            try {
                act.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        List<ImageItem> items = new ArrayList<>();
        for (Uri u : uris) items.add(new ImageItem(u, MediaRepo.queryDisplayName(act, u), 0, null, false));
        final NaturalComparator nat = new NaturalComparator();
        Collections.sort(items, new Comparator<ImageItem>() {
            @Override public int compare(ImageItem a, ImageItem b) {
                return nat.compare(a.name, b.name);
            }
        });
        manualCounter++;
        Batch b = new Batch("manual:" + System.nanoTime(), Batch.KIND_MANUAL,
                "手動選取 #" + manualCounter + "（" + items.size() + " 張，依檔名自然排序）");
        b.items.addAll(items);
        b.selected = true;
        batches.add(0, b);
        renderBatches();
    }

    private void renderBatches() {
        batchList.removeAllViews();
        int order = 0;
        for (int i = 0; i < batches.size(); i++) {
            final Batch b = batches.get(i);
            if (b.selected) order++;
            final int index = i;
            LinearLayout row = Ui.row(act);
            row.setPadding(0, dp(4), 0, dp(4));
            row.setBackgroundColor(b.selected ? Ui.GREEN_SOFT : Color.WHITE);
            final CheckBox cb = new CheckBox(act);
            cb.setChecked(b.selected);
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton v, boolean on) {
                    b.selected = on;
                    renderBatches();
                }
            });
            row.addView(cb);
            ImageView th = new ImageView(act);
            th.setScaleType(ImageView.ScaleType.CENTER_CROP);
            th.setBackgroundColor(Ui.LINE);
            row.addView(th, new LinearLayout.LayoutParams(dp(44), dp(60)));
            if (!b.items.isEmpty()) MediaRepo.loadThumb(act, th, b.items.get(0).uri, dp(64));
            TextView t = Ui.text(act, (b.selected ? "第 " + order + " 順位　" : "") + b.title, 13,
                    b.selected ? Ui.GREEN_DARK : Ui.INK, b.selected);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cb.setChecked(!cb.isChecked());
                }
            });
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
            tp.setMargins(dp(8), 0, dp(4), 0);
            row.addView(t, tp);
            Button up = Ui.smallButton(act, "▲", Ui.SLATE);
            up.setEnabled(index > 0);
            up.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    move(index, -1);
                }
            });
            Button down = Ui.smallButton(act, "▼", Ui.SLATE);
            down.setEnabled(index < batches.size() - 1);
            down.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    move(index, 1);
                }
            });
            Button view = Ui.smallButton(act, "檢視", Ui.GREEN);
            view.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showBatch(b);
                }
            });
            row.addView(up, new LinearLayout.LayoutParams(dp(40), dp(42)));
            row.addView(down, new LinearLayout.LayoutParams(dp(40), dp(42)));
            row.addView(view, new LinearLayout.LayoutParams(dp(54), dp(42)));
            batchList.addView(row, Ui.margins(act, -1, -2, 0, 0, 0, 2));
        }
        selectionChanged();
    }

    private void move(int index, int delta) {
        int j = index + delta;
        if (j < 0 || j >= batches.size()) return;
        Collections.swap(batches, index, j);
        renderBatches();
    }

    private void showBatch(final Batch b) {
        final AlertDialog[] holder = new AlertDialog[1];
        GridView grid = imageGrid(b.items, new ItemPicked() {
            @Override public void picked(ImageItem it) {
                setCover(it);
                if (holder[0] != null) holder[0].dismiss();
            }
        });
        holder[0] = new AlertDialog.Builder(act)
                .setTitle(b.title)
                .setMessage("點選任一張圖片即可設為 PDF 封面。")
                .setView(grid)
                .setNegativeButton("關閉", null)
                .show();
    }

    interface ItemPicked {
        void picked(ImageItem it);
    }

    private GridView imageGrid(final List<ImageItem> items, final ItemPicked cb) {
        GridView g = new GridView(act);
        g.setNumColumns(3);
        g.setVerticalSpacing(dp(6));
        g.setHorizontalSpacing(dp(6));
        g.setPadding(dp(12), dp(8), dp(12), dp(8));
        final int cell = dp(96);
        g.setAdapter(new BaseAdapter() {
            @Override public int getCount() {
                return items.size();
            }

            @Override public Object getItem(int p) {
                return items.get(p);
            }

            @Override public long getItemId(int p) {
                return p;
            }

            @Override public View getView(int p, View convert, ViewGroup parent) {
                LinearLayout cellView;
                ImageView iv;
                TextView label;
                if (convert instanceof LinearLayout) {
                    cellView = (LinearLayout) convert;
                    iv = (ImageView) cellView.getChildAt(0);
                    label = (TextView) cellView.getChildAt(1);
                } else {
                    cellView = new LinearLayout(act);
                    cellView.setOrientation(LinearLayout.VERTICAL);
                    cellView.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
                    iv = new ImageView(act);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(Ui.LINE);
                    cellView.addView(iv, new LinearLayout.LayoutParams(-1, (int) (cell * 1.35f)));
                    label = Ui.text(act, "", 11, Ui.MUTED, false);
                    label.setSingleLine(true);
                    cellView.addView(label);
                }
                ImageItem it = items.get(p);
                label.setText((p + 1) + ". " + it.name);
                MediaRepo.loadThumb(act, iv, it.uri, cell);
                return cellView;
            }
        });
        g.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                cb.picked(items.get(position));
            }
        });
        g.setLayoutParams(new ViewGroup.LayoutParams(-1, dp(420)));
        return g;
    }

    // ================================================================ 封面

    private void chooseCoverFromBatches() {
        List<ImageItem> pool = new ArrayList<>();
        for (Batch b : batches) if (b.selected) pool.addAll(b.items);
        if (pool.isEmpty()) {
            for (Batch b : batches) {
                pool.addAll(b.items);
                if (pool.size() > 300) break;
            }
        }
        if (pool.isEmpty()) {
            Toast.makeText(act, "尚無可選的圖片，請先偵測或選取截圖，或使用「從檔案選擇」。", Toast.LENGTH_LONG).show();
            return;
        }
        final AlertDialog[] holder = new AlertDialog[1];
        GridView grid = imageGrid(pool, new ItemPicked() {
            @Override public void picked(ImageItem it) {
                setCover(it);
                if (holder[0] != null) holder[0].dismiss();
            }
        });
        holder[0] = new AlertDialog.Builder(act)
                .setTitle("選擇 PDF 封面")
                .setView(grid)
                .setNegativeButton("取消", null)
                .show();
    }

    private void setCover(ImageItem it) {
        cover = it;
        if (!useCover.isChecked()) useCover.setChecked(true);
        refreshCover();
        selectionChanged();
    }

    private void refreshCover() {
        if (cover != null) {
            coverName.setText((useCover.isChecked() ? "封面：" : "（未啟用）封面：") + cover.name);
            coverName.setTextColor(useCover.isChecked() ? Ui.INK : Ui.MUTED);
            MediaRepo.loadThumb(act, coverThumb, cover.uri, dp(96));
        } else {
            coverName.setText("尚未選擇封面");
            coverThumb.setImageDrawable(null);
        }
    }

    // ================================================================ 頁面組成

    private List<ImageItem> bodyItems() {
        List<ImageItem> body = new ArrayList<>();
        Set<Uri> seen = new HashSet<>();
        for (Batch b : batches) {
            if (!b.selected) continue;
            for (ImageItem it : b.items) if (seen.add(it.uri)) body.add(it);
        }
        if (reverseOrder.isChecked()) Collections.reverse(body);
        if (useCover.isChecked() && cover != null && coverNoDup.isChecked()) body.remove(cover);
        return body;
    }

    private List<PdfMaker.Page> pages() {
        List<PdfMaker.Page> p = new ArrayList<>();
        if (useCover.isChecked() && cover != null) p.add(new PdfMaker.Page(cover, cropCover == null || cropCover.isChecked()));
        for (ImageItem it : bodyItems()) p.add(new PdfMaker.Page(it, true));
        return p;
    }

    private void selectionChanged() {
        int nb = 0;
        for (Batch b : batches) if (b.selected) nb++;
        List<ImageItem> body = bodyItems();
        boolean hasCover = useCover.isChecked() && cover != null;
        int total = body.size() + (hasCover ? 1 : 0);
        if (total == 0) {
            selectionSummary.setText(nb == 0 ? "尚未勾選批次" : "勾選的批次中沒有圖片");
        } else {
            selectionSummary.setText("已勾選 " + nb + " 批，PDF 共 " + total + " 頁" + (hasCover ? "（含封面）" : ""));
        }
        if (!working) createButton.setEnabled(total > 0);
        if (cropView != null) {
            List<PdfMaker.Page> pg = pages();
            int pos = -1;
            if (previewUri != null) {
                for (int i = 0; i < pg.size(); i++) if (pg.get(i).item.uri.equals(previewUri)) pos = i;
            }
            if (pg.isEmpty()) {
                previewUri = null;
                cropView.setVisibility(View.GONE);
                cropSummary.setText("尚未載入預覽圖片");
                updatePreviewNav(0, 0);
            } else if (pos < 0) {
                showPreviewAt(0);
            } else {
                previewPos = pos;
                updatePreviewNav(pos, pg.size());
            }
        }
    }

    /** 框選預覽切換到 PDF 第 pos 頁（含封面）。 */
    private void showPreviewAt(int pos) {
        List<PdfMaker.Page> pg = pages();
        if (pg.isEmpty()) return;
        pos = Math.max(0, Math.min(pg.size() - 1, pos));
        previewPos = pos;
        updatePreviewNav(pos, pg.size());
        Uri u = pg.get(pos).item.uri;
        if (!u.equals(previewUri)) {
            previewUri = u;
            loadPreview(u);
        }
    }

    private void updatePreviewNav(int pos, int total) {
        if (previewPosLabel == null) return;
        prevShot.setEnabled(total > 0 && pos > 0);
        nextShot.setEnabled(total > 0 && pos < total - 1);
        if (total == 0) {
            previewPosLabel.setText("");
            return;
        }
        PdfMaker.Page p = pages().get(pos);
        boolean isCover = pos == 0 && useCover.isChecked() && cover != null;
        previewPosLabel.setText("第 " + (pos + 1) + " / " + total + " 頁" + (isCover ? "（封面）" : "") + "　" + p.item.name);
    }

    private void loadPreview(final Uri uri) {
        cropSummary.setText("正在載入預覽…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final Bitmap b = MediaRepo.decodeBitmap(act, uri, 1600);
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!uri.equals(previewUri)) return;
                            cropView.setBitmap(b);
                            cropView.setVisibility(View.VISIBLE);
                            cropView.setCrop(crop);
                            updateCropSummary();
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            cropSummary.setText("無法載入這張圖片：" + Ui.friendly(e));
                        }
                    });
                }
            }
        }, "preview-loader").start();
    }

    private void updateCropSummary() {
        if (cropSummary == null) return;
        cropSummary.setText("保留範圍：左 " + Math.round(crop.left * 100) + "%、上 " + Math.round(crop.top * 100)
                + "%、右 " + Math.round(crop.right * 100) + "%、下 " + Math.round(crop.bottom * 100) + "%");
    }

    // ================================================================ 建立 PDF

    private void requestOutput() {
        if (working || pages().isEmpty()) return;
        prefs.edit().putBoolean(prefKey + ".fit", fitToImage.isChecked()).apply();
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        i.putExtra(Intent.EXTRA_TITLE, (screenshotMode ? "EPUB整合_" : "網頁長截圖_") + stamp + ".pdf");
        host.startForResult(i, reqCreate);
    }

    private void startBuild(final Uri out) {
        final List<PdfMaker.Page> pages = pages();
        if (pages.isEmpty()) return;
        final RectF c = screenshotMode ? new RectF(crop) : null;
        final boolean fit = fitToImage.isChecked();
        working = true;
        cancel.set(false);
        createButton.setEnabled(false);
        cancelButton.setEnabled(true);
        shareButton.setEnabled(false);
        deleteButton.setEnabled(false);
        progress.setProgress(0);
        statusText.setText("準備建立 PDF…");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    PdfMaker.build(act, pages, c, fit, out, cancel, new PdfMaker.Progress() {
                        @Override public void onPage(final int done, final int total) {
                            act.runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    progress.setProgress(done * 95 / total);
                                    statusText.setText("正在處理第 " + done + " / " + total + " 頁");
                                }
                            });
                        }

                        @Override public void onWriting() {
                            act.runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    statusText.setText("正在寫入 PDF，請稍候…");
                                }
                            });
                        }
                    });
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            buildDone(out, pages);
                        }
                    });
                } catch (final Throwable e) {
                    try {
                        android.provider.DocumentsContract.deleteDocument(act.getContentResolver(), out);
                    } catch (Exception ignored) {
                    }
                    act.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            working = false;
                            cancelButton.setEnabled(false);
                            progress.setProgress(0);
                            selectionChanged();
                            if (e instanceof PdfMaker.CancelledException) {
                                statusText.setText("已停止，未保留不完整的 PDF。");
                            } else if (e instanceof OutOfMemoryError) {
                                fail("手機記憶體不足", "請減少一次合併的圖片數量，或先降低截圖解析度後再試。");
                            } else {
                                fail("PDF 建立失敗", Ui.friendly(e));
                            }
                        }
                    });
                }
            }
        }, "pdf-builder").start();
    }

    private void fail(String title, String msg) {
        statusText.setText(title + "：" + msg);
        new AlertDialog.Builder(act).setTitle(title).setMessage(msg).setPositiveButton("確定", null).show();
    }

    private void buildDone(Uri out, List<PdfMaker.Page> pages) {
        working = false;
        lastOutput = out;
        lastPageCount = pages.size();
        lastMerged.clear();
        Set<Uri> batchUris = new HashSet<>();
        for (Batch b : batches) for (ImageItem it : b.items) batchUris.add(it.uri);
        for (PdfMaker.Page p : pages) {
            // 只刪除來自批次的圖片；另外從檔案挑的封面不刪
            if (batchUris.contains(p.item.uri) && !lastMerged.contains(p.item)) lastMerged.add(p.item);
        }
        progress.setProgress(100);
        cancelButton.setEnabled(false);
        shareButton.setEnabled(true);
        deleteButton.setEnabled(!lastMerged.isEmpty());
        selectionChanged();
        String msg = "PDF 建立完成，共 " + lastPageCount + " 頁。";
        statusText.setText(msg);
        AlertDialog.Builder d = new AlertDialog.Builder(act)
                .setTitle("建立完成")
                .setMessage(msg + (lastMerged.isEmpty() ? "" :
                        "\n\n請先確認 PDF 內容無誤。確認後可選擇立即刪除這次已合併的 " + lastMerged.size() + " 張截圖（刪除前會再詢問一次）。"))
                .setPositiveButton("分享 PDF", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) {
                        share();
                    }
                })
                .setNegativeButton("完成", null);
        if (!lastMerged.isEmpty()) {
            d.setNeutralButton("刪除已合併截圖…", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface di, int w) {
                    confirmDelete();
                }
            });
        }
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

    // ================================================================ 刪除

    private void confirmDelete() {
        if (lastMerged.isEmpty()) return;
        int fromBatches = 0;
        Set<Uri> merged = new HashSet<>();
        for (ImageItem it : lastMerged) merged.add(it.uri);
        for (Batch b : batches) {
            for (ImageItem it : b.items) {
                if (merged.contains(it.uri)) {
                    fromBatches++;
                    break;
                }
            }
        }
        new AlertDialog.Builder(act)
                .setTitle("刪除已合併的截圖？")
                .setMessage("將刪除這次合併進 PDF 的 " + lastMerged.size() + " 張圖片（來自 " + fromBatches
                        + " 個批次）。\n\n已建立的 PDF 不受影響。刪除後無法復原，請確認 PDF 內容無誤。")
                .setPositiveButton("確認刪除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface di, int w) {
                        doDelete();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doDelete() {
        boolean needsLegacy = false;
        if (Build.VERSION.SDK_INT < 30) {
            for (ImageItem it : lastMerged) if (it.fromMediaStore) needsLegacy = true;
        }
        Runnable run = new Runnable() {
            @Override public void run() {
                MediaRepo.DeleteResult r = MediaRepo.delete(act, new ArrayList<>(lastMerged));
                if (r.pending != null) {
                    pendingDeleteCount = r.pendingCount;
                    statusText.setText("請在系統視窗中允許刪除…");
                    host.startSenderForResult(r.pending, reqDelete);
                    if (r.deleted + r.failed > 0) {
                        Toast.makeText(act, "另有 " + r.deleted + " 張已刪除" + (r.failed > 0 ? "、" + r.failed + " 張無法刪除" : ""), Toast.LENGTH_LONG).show();
                    }
                } else {
                    afterDelete(r.deleted, r.failed);
                }
            }
        };
        if (needsLegacy) host.ensureLegacyWrite(run);
        else run.run();
    }

    private void afterDelete(int deleted, int failed) {
        String msg = "已刪除 " + deleted + " 張截圖" + (failed > 0 ? "，" + failed + " 張無法刪除（檔案來源不允許刪除）" : "") + "。";
        statusText.setText(msg);
        Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
        lastMerged.clear();
        deleteButton.setEnabled(false);
        // 移除已不存在的手動批次與封面，再重新偵測
        if (cover != null && deleted > 0) {
            cover = null;
            useCover.setChecked(false);
            refreshCover();
        }
        List<Batch> keep = new ArrayList<>();
        for (Batch b : batches) if (b.kind == Batch.KIND_MANUAL) keep.add(b);
        batches.retainAll(keep);
        for (Batch b : keep) b.selected = false;
        previewUri = null;
        renderBatches();
        rescan(null);
    }

    // ================================================================ 結果

    boolean onActivityResult(int req, int res, Intent data) {
        if (req == reqPick) {
            if (res == Activity.RESULT_OK && data != null) receivePicked(data);
            return true;
        }
        if (req == reqCreate) {
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) startBuild(data.getData());
            return true;
        }
        if (req == reqCover) {
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri u = data.getData();
                setCover(new ImageItem(u, MediaRepo.queryDisplayName(act, u), 0, null, false));
            }
            return true;
        }
        if (req == reqDelete) {
            if (res == Activity.RESULT_OK) {
                afterDelete(pendingDeleteCount, 0);
            } else {
                statusText.setText("已取消刪除，截圖都保留著。");
            }
            return true;
        }
        return false;
    }
}
