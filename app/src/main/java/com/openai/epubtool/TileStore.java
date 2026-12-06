package com.openai.epubtool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 網頁長截圖的「逐畫面截圖」暫存：每捲動一個畫面就把螢幕上看到的 WebView 截下來存成一張，
 * 記錄它在整頁中的位置（px），之後再依需要拼接出任意區段。
 * 這樣可以擷取到 X 等網站「只在畫面內才繪製」的內容，避免整頁繪製時出現空白。
 */
final class TileStore {
    static final class Tile {
        final int y;
        final int h;
        final File file;

        Tile(int y, int h, File file) {
            this.y = y;
            this.h = h;
            this.file = file;
        }
    }

    private final File dir;
    private final List<Tile> tiles = new ArrayList<>();
    private int width;
    private int seq;

    TileStore(Context c) {
        dir = new File(c.getCacheDir(), "webtiles");
    }

    synchronized void reset(int width) {
        this.width = width;
        tiles.clear();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
    }

    synchronized int width() {
        return width;
    }

    synchronized boolean isEmpty() {
        return tiles.isEmpty();
    }

    /** 加入一張畫面截圖（在背景執行緒呼叫）；同一位置重拍時以新的取代。 */
    void add(Bitmap b, int y) throws IOException {
        File f;
        synchronized (this) {
            f = new File(dir, "t" + (seq++) + ".png");
        }
        FileOutputStream os = new FileOutputStream(f);
        try {
            b.compress(Bitmap.CompressFormat.PNG, 100, os);
        } finally {
            os.close();
        }
        synchronized (this) {
            for (int i = tiles.size() - 1; i >= 0; i--) {
                if (tiles.get(i).y == y) {
                    //noinspection ResultOfMethodCallIgnored
                    tiles.get(i).file.delete();
                    tiles.remove(i);
                }
            }
            tiles.add(new Tile(y, b.getHeight(), f));
        }
    }

    /** 已截到的整頁高度（px）。 */
    synchronized int coveredHeight() {
        int m = 0;
        for (Tile t : tiles) m = Math.max(m, t.y + t.h);
        return m;
    }

    /**
     * 拼出整頁 y0 起、高 h 的區段，縮放 scale 倍。
     * 依位置由上往下畫，重疊部分以位置較下面的截圖為準。
     */
    Bitmap compose(int y0, int h, float scale, Bitmap.Config cfg) {
        List<Tile> snap;
        int w;
        synchronized (this) {
            snap = new ArrayList<>(tiles);
            w = width;
        }
        java.util.Collections.sort(snap, new java.util.Comparator<Tile>() {
            @Override public int compare(Tile a, Tile b) {
                return a.y - b.y;
            }
        });
        int ow = Math.max(1, Math.round(w * scale));
        int oh = Math.max(1, Math.round(h * scale));
        Bitmap out = Bitmap.createBitmap(ow, oh, cfg);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        int sample = 1;
        while (scale * sample * 2 <= 1f) sample *= 2;
        for (Tile t : snap) {
            int top = Math.max(y0, t.y);
            int bottom = Math.min(y0 + h, t.y + t.h);
            if (bottom <= top) continue;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = cfg;
            Bitmap tb = BitmapFactory.decodeFile(t.file.getAbsolutePath(), o);
            if (tb == null) continue;
            float ts = tb.getWidth() / (float) w; // 解碼後縮放比例
            Rect src = new Rect(0, Math.round((top - t.y) * ts), tb.getWidth(), Math.round((bottom - t.y) * ts));
            Rect dst = new Rect(0, Math.round((top - y0) * scale), ow, Math.round((bottom - y0) * scale));
            c.drawBitmap(tb, src, dst, p);
            tb.recycle();
        }
        return out;
    }
}
