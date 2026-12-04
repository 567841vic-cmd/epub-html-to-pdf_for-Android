package com.openai.epubtool;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 相簿掃描、批次分組、縮圖、圖片解碼、網頁截圖儲存與刪除。 */
final class MediaRepo {
    /** 網頁長截圖儲存在 Pictures/ 下的資料夾名稱。 */
    static final String APP_FOLDER = "EPUB整合工具";
    static final String WEB_PREFIX = "網頁_";
    static final String FLIP_PREFIX = "翻拍_";

    private static final int MAX_SCAN = 6000;
    private static final ExecutorService THUMB_POOL = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> THUMBS = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private MediaRepo() {}

    // ---------------------------------------------------------------- 掃描與分組

    static boolean isScreenshotFolder(String bucket, String path) {
        String s = ((bucket == null ? "" : bucket) + "|" + (path == null ? "" : path)).toLowerCase(Locale.ROOT);
        return s.contains("screenshot") || s.contains("screen_shot") || s.contains("screencap")
                || s.contains("截圖") || s.contains("截图") || s.contains("螢幕擷取") || s.contains("屏幕截")
                || s.contains("スクリーンショット");
    }

    static boolean isWebFolder(String bucket, String path) {
        return isAppFolder(WEB_PREFIX, bucket, path);
    }

    static boolean isFlipFolder(String bucket, String path) {
        return isAppFolder(FLIP_PREFIX, bucket, path);
    }

    private static boolean isAppFolder(String prefix, String bucket, String path) {
        return (bucket != null && bucket.startsWith(prefix))
                || (path != null && path.contains(APP_FOLDER + "/" + prefix));
    }

    /**
     * 讀取相簿並分成批次。
     *
     * @param gapMinutes 同一相簿中，相鄰兩張相隔超過幾分鐘就視為新批次
     * @param includeAllAlbums false 時只看「截圖」相簿與本工具的網頁截圖
     */
    static List<Batch> scan(Context ctx, int gapMinutes, boolean includeAllAlbums, boolean includeSystemShots) {
        ContentResolver cr = ctx.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        boolean q = Build.VERSION.SDK_INT >= 29;
        String pathCol = q ? MediaStore.Images.Media.RELATIVE_PATH : MediaStore.Images.Media.DATA;
        String[] proj = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                pathCol
        };
        List<ImageItem> screenshots = new ArrayList<>();
        Map<String, List<ImageItem>> web = new HashMap<>();
        Cursor c = null;
        try {
            c = cr.query(collection, proj, null, null, MediaStore.Images.Media.DATE_ADDED + " DESC");
            if (c != null) {
                int n = 0;
                while (c.moveToNext() && n < MAX_SCAN) {
                    n++;
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    long taken = c.isNull(2) ? 0 : c.getLong(2);
                    long added = c.isNull(3) ? 0 : c.getLong(3) * 1000L;
                    String bucket = c.getString(4);
                    String path = c.getString(5);
                    long t = taken > 0 ? taken : added;
                    Uri uri = ContentUris.withAppendedId(collection, id);
                    ImageItem item = new ImageItem(uri, name, t, bucket == null ? "" : bucket, true);
                    if (isWebFolder(bucket, path) || isFlipFolder(bucket, path)) {
                        List<ImageItem> l = web.get(bucket);
                        if (l == null) {
                            l = new ArrayList<>();
                            web.put(bucket, l);
                        }
                        l.add(item);
                    } else if (!includeSystemShots && (name != null && name.toLowerCase(Locale.ROOT).startsWith("screenshot"))) {
                        // 預設不抓手機系統截圖（檔名 Screenshot 開頭），需手動勾選才納入
                    } else if (includeAllAlbums || (includeSystemShots && isScreenshotFolder(bucket, path))) {
                        screenshots.add(item);
                    }
                }
            }
        } finally {
            if (c != null) c.close();
        }

        List<Batch> out = new ArrayList<>();
        final NaturalComparator nat = new NaturalComparator();

        // 網頁長截圖：每個資料夾一批，依檔名排序
        for (Map.Entry<String, List<ImageItem>> e : web.entrySet()) {
            List<ImageItem> l = e.getValue();
            Collections.sort(l, new Comparator<ImageItem>() {
                @Override public int compare(ImageItem a, ImageItem b) {
                    return nat.compare(a.name, b.name);
                }
            });
            boolean flip = e.getKey() != null && e.getKey().startsWith(FLIP_PREFIX);
            Batch b = new Batch(folderKey(e.getKey()), flip ? Batch.KIND_FLIP : Batch.KIND_WEB, "");
            b.items.addAll(l);
            b.title = (flip ? "EPUB 自動翻拍 " : "網頁長截圖 ") + fmt(minTime(l)) + "（" + l.size() + (flip ? " 頁）" : " 段）");
            out.add(b);
        }

        // 一般截圖：依相簿分開，再依時間間隔切批
        Map<String, List<ImageItem>> byBucket = new HashMap<>();
        for (ImageItem it : screenshots) {
            List<ImageItem> l = byBucket.get(it.bucket);
            if (l == null) {
                l = new ArrayList<>();
                byBucket.put(it.bucket, l);
            }
            l.add(it);
        }
        long gap = Math.max(1, gapMinutes) * 60_000L;
        for (Map.Entry<String, List<ImageItem>> e : byBucket.entrySet()) {
            List<ImageItem> l = e.getValue();
            Collections.sort(l, new Comparator<ImageItem>() {
                @Override public int compare(ImageItem a, ImageItem b) {
                    if (a.time != b.time) return a.time < b.time ? -1 : 1;
                    return nat.compare(a.name, b.name);
                }
            });
            Batch cur = null;
            long last = Long.MIN_VALUE;
            for (ImageItem it : l) {
                if (cur == null || it.time - last > gap) {
                    cur = new Batch("shot:" + e.getKey() + ":" + it.uri, Batch.KIND_SCREENSHOT, "");
                    out.add(cur);
                }
                cur.items.add(it);
                last = it.time;
            }
        }
        for (Batch b : out) {
            if (b.kind == Batch.KIND_SCREENSHOT) {
                String range = fmt(b.firstTime());
                if (b.items.size() > 1) range += " – " + new SimpleDateFormat("HH:mm", Locale.TAIWAN).format(new Date(b.lastTime()));
                String bucket = b.items.get(0).bucket;
                b.title = "截圖 " + range + "（" + b.items.size() + " 張）" + (bucket.isEmpty() ? "" : " · " + bucket);
            }
        }
        // 最新的批次排最前面
        Collections.sort(out, new Comparator<Batch>() {
            @Override public int compare(Batch a, Batch b) {
                long ta = maxTime(a.items), tb = maxTime(b.items);
                return ta == tb ? 0 : (ta > tb ? -1 : 1);
            }
        });
        return out;
    }

    /** 本工具輸出資料夾（網頁截圖／自動翻拍）的批次 key。 */
    static String folderKey(String folder) {
        return "dir:" + folder;
    }

    private static long minTime(List<ImageItem> l) {
        long m = Long.MAX_VALUE;
        for (ImageItem i : l) m = Math.min(m, i.time);
        return m == Long.MAX_VALUE ? 0 : m;
    }

    private static long maxTime(List<ImageItem> l) {
        long m = 0;
        for (ImageItem i : l) m = Math.max(m, i.time);
        return m;
    }

    static String fmt(long t) {
        if (t <= 0) return "";
        return new SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN).format(new Date(t));
    }

    // ---------------------------------------------------------------- 檔名

    static String queryDisplayName(Context ctx, Uri uri) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null ? "未命名圖片" : last;
    }

    // ---------------------------------------------------------------- 解碼

    static Bitmap decodeBitmap(Context ctx, Uri uri, int maxDim) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = cr.openInputStream(uri);
        if (in == null) throw new FileNotFoundException("找不到圖片");
        try {
            BitmapFactory.decodeStream(in, null, o);
        } finally {
            in.close();
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("圖片格式無法辨識");
        int sample = 1;
        while (Math.max(o.outWidth / sample, o.outHeight / sample) > maxDim) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        in = cr.openInputStream(uri);
        if (in == null) throw new FileNotFoundException("找不到圖片");
        try {
            Bitmap b = BitmapFactory.decodeStream(in, null, o2);
            if (b == null) throw new IOException("圖片解碼失敗");
            return b;
        } finally {
            in.close();
        }
    }

    // ---------------------------------------------------------------- 縮圖

    static void loadThumb(final Context ctx, final ImageView view, final Uri uri, final int px) {
        final String key = uri + "#" + px;
        view.setTag(key);
        Bitmap cached = THUMBS.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);
        final Context app = ctx.getApplicationContext();
        THUMB_POOL.execute(new Runnable() {
            @Override public void run() {
                Bitmap b = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        b = app.getContentResolver().loadThumbnail(uri, new Size(px, px), null);
                    }
                } catch (Throwable ignored) {
                }
                if (b == null) {
                    try {
                        b = decodeBitmap(app, uri, px * 2);
                    } catch (Throwable ignored) {
                    }
                }
                final Bitmap fb = b;
                if (fb != null) THUMBS.put(key, fb);
                MAIN.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(view.getTag()) && fb != null) view.setImageBitmap(fb);
                    }
                });
            }
        });
    }

    // ---------------------------------------------------------------- 儲存網頁截圖

    static String newWebFolderName() {
        return WEB_PREFIX + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    /** 從資料夾名稱（翻拍_/網頁_ + 時間戳）取出時間戳。 */
    static String stampOf(String folder) {
        int i = folder.indexOf('_');
        return i >= 0 ? folder.substring(i + 1) : folder;
    }

    /** 使用者設定的檔名開頭：去掉檔名不允許的字元，空白時用預設值。 */
    static String cleanPrefix(String p, String def) {
        String s = p == null ? "" : p.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        return s.isEmpty() ? def : s;
    }

    /** 檔名：開頭_時間戳_序號.副檔名，例如 epub_20261204_173000_0001.jpg */
    static String captureFileName(String prefix, String folder, int index, String ext) {
        return String.format(Locale.US, "%s_%s_%04d.%s", prefix, stampOf(folder), index, ext);
    }

    static String newFlipFolderName() {
        return FLIP_PREFIX + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    /** 將圖片存入 Pictures/EPUB整合工具/{folder}/（副檔名 .jpg 存 JPEG，其餘存 PNG）。 */
    static Uri saveWebImage(Context ctx, Bitmap bmp, String folder, String fileName) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        boolean jpg = fileName.toLowerCase(Locale.ROOT).endsWith(".jpg");
        Bitmap.CompressFormat fmt = jpg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
        int quality = jpg ? 95 : 100;
        String mime = jpg ? "image/jpeg" : "image/png";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            v.put(MediaStore.Images.Media.MIME_TYPE, mime);
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + APP_FOLDER + "/" + folder);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (uri == null) throw new IOException("無法在相簿建立圖片");
            OutputStream os = cr.openOutputStream(uri, "w");
            if (os == null) throw new IOException("無法寫入圖片");
            try {
                bmp.compress(fmt, quality, os);
            } finally {
                os.close();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return uri;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), APP_FOLDER + "/" + folder);
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("無法建立資料夾：" + dir);
            File f = new File(dir, fileName);
            FileOutputStream os = new FileOutputStream(f);
            try {
                bmp.compress(fmt, quality, os);
            } finally {
                os.close();
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DATA, f.getAbsolutePath());
            v.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            v.put(MediaStore.Images.Media.MIME_TYPE, mime);
            v.put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000L);
            v.put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis());
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            return uri != null ? uri : Uri.fromFile(f);
        }
    }

    // ---------------------------------------------------------------- 刪除

    /** 刪除結果：已直接刪除的數量；若需要系統確認則 pending 不為 null。 */
    static final class DeleteResult {
        int deleted;
        int failed;
        PendingIntent pending;
        int pendingCount;
    }

    /**
     * 刪除圖片。Android 11 以上的相簿圖片會交給系統的「允許刪除？」確認視窗
     * （回傳 pending，由呼叫端 startIntentSenderForResult）。
     */
    static DeleteResult delete(Activity act, List<ImageItem> items) {
        DeleteResult r = new DeleteResult();
        ContentResolver cr = act.getContentResolver();
        List<Uri> media = new ArrayList<>();
        for (ImageItem it : items) {
            if (it.fromMediaStore && "content".equals(it.uri.getScheme())) {
                media.add(it.uri);
            } else {
                try {
                    boolean ok;
                    if ("file".equals(it.uri.getScheme())) {
                        ok = new File(it.uri.getPath()).delete();
                    } else if (DocumentsContract.isDocumentUri(act, it.uri)) {
                        ok = DocumentsContract.deleteDocument(cr, it.uri);
                    } else {
                        ok = cr.delete(it.uri, null, null) > 0;
                    }
                    if (ok) r.deleted++; else r.failed++;
                } catch (Exception e) {
                    r.failed++;
                }
            }
        }
        if (media.isEmpty()) return r;
        if (Build.VERSION.SDK_INT >= 30) {
            r.pending = MediaStore.createDeleteRequest(cr, media);
            r.pendingCount = media.size();
        } else {
            for (Uri u : media) {
                try {
                    if (cr.delete(u, null, null) > 0) r.deleted++; else r.failed++;
                } catch (Exception e) {
                    r.failed++;
                }
            }
        }
        return r;
    }
}
