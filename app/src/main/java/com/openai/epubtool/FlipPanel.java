package com.openai.epubtool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

/** 「epub翻拍 to pdf」分頁上方的自動翻拍設定卡片。 */
final class FlipPanel {
    private final Activity act;
    private final SharedPreferences prefs;
    private LinearLayout card;
    private EditText pagesInput, intervalInput, prefixInput;
    private RadioGroup modes, scope;
    private CheckBox stopOnSame;
    private TextView state;
    private Button startButton;

    private static final String[] MODE_LABELS = {
            "點畫面右側翻頁（橫書、往右翻）",
            "點畫面左側翻頁（直書、往左翻）",
            "由右往左滑（橫書）",
            "由左往右滑（直書）"
    };

    FlipPanel(Activity act) {
        this.act = act;
        this.prefs = act.getSharedPreferences("epubtool", Context.MODE_PRIVATE);
        build();
    }

    View getView() {
        return card;
    }

    private int dp(float v) {
        return Ui.dp(act, v);
    }

    private void build() {
        card = Ui.card(act, Color.WHITE);
        card.addView(Ui.stepTitle(act, "1", "EPUB 自動翻拍（左右翻頁＋截圖）"));
        card.addView(Ui.text(act, "按「開始自動翻拍」後切到閱讀器並翻到起始頁，按浮動控制列的 ▶ 開始。工具會自動「截圖 → 翻頁」直到設定頁數或最後一頁，每次存成一個批次，再於下方勾選合併成 PDF。需要 Android 11 以上，並在無障礙設定中開啟本工具的服務。", 13, Ui.MUTED, false));

        LinearLayout r = Ui.row(act);
        r.addView(Ui.text(act, "頁數", 14, Ui.INK, false));
        pagesInput = number(prefs.getInt("flip.pages", 0));
        pagesInput.setHint("0");
        r.addView(pagesInput, new LinearLayout.LayoutParams(dp(72), -2));
        r.addView(Ui.text(act, "（0＝到最後一頁）", 12, Ui.MUTED, false));
        card.addView(r, Ui.margins(act, -1, -2, 0, 8, 0, 0));

        LinearLayout r2 = Ui.row(act);
        r2.addView(Ui.text(act, "截完圖到下一次截圖等待", 14, Ui.INK, false));
        intervalInput = new EditText(act);
        intervalInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        intervalInput.setGravity(Gravity.CENTER);
        intervalInput.setText(prefs.getString("flip.interval", "1.5"));
        intervalInput.setSelectAllOnFocus(true);
        r2.addView(intervalInput, new LinearLayout.LayoutParams(dp(72), -2));
        r2.addView(Ui.text(act, "秒", 14, Ui.INK, false));
        card.addView(r2);
        card.addView(Ui.text(act, "截完圖會立刻翻頁，等設定的秒數後再截下一張（最少 0.6 秒）。翻頁動畫慢或圖片載入慢就調大。", 12, Ui.MUTED, false));

        card.addView(Ui.text(act, "截圖範圍", 14, Ui.INK, true), Ui.margins(act, -1, -2, 0, 6, 0, 0));
        scope = new RadioGroup(act);
        RadioButton sApp = new RadioButton(act);
        sApp.setId(2001);
        sApp.setText("單一應用程式畫面（只截閱讀器視窗，不含狀態列、導覽列；分割畫面時只截閱讀器）");
        RadioButton sScreen = new RadioButton(act);
        sScreen.setId(2000);
        sScreen.setText("整個螢幕畫面");
        scope.addView(sApp);
        scope.addView(sScreen);
        scope.check(prefs.getBoolean("flip.appOnly", true) ? 2001 : 2000);
        card.addView(scope);

        card.addView(Ui.text(act, "翻頁方式", 14, Ui.INK, true), Ui.margins(act, -1, -2, 0, 6, 0, 0));
        modes = new RadioGroup(act);
        int saved = prefs.getInt("flip.mode", 0);
        for (int i = 0; i < MODE_LABELS.length; i++) {
            RadioButton rb = new RadioButton(act);
            rb.setId(1000 + i);
            rb.setText(MODE_LABELS[i]);
            modes.addView(rb);
        }
        modes.check(1000 + Math.max(0, Math.min(MODE_LABELS.length - 1, saved)));
        card.addView(modes);

        stopOnSame = new CheckBox(act);
        stopOnSame.setText("翻頁後畫面沒變化時自動停止（判定為最後一頁）");
        stopOnSame.setChecked(prefs.getBoolean("flip.stopOnSame", true));
        card.addView(stopOnSame);

        LinearLayout pr = Ui.row(act);
        pr.addView(Ui.text(act, "截圖檔名開頭", 14, Ui.INK, false));
        prefixInput = new EditText(act);
        prefixInput.setSingleLine(true);
        prefixInput.setText(prefs.getString("flip.prefix", "epub"));
        prefixInput.setSelectAllOnFocus(true);
        pr.addView(prefixInput, new LinearLayout.LayoutParams(dp(110), -2));
        pr.addView(Ui.text(act, "_時間戳_序號.jpg", 13, Ui.MUTED, false));
        card.addView(pr);

        state = Ui.text(act, "", 13, Ui.INK, true);
        card.addView(state, Ui.margins(act, -1, -2, 0, 4, 0, 4));
        startButton = Ui.button(act, "開始自動翻拍", Ui.GREEN);
        startButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                start();
            }
        });
        card.addView(startButton, Ui.margins(act, -1, dp(50), 0, 4, 0, 0));
        refreshState();
    }

    private EditText number(int v) {
        EditText e = new EditText(act);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setGravity(Gravity.CENTER);
        e.setSelectAllOnFocus(true);
        e.setText(String.valueOf(v));
        return e;
    }

    void refreshState() {
        if (!FlipService.supported()) {
            state.setText("此手機為 Android 10 以下，系統不允許自動截取其他 App 畫面；請手動截圖後在下方合併。");
            state.setTextColor(Ui.RED);
            startButton.setEnabled(false);
        } else if (FlipService.instance == null) {
            state.setText("自動翻拍服務：尚未開啟（按下方按鈕前往設定）");
            state.setTextColor(Ui.RED);
            startButton.setText("開啟自動翻拍服務");
        } else {
            state.setText("自動翻拍服務：已開啟");
            state.setTextColor(Ui.GREEN);
            startButton.setText("開始自動翻拍");
        }
    }

    private void start() {
        if (!FlipService.supported()) return;
        FlipService svc = FlipService.instance;
        if (svc == null) {
            new AlertDialog.Builder(act)
                    .setTitle("開啟自動翻拍服務")
                    .setMessage("自動翻頁與截取閱讀器畫面需要使用 Android 無障礙服務。\n\n"
                            + "1. 在接下來的畫面點「已下載的應用程式」→「EPUB 自動翻拍」→ 開啟。\n"
                            + "2. 若顯示「受限制的設定」無法開啟：到 設定 › 應用程式 › EPUB 整合工具，點右上角 ⋮ ›「允許受限制的設定」，再回來開啟。\n\n"
                            + "本服務只會截取螢幕畫面、讀取前景視窗的位置大小並送出翻頁手勢，不讀取文字內容，也不上傳任何資料。\n\n（若選「單一應用程式畫面」卻仍截到整個螢幕，請把服務關閉後重新開啟一次。）")
                    .setPositiveButton("前往設定", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                            } catch (Exception e) {
                                Toast.makeText(act, "無法開啟設定，請手動前往「設定 › 無障礙」。", Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        FlipService.Config c = new FlipService.Config();
        try {
            c.pages = Math.max(0, Integer.parseInt(pagesInput.getText().toString().trim()));
        } catch (Exception e) {
            c.pages = 0;
        }
        double sec = 1.5;
        try {
            sec = Double.parseDouble(intervalInput.getText().toString().trim());
        } catch (Exception ignored) {
        }
        c.intervalMs = Math.max(600, Math.round(sec * 1000));
        c.mode = modes.getCheckedRadioButtonId() - 1000;
        c.stopOnSame = stopOnSame.isChecked();
        c.appOnly = scope.getCheckedRadioButtonId() == 2001;
        c.prefix = MediaRepo.cleanPrefix(prefixInput.getText().toString(), "epub");
        prefixInput.setText(c.prefix);
        prefs.edit().putInt("flip.pages", c.pages).putString("flip.interval", String.valueOf(sec))
                .putInt("flip.mode", c.mode).putBoolean("flip.stopOnSame", c.stopOnSame)
                .putBoolean("flip.appOnly", c.appOnly).putString("flip.prefix", c.prefix).apply();
        svc.arm(c);
        Toast.makeText(act, "請開啟閱讀器並翻到起始頁，再按浮動控制列的 ▶ 開始", Toast.LENGTH_LONG).show();
        act.moveTaskToBack(true);
    }
}
