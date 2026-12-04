package com.openai.epubtool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 網頁整頁縮圖＋分段線編輯器。
 * 上下滑動可瀏覽整頁；按住紅色分段線（或右側把手）上下拖曳即可調整每張截圖的分界位置與長度。
 * 分段線座標以「網頁實際像素」表示。
 */
final class SegmentEditorView extends View {
    interface Listener {
        void onCutsChanged(List<Integer> cuts, int selected);
    }

    static final int MIN_SEGMENT = 80;
    static final int MAX_SEGMENT = 8000;

    private Bitmap overview;
    /** overview 像素 / 網頁像素 */
    private float overviewScale = 1f;
    private int pageHeight;
    private final List<Integer> cuts = new ArrayList<>();
    private int selected = -1;
    private Listener listener;

    private float scrollPos;
    private final OverScroller scroller;
    private VelocityTracker velocity;
    private int dragIndex = -1;
    private float lastY;
    private boolean panning;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lineSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleText = new Paint(Paint.ANTI_ALIAS_FLAG);

    SegmentEditorView(Context c) {
        super(c);
        setBackgroundColor(Color.rgb(20, 28, 42));
        scroller = new OverScroller(c);
        line.setColor(Color.rgb(255, 64, 96));
        line.setStrokeWidth(Ui.dp(c, 2));
        lineSel.setColor(Color.rgb(37, 99, 235));
        lineSel.setStrokeWidth(Ui.dp(c, 3.5f));
        shade.setColor(Color.argb(150, 0, 0, 0));
        labelBg.setColor(Color.argb(200, 15, 23, 42));
        labelText.setColor(Color.WHITE);
        labelText.setTextSize(Ui.dp(c, 12));
        handleText.setColor(Color.WHITE);
        handleText.setTextSize(Ui.dp(c, 14));
        handleText.setTextAlign(Paint.Align.CENTER);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setData(Bitmap overview, float overviewScale, int pageHeight, List<Integer> cuts) {
        this.overview = overview;
        this.overviewScale = overviewScale;
        this.pageHeight = pageHeight;
        this.cuts.clear();
        this.cuts.addAll(cuts);
        this.selected = cuts.size() > 1 ? 1 : 0;
        this.scrollPos = 0;
        invalidate();
        notifyChanged();
    }

    boolean hasData() {
        return overview != null && cuts.size() >= 2;
    }

    List<Integer> getCuts() {
        return new ArrayList<>(cuts);
    }

    int getPageHeight() {
        return pageHeight;
    }

    void setCuts(List<Integer> c) {
        cuts.clear();
        cuts.addAll(c);
        Collections.sort(cuts);
        if (selected >= cuts.size()) selected = cuts.size() - 1;
        invalidate();
        notifyChanged();
    }

    /** 選取的分段線往上（負）或往下（正）移動 delta 網頁像素。 */
    void nudge(int delta) {
        if (selected < 0 || selected >= cuts.size()) return;
        moveCut(selected, cuts.get(selected) + delta);
        ensureVisible(selected);
    }

    /** 在目前畫面中央新增一條分段線。 */
    void addCutAtCenter() {
        if (!hasData()) return;
        int y = Math.round((scrollPos + getHeight() / 2f) / pxPerPage());
        y = Math.max(1, Math.min(pageHeight - 1, y));
        for (int c : cuts) if (Math.abs(c - y) < MIN_SEGMENT) {
            y += MIN_SEGMENT;
        }
        if (y >= cuts.get(cuts.size() - 1) || y <= cuts.get(0)) return;
        cuts.add(y);
        Collections.sort(cuts);
        selected = cuts.indexOf(y);
        invalidate();
        notifyChanged();
    }

    /** 刪除選取的分段線（頭尾兩條不能刪，會合併相鄰兩段）。 */
    boolean removeSelected() {
        if (selected <= 0 || selected >= cuts.size() - 1) return false;
        cuts.remove(selected);
        selected = Math.min(selected, cuts.size() - 1);
        invalidate();
        notifyChanged();
        return true;
    }

    int getSelected() {
        return selected;
    }

    void select(int idx) {
        if (cuts.isEmpty()) return;
        selected = Math.max(0, Math.min(cuts.size() - 1, idx));
        ensureVisible(selected);
        invalidate();
        notifyChanged();
    }

    void selectNext(int dir) {
        if (cuts.isEmpty()) return;
        selected = Math.max(0, Math.min(cuts.size() - 1, selected + dir));
        ensureVisible(selected);
        invalidate();
        notifyChanged();
    }

    private void ensureVisible(int idx) {
        float y = cuts.get(idx) * pxPerPage();
        if (y < scrollPos + getHeight() * 0.15f || y > scrollPos + getHeight() * 0.85f) {
            scrollPos = clampScroll(y - getHeight() / 2f);
        }
        invalidate();
    }

    private void notifyChanged() {
        if (listener != null) listener.onCutsChanged(getCuts(), selected);
    }

    /** 畫面像素 / 網頁像素 */
    private float pxPerPage() {
        if (overview == null || getWidth() == 0) return 1f;
        return overviewScale * (getWidth() / (float) overview.getWidth());
    }

    private float contentHeight() {
        return pageHeight * pxPerPage();
    }

    private float clampScroll(float s) {
        return Math.max(0, Math.min(Math.max(0, contentHeight() - getHeight()), s));
    }

    private void moveCut(int i, int y) {
        int lo = i == 0 ? 0 : cuts.get(i - 1) + MIN_SEGMENT;
        int hi = i == cuts.size() - 1 ? pageHeight : cuts.get(i + 1) - MIN_SEGMENT;
        if (i > 0) lo = Math.max(lo, cuts.get(i - 1) + MIN_SEGMENT);
        if (i > 0) hi = Math.min(hi, cuts.get(i - 1) + MAX_SEGMENT);
        if (i < cuts.size() - 1) lo = Math.max(lo, cuts.get(i + 1) - MAX_SEGMENT);
        if (lo > hi) return;
        cuts.set(i, Math.max(lo, Math.min(hi, y)));
        invalidate();
        notifyChanged();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (overview == null) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.LTGRAY);
            p.setTextSize(Ui.dp(getContext(), 14));
            p.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("請先在「① 瀏覽與截圖」執行自動分段截圖（試作）", getWidth() / 2f, getHeight() / 2f, p);
            return;
        }
        float k = pxPerPage();
        float d = getWidth() / (float) overview.getWidth();
        canvas.save();
        canvas.translate(0, -scrollPos);
        canvas.scale(d, d);
        canvas.drawBitmap(overview, 0, 0, bmpPaint);
        canvas.restore();

        float w = getWidth();
        if (!cuts.isEmpty()) {
            float top = cuts.get(0) * k - scrollPos;
            float bottom = cuts.get(cuts.size() - 1) * k - scrollPos;
            if (top > 0) canvas.drawRect(0, 0, w, top, shade);
            if (bottom < getHeight()) canvas.drawRect(0, bottom, w, getHeight(), shade);
        }
        float dp = Ui.dp(getContext(), 1);
        for (int i = 0; i < cuts.size() - 1; i++) {
            float y = cuts.get(i) * k - scrollPos;
            String label = "第 " + (i + 1) + " 張 · 高 " + (cuts.get(i + 1) - cuts.get(i)) + " px";
            float tw = labelText.measureText(label);
            RectF r = new RectF(8 * dp, y + 6 * dp, 8 * dp + tw + 16 * dp, y + 28 * dp);
            canvas.drawRoundRect(r, 6 * dp, 6 * dp, labelBg);
            canvas.drawText(label, r.left + 8 * dp, r.bottom - 7 * dp, labelText);
        }
        for (int i = 0; i < cuts.size(); i++) {
            float y = cuts.get(i) * k - scrollPos;
            Paint p = i == selected ? lineSel : line;
            canvas.drawLine(0, y, w, y, p);
            // 右側把手
            RectF h = new RectF(w - 46 * dp, y - 14 * dp, w - 6 * dp, y + 14 * dp);
            Paint hb = new Paint(Paint.ANTI_ALIAS_FLAG);
            hb.setColor(p.getColor());
            canvas.drawRoundRect(h, 8 * dp, 8 * dp, hb);
            canvas.drawText("↕", h.centerX(), h.centerY() + 5 * dp, handleText);
        }
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollPos = clampScroll(scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (overview == null) return false;
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        float y = e.getY();
        float k = pxPerPage();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                scroller.forceFinished(true);
                dragIndex = -1;
                float tol = Ui.dp(getContext(), 22);
                float best = Float.MAX_VALUE;
                for (int i = 0; i < cuts.size(); i++) {
                    float cy = cuts.get(i) * k - scrollPos;
                    float dist = Math.abs(cy - y);
                    boolean onHandle = e.getX() > getWidth() - Ui.dp(getContext(), 60);
                    if ((dist < tol || (onHandle && dist < tol * 1.6f)) && dist < best) {
                        best = dist;
                        dragIndex = i;
                    }
                }
                if (dragIndex >= 0) {
                    selected = dragIndex;
                    notifyChanged();
                    invalidate();
                }
                panning = dragIndex < 0;
                lastY = y;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float dy = y - lastY;
                lastY = y;
                if (dragIndex >= 0) {
                    // 拖到邊緣時自動捲動
                    float edge = Ui.dp(getContext(), 48);
                    if (y < edge) scrollPos = clampScroll(scrollPos - Ui.dp(getContext(), 8));
                    else if (y > getHeight() - edge) scrollPos = clampScroll(scrollPos + Ui.dp(getContext(), 8));
                    moveCut(dragIndex, Math.round((y + scrollPos) / k));
                } else if (panning) {
                    scrollPos = clampScroll(scrollPos - dy);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (panning && dragIndex < 0) {
                    velocity.computeCurrentVelocity(1000);
                    float vy = velocity.getYVelocity();
                    if (Math.abs(vy) > Ui.dp(getContext(), 50)) {
                        scroller.fling(0, Math.round(scrollPos), 0, Math.round(-vy), 0, 0, 0,
                                Math.round(Math.max(0, contentHeight() - getHeight())));
                        postInvalidateOnAnimation();
                    }
                }
                dragIndex = -1;
                panning = false;
                velocity.recycle();
                velocity = null;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            }
        }
        return false;
    }
}
