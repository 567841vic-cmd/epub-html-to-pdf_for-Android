package com.openai.epubtool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** 逐張解碼圖片並寫成 PDF，降低記憶體用量。 */
final class PdfMaker {
    static final class Page {
        final ImageItem item;
        final boolean crop;

        Page(ImageItem item, boolean crop) {
            this.item = item;
            this.crop = crop;
        }
    }

    interface Progress {
        void onPage(int done, int total);

        void onWriting();
    }

    static final class CancelledException extends Exception {
        CancelledException() {
            super("已停止");
        }
    }

    private static final int A4_W = 595, A4_H = 842;

    private PdfMaker() {}

    /**
     * @param fitPageToImage true：頁面寬度為 A4 寬、高度依圖片比例（不留白，適合網頁長截圖）；
     *                       false：A4 直式或橫式，圖片置中保持比例（v1.0 行為）。
     */
    static void build(Context ctx, List<Page> pages, RectF crop, boolean fitPageToImage, Uri out,
                      AtomicBoolean cancel, Progress progress) throws Exception {
        PdfDocument doc = new PdfDocument();
        try {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            for (int i = 0; i < pages.size(); i++) {
                if (cancel.get()) throw new CancelledException();
                Page p = pages.get(i);
                Bitmap bmp = MediaRepo.decodeBitmap(ctx, p.item.uri, fitPageToImage ? 8192 : 4096);
                try {
                    Rect src = p.crop && crop != null ? cropToPixels(crop, bmp.getWidth(), bmp.getHeight())
                            : new Rect(0, 0, bmp.getWidth(), bmp.getHeight());
                    int pw, ph;
                    if (fitPageToImage) {
                        pw = A4_W;
                        ph = Math.max(1, Math.min(14400, Math.round(A4_W * (src.height() / (float) src.width()))));
                    } else if (src.width() / (float) src.height() >= 1f) {
                        pw = A4_H;
                        ph = A4_W;
                    } else {
                        pw = A4_W;
                        ph = A4_H;
                    }
                    PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, i + 1).create());
                    Canvas c = page.getCanvas();
                    c.drawColor(Color.WHITE);
                    c.drawBitmap(bmp, src, fitRect(src.width(), src.height(), pw, ph), paint);
                    doc.finishPage(page);
                } finally {
                    bmp.recycle();
                }
                progress.onPage(i + 1, pages.size());
            }
            if (cancel.get()) throw new CancelledException();
            progress.onWriting();
            OutputStream os = ctx.getContentResolver().openOutputStream(out, "w");
            if (os == null) throw new IOException("無法開啟輸出檔案");
            try {
                doc.writeTo(os);
                os.flush();
            } finally {
                os.close();
            }
        } finally {
            doc.close();
        }
    }

    static Rect cropToPixels(RectF c, int w, int h) {
        int l = clamp(Math.round(c.left * w), 0, w - 1);
        int t = clamp(Math.round(c.top * h), 0, h - 1);
        int r = clamp(Math.round(c.right * w), l + 1, w);
        int b = clamp(Math.round(c.bottom * h), t + 1, h);
        return new Rect(l, t, r, b);
    }

    static RectF fitRect(int w, int h, int bw, int bh) {
        float s = Math.min(bw / (float) w, bh / (float) h);
        float dw = w * s, dh = h * s;
        float x = (bw - dw) / 2f, y = (bh - dh) / 2f;
        return new RectF(x, y, x + dw, y + dh);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
