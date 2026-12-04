package com.openai.epubtool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** 在預覽圖上拖曳紅框，選出要保留的範圍（以 0~1 比例表示，套用到全部頁面）。 */
final class CropView extends View {
    interface Listener {
        void onCropChanged(RectF crop);
    }

    private static final int NONE = 0, MOVE = 1, L = 2, T = 4, R = 8, B = 16;

    private Bitmap bitmap;
    private final RectF crop = new RectF(0, 0, 1, 1);
    private final RectF imageRect = new RectF();
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shade = new Paint();
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Listener listener;
    private int mode = NONE;
    private float lastX, lastY;

    CropView(Context c) {
        super(c);
        setBackgroundColor(Color.rgb(20, 28, 42));
        shade.setColor(Color.argb(145, 0, 0, 0));
        border.setColor(Color.rgb(255, 64, 96));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Ui.dp(c, 2.5f));
        handle.setColor(Color.rgb(255, 64, 96));
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setBitmap(Bitmap b) {
        bitmap = b;
        invalidate();
    }

    void setCrop(RectF r) {
        crop.set(r);
        invalidate();
        if (listener != null) listener.onCropChanged(new RectF(crop));
    }

    RectF getCrop() {
        return new RectF(crop);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        float pad = Ui.dp(getContext(), 12);
        float aw = getWidth() - pad * 2, ah = getHeight() - pad * 2;
        float s = Math.min(aw / bitmap.getWidth(), ah / bitmap.getHeight());
        float w = bitmap.getWidth() * s, h = bitmap.getHeight() * s;
        float left = (getWidth() - w) / 2f, top = (getHeight() - h) / 2f;
        imageRect.set(left, top, left + w, top + h);
        canvas.drawBitmap(bitmap, null, imageRect, bmpPaint);
        RectF c = screenCrop();
        canvas.drawRect(imageRect.left, imageRect.top, imageRect.right, c.top, shade);
        canvas.drawRect(imageRect.left, c.bottom, imageRect.right, imageRect.bottom, shade);
        canvas.drawRect(imageRect.left, c.top, c.left, c.bottom, shade);
        canvas.drawRect(c.right, c.top, imageRect.right, c.bottom, shade);
        canvas.drawRect(c, border);
        float r = Ui.dp(getContext(), 7);
        canvas.drawCircle(c.left, c.top, r, handle);
        canvas.drawCircle(c.right, c.top, r, handle);
        canvas.drawCircle(c.left, c.bottom, r, handle);
        canvas.drawCircle(c.right, c.bottom, r, handle);
    }

    private RectF screenCrop() {
        return new RectF(
                imageRect.left + crop.left * imageRect.width(),
                imageRect.top + crop.top * imageRect.height(),
                imageRect.left + crop.right * imageRect.width(),
                imageRect.top + crop.bottom * imageRect.height());
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (bitmap == null || imageRect.width() <= 0) return false;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                RectF c = screenCrop();
                float tol = Ui.dp(getContext(), 28);
                mode = NONE;
                boolean inY = y > c.top - tol && y < c.bottom + tol;
                boolean inX = x > c.left - tol && x < c.right + tol;
                if (inY && Math.abs(x - c.left) < tol) mode |= L;
                if (inY && Math.abs(x - c.right) < tol) mode |= R;
                if (inX && Math.abs(y - c.top) < tol) mode |= T;
                if (inX && Math.abs(y - c.bottom) < tol) mode |= B;
                if (mode == NONE && c.contains(x, y)) mode = MOVE;
                lastX = x;
                lastY = y;
                if (mode != NONE && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return mode != NONE;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = (x - lastX) / imageRect.width();
                float dy = (y - lastY) / imageRect.height();
                lastX = x;
                lastY = y;
                float min = 0.05f;
                if (mode == MOVE) {
                    dx = Math.max(-crop.left, Math.min(1 - crop.right, dx));
                    dy = Math.max(-crop.top, Math.min(1 - crop.bottom, dy));
                    crop.offset(dx, dy);
                } else {
                    if ((mode & L) != 0) crop.left = clamp(crop.left + dx, 0, crop.right - min);
                    if ((mode & R) != 0) crop.right = clamp(crop.right + dx, crop.left + min, 1);
                    if ((mode & T) != 0) crop.top = clamp(crop.top + dy, 0, crop.bottom - min);
                    if ((mode & B) != 0) crop.bottom = clamp(crop.bottom + dy, crop.top + min, 1);
                }
                invalidate();
                if (listener != null) listener.onCropChanged(new RectF(crop));
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = NONE;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return false;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
