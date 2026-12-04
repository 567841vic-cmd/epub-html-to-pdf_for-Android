package com.openai.epubtool;

import android.net.Uri;

/** 一張圖片（相簿中的截圖、網頁分段截圖，或手動選取的檔案）。 */
final class ImageItem {
    final Uri uri;
    final String name;
    /** 拍攝／加入時間（毫秒），未知時為 0。 */
    final long time;
    /** 相簿名稱（MediaStore bucket），手動選取時為 null。 */
    final String bucket;
    /** true 表示來自 MediaStore（可透過系統確認視窗刪除）。 */
    final boolean fromMediaStore;

    ImageItem(Uri uri, String name, long time, String bucket, boolean fromMediaStore) {
        this.uri = uri;
        this.name = name == null ? "未命名圖片" : name;
        this.time = time;
        this.bucket = bucket;
        this.fromMediaStore = fromMediaStore;
    }

    @Override public boolean equals(Object o) {
        return o instanceof ImageItem && ((ImageItem) o).uri.equals(uri);
    }

    @Override public int hashCode() {
        return uri.hashCode();
    }
}
