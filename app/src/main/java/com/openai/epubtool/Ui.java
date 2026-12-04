package com.openai.epubtool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 介面元件小工具（沿用 v1.0 的配色與樣式）。 */
final class Ui {
    static final int GREEN = Color.rgb(22, 101, 52);
    static final int GREEN_DARK = Color.rgb(15, 56, 38);
    static final int GREEN_TITLE = Color.rgb(20, 70, 48);
    static final int GREEN_SOFT = Color.rgb(236, 253, 245);
    static final int INK = Color.rgb(24, 38, 55);
    static final int MUTED = Color.rgb(88, 104, 123);
    static final int SLATE = Color.rgb(71, 85, 105);
    static final int RED = Color.rgb(185, 28, 28);
    static final int BLUE = Color.rgb(37, 99, 235);
    static final int PAGE_BG = Color.rgb(248, 250, 252);
    static final int LINE = Color.rgb(226, 232, 240);

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, String s, int sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0f, 1.15f);
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        return t;
    }

    static Button button(Context c, String s, int color) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15f);
        b.setAllCaps(false);
        b.setBackgroundTintList(ColorStateList.valueOf(color));
        return b;
    }

    static Button smallButton(Context c, String s, int color) {
        Button b = button(c, s, color);
        b.setTextSize(13f);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 6), 0, dp(c, 6), 0);
        return b;
    }

    static LinearLayout card(Context c, int bg) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        l.setBackgroundColor(bg);
        l.setElevation(dp(c, 2));
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static TextView stepTitle(Context c, String n, String s) {
        TextView t = text(c, n + "　" + s, 18, GREEN_TITLE, true);
        t.setPadding(0, 0, 0, dp(c, 10));
        return t;
    }

    static LinearLayout.LayoutParams margins(Context c, int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    static LinearLayout.LayoutParams weight(Context c, int hDp, int leftMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, hDp <= 0 ? LinearLayout.LayoutParams.WRAP_CONTENT : dp(c, hDp), 1f);
        p.setMargins(dp(c, leftMarginDp), 0, 0, 0);
        return p;
    }

    static String friendly(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }
}
