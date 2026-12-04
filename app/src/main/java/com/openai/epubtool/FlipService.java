package com.openai.epubtool;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * EPUB 自動翻拍：透過無障礙服務在其他閱讀器上「截圖 → 左右翻頁 → 截圖」循環。
 * 需要 Android 11（API 30）以上才能由無障礙服務截圖。
 * 本服務只截取螢幕畫面並送出翻頁手勢，不讀取任何視窗文字內容。
 */
public class FlipService extends AccessibilityService {
    static final int MODE_TAP_RIGHT = 0, MODE_TAP_LEFT = 1, MODE_SWIPE_TO_LEFT = 2, MODE_SWIPE_TO_RIGHT = 3;
    static final String EXTRA_FOLDER = "flipFolder";

    static final class Config {
        int pages;          // 0 = 直到偵測到最後一頁
        /** 截完一張到下一次截圖的等待時間 */
        long intervalMs;
        /** true：只截取目前前景應用程式的視窗（不含狀態列、導覽列、分割畫面的另一個 App） */
        boolean appOnly;
        /** 截圖檔名開頭（預設 epub） */
        String prefix = "epub";
        int mode;
        boolean stopOnSame;
    }

    static volatile FlipService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService saver;
    private WindowManager wm;
    private LinearLayout overlay;
    private WindowManager.LayoutParams lp;
    private TextView status;
    private Button startBtn, stopBtn, backBtn;

    private Config config;
    private boolean running;
    private String folder;
    private int count;
    private long lastHash;
    private int failures;
    private long lastCaptureAt;
    private Rect cropRect;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        saver = Executors.newSingleThreadExecutor();
        try {
            android.accessibilityservice.AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                setServiceInfo(info);
            }
        } catch (Exception ignored) {
        }
    }

    @Override public boolean onUnbind(Intent intent) {
        running = false;
        removeOverlay();
        instance = null;
        if (saver != null) saver.shutdown();
        return super.onUnbind(intent);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不需要處理任何事件
    }

    @Override public void onInterrupt() {
        running = false;
    }

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    boolean isRunning() {
        return running;
    }

    // ================================================================ 浮動控制列

    /** 顯示浮動控制列，等使用者翻到起始頁後按 ▶ 開始。 */
    void arm(Config c) {
        config = c;
        running = false;
        showOverlay();
        status.setText("請開啟閱讀器並翻到起始頁，再按 ▶ 開始");
        startBtn.setVisibility(View.VISIBLE);
        stopBtn.setVisibility(View.GONE);
        backBtn.setVisibility(View.GONE);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void showOverlay() {
        if (overlay != null) return;
        int pad = Ui.dp(this, 8);
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(235, 15, 23, 42));
        bg.setCornerRadius(Ui.dp(this, 14));
        overlay.setBackground(bg);

        TextView title = Ui.text(this, "☰ EPUB 自動翻拍（可拖曳）", 13, Color.WHITE, true);
        overlay.addView(title);
        status = Ui.text(this, "", 12, Color.rgb(203, 213, 225), false);
        status.setMaxWidth(Ui.dp(this, 260));
        overlay.addView(status);

        LinearLayout row = Ui.row(this);
        startBtn = Ui.smallButton(this, "▶ 開始", Ui.GREEN);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                start();
            }
        });
        stopBtn = Ui.smallButton(this, "■ 停止", Ui.RED);
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish("已手動停止");
            }
        });
        backBtn = Ui.smallButton(this, "回到 App 合併 PDF", Ui.BLUE);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                backToApp();
            }
        });
        Button close = Ui.smallButton(this, "✕", Ui.SLATE);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (running) finish("已手動停止");
                removeOverlay();
            }
        });
        row.addView(startBtn, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));
        row.addView(stopBtn, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));
        row.addView(backBtn, new LinearLayout.LayoutParams(-2, Ui.dp(this, 40)));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 40));
        cp.setMargins(Ui.dp(this, 4), 0, 0, 0);
        row.addView(close, cp);
        overlay.addView(row);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = Ui.dp(this, 12);
        lp.y = Ui.dp(this, 80);
        title.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy;
            int ox, oy;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX();
                        sy = e.getRawY();
                        ox = lp.x;
                        oy = lp.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = ox + Math.round(e.getRawX() - sx);
                        lp.y = oy + Math.round(e.getRawY() - sy);
                        if (overlay != null) wm.updateViewLayout(overlay, lp);
                        return true;
                }
                return false;
            }
        });
        wm.addView(overlay, lp);
    }

    private void removeOverlay() {
        if (overlay != null) {
            try {
                wm.removeView(overlay);
            } catch (Exception ignored) {
            }
            overlay = null;
        }
    }

    // ================================================================ 翻拍循環

    private void start() {
        if (running || config == null) return;
        running = true;
        folder = MediaRepo.newFlipFolderName();
        count = 0;
        lastHash = 0;
        failures = 0;
        startBtn.setVisibility(View.GONE);
        stopBtn.setVisibility(View.VISIBLE);
        backBtn.setVisibility(View.GONE);
        status.setText("準備開始…");
        main.postDelayed(new Runnable() {
            @Override public void run() {
                step();
            }
        }, 600);
    }

    private void step() {
        if (!running) return;
        if (config.pages > 0 && count >= config.pages) {
            finish("已完成設定的 " + config.pages + " 頁");
            return;
        }
        cropRect = config.appOnly ? appWindowBounds() : null;
        if (overlay != null) overlay.setVisibility(View.INVISIBLE);
        // 等控制列消失後再截圖，避免控制列出現在截圖中
        main.postDelayed(new Runnable() {
            @Override public void run() {
                capture();
            }
        }, 250);
    }

    private void capture() {
        if (!running) return;
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult result) {
                if (overlay != null) overlay.setVisibility(View.VISIBLE);
                HardwareBuffer hb = result.getHardwareBuffer();
                Bitmap sw;
                try {
                    Bitmap hw = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                    sw = hw == null ? null : hw.copy(Bitmap.Config.ARGB_8888, false);
                    if (hw != null) hw.recycle();
                } finally {
                    hb.close();
                }
                if (sw == null) {
                    onFailure(-1);
                    return;
                }
                lastCaptureAt = android.os.SystemClock.uptimeMillis();
                if (cropRect != null) {
                    Rect r = new Rect(cropRect);
                    if (r.intersect(0, 0, sw.getWidth(), sw.getHeight()) && r.width() > 10 && r.height() > 10
                            && (r.width() < sw.getWidth() || r.height() < sw.getHeight())) {
                        Bitmap c = Bitmap.createBitmap(sw, r.left, r.top, r.width(), r.height());
                        if (c != sw) sw.recycle();
                        sw = c;
                    }
                }
                handleShot(sw);
            }

            @Override public void onFailure(int errorCode) {
                if (overlay != null) overlay.setVisibility(View.VISIBLE);
                failures++;
                if (failures >= 3) {
                    finish("截圖失敗（錯誤碼 " + errorCode + "）");
                } else {
                    main.postDelayed(new Runnable() {
                        @Override public void run() {
                            step();
                        }
                    }, 600);
                }
            }
        });
    }

    private void handleShot(final Bitmap shot) {
        if (!running) {
            shot.recycle();
            return;
        }
        failures = 0;
        long h = contentHash(shot);
        if (config.stopOnSame && count > 0 && h == lastHash) {
            shot.recycle();
            finish("翻頁後畫面沒有變化，判定已到最後一頁");
            return;
        }
        lastHash = h;
        count++;
        final int n = count;
        final String f = folder;
        saver.execute(new Runnable() {
            @Override public void run() {
                try {
                    MediaRepo.saveWebImage(FlipService.this, shot, f, MediaRepo.captureFileName(config.prefix, f, n, "jpg"));
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            finish("儲存失敗：" + Ui.friendly(e));
                        }
                    });
                } finally {
                    shot.recycle();
                }
            }
        });
        status.setText("已翻拍 " + count + (config.pages > 0 ? " / " + config.pages : "") + " 頁");
        if (config.pages > 0 && count >= config.pages) {
            finish("已完成設定的 " + config.pages + " 頁");
            return;
        }
        // 截完圖立刻翻頁；下一次截圖時間＝這次截圖時間＋使用者設定的等待時間
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (running) flip();
            }
        }, 100);
        long next = lastCaptureAt + Math.max(600, config.intervalMs) - 250 - android.os.SystemClock.uptimeMillis();
        main.postDelayed(new Runnable() {
            @Override public void run() {
                step();
            }
        }, Math.max(150, next));
    }

    /** 目前前景應用程式視窗在螢幕上的範圍；找不到時回傳 null（改截整個螢幕）。 */
    private Rect appWindowBounds() {
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            AccessibilityWindowInfo best = null;
            long bestArea = -1;
            Rect r = new Rect();
            for (AccessibilityWindowInfo w : ws) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                w.getBoundsInScreen(r);
                long area = (long) r.width() * r.height();
                if (w.isActive() || w.isFocused()) {
                    best = w;
                    break;
                }
                if (area > bestArea) {
                    bestArea = area;
                    best = w;
                }
            }
            if (best == null) return null;
            Rect out = new Rect();
            best.getBoundsInScreen(out);
            return out.isEmpty() ? null : out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 中央區域（排除狀態列、導覽列）的簡易雜湊，用來判斷翻頁後畫面是否有變。 */
    private static long contentHash(Bitmap b) {
        int w = b.getWidth(), hgt = b.getHeight();
        int top = hgt / 12, bottom = hgt - hgt / 12;
        long h = 1125899906842597L;
        int stepX = Math.max(1, w / 48), stepY = Math.max(1, (bottom - top) / 96);
        for (int y = top; y < bottom; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int p = b.getPixel(x, y);
                // 忽略最低位元的細微差異
                h = 31 * h + (p & 0xF0F0F0);
            }
        }
        return h;
    }

    private void flip() {
        Rect bounds = ((WindowManager) getSystemService(WINDOW_SERVICE)).getCurrentWindowMetrics().getBounds();
        float w = bounds.width(), h = bounds.height();
        Path p = new Path();
        long duration;
        switch (config.mode) {
            case MODE_TAP_LEFT:
                p.moveTo(w * 0.08f, h * 0.5f);
                duration = 60;
                break;
            case MODE_SWIPE_TO_LEFT:
                p.moveTo(w * 0.85f, h * 0.5f);
                p.lineTo(w * 0.15f, h * 0.5f);
                duration = 280;
                break;
            case MODE_SWIPE_TO_RIGHT:
                p.moveTo(w * 0.15f, h * 0.5f);
                p.lineTo(w * 0.85f, h * 0.5f);
                duration = 280;
                break;
            case MODE_TAP_RIGHT:
            default:
                p.moveTo(w * 0.92f, h * 0.5f);
                duration = 60;
                break;
        }
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, duration))
                .build();
        dispatchGesture(g, null, null);
    }

    private void finish(String why) {
        boolean wasRunning = running;
        running = false;
        main.removeCallbacksAndMessages(null);
        if (overlay == null) return;
        overlay.setVisibility(View.VISIBLE);
        status.setText(why + "，共 " + count + " 頁。");
        startBtn.setVisibility(View.GONE);
        stopBtn.setVisibility(View.GONE);
        backBtn.setVisibility(wasRunning && count > 0 ? View.VISIBLE : View.GONE);
        if (!(wasRunning && count > 0)) {
            startBtn.setVisibility(View.VISIBLE);
        }
    }

    private void backToApp() {
        final String f = folder;
        // 等所有截圖寫入完成再回到 App
        saver.execute(new Runnable() {
            @Override public void run() {
                main.post(new Runnable() {
                    @Override public void run() {
                        removeOverlay();
                        Intent i = new Intent(FlipService.this, MainActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        i.putExtra(EXTRA_FOLDER, f);
                        startActivity(i);
                    }
                });
            }
        });
    }
}
