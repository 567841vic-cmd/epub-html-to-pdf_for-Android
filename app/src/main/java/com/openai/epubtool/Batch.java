package com.openai.epubtool;

import java.util.ArrayList;
import java.util.List;

/** 一個截圖批次：同一相簿中時間相近的一組截圖，或一次網頁長截圖、一次手動選取。 */
final class Batch {
    static final int KIND_SCREENSHOT = 0;
    static final int KIND_WEB = 1;
    static final int KIND_MANUAL = 2;
    static final int KIND_FLIP = 3;

    final String key;
    final int kind;
    String title;
    final List<ImageItem> items = new ArrayList<>();
    boolean selected;

    Batch(String key, int kind, String title) {
        this.key = key;
        this.kind = kind;
        this.title = title;
    }

    long firstTime() {
        return items.isEmpty() ? 0 : items.get(0).time;
    }

    long lastTime() {
        return items.isEmpty() ? 0 : items.get(items.size() - 1).time;
    }
}
