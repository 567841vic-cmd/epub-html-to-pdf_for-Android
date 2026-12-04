# EPUB 擷取圖片整合工具（Android）

把 EPUB 閱讀器的截圖、或整頁網頁截圖，合併成一份 PDF 的 Android 小工具。純 Android 框架撰寫、無第三方函式庫，APK 約 50 KB。

下載：[release/EPUB-Tool_Android_v2.1.apk](release/EPUB-Tool_Android_v2.1.apk)（點進去後按右上角「Download raw file」）。舊版 v1.0 保留在 [release/EPUB-Tool_Android_v1.0.apk](release/EPUB-Tool_Android_v1.0.apk)（與 v2.x 簽章不同，兩者無法互相覆蓋安裝）。

## v2.1 更新
- 分頁改名為「epub翻拍 to pdf」與「web截圖 to pdf」。
- **EPUB 自動翻拍**（epub 分頁上方）：在閱讀器上自動「截圖 → 左右翻頁」，可設頁數（0＝到最後一頁，翻頁後畫面不變即自動停止）、間隔秒數、翻頁方式（點右側／點左側／向左滑／向右滑）。每次翻拍存成一個批次（`Pictures/EPUB整合工具/翻拍_日期_時間/`），完成後在浮動控制列按「回到 App 合併 PDF」，就會自動勾選該批次。需要 Android 11 以上，並在「設定 › 無障礙」開啟「EPUB 自動翻拍」服務（Android 13 以上側載的 App 可能要先在 App 資訊 › ⋮ 允許受限制的設定）。
- **網頁截圖可手動完成**：試作自動捲動時，若網頁不斷載入廣告捲不完，可隨時按「截圖完成，以目前位置為底 → 下一步」。

## v2.0 功能

### 分頁一：epub翻拍 to pdf（截圖合併）
- **自動偵測截圖批次**：讀取相簿「截圖」資料夾，依拍攝時間間隔（預設 3 分鐘，可調）分成不同批次；也可勾選「顯示其他相簿」。
- **勾選與排序**：勾選要合併的批次，用 ▲▼ 調整順序（由上到下 = PDF 頁序）；「檢視」可看批次內每張圖。仍保留 v1.0 的「手動選取圖片」（依檔名自然排序）。
- **指定 PDF 封面**：勾選後可從已勾選批次中點選任一張，或從檔案另選一張圖片當第 1 頁；可設定封面不再重複出現在內頁。
- **裁切**：沿用 v1.0，在第一張內頁拖曳紅框，比例套用到所有內頁（封面不裁切）。
- **合併後刪除截圖**：PDF 建立完成、確認內容後，可選擇刪除這次合併進 PDF 的截圖；會先在 App 內確認一次，Android 11 以上再由系統跳出「允許刪除」視窗。

### 分頁二：web截圖 to pdf（直式網頁長截圖）
1. **瀏覽與截圖**：輸入網址（或在瀏覽器按「分享」→ 選本工具），按「自動分段截圖（試作）」，App 會自動向下捲動到底，讓延遲載入的內容都出現，再依「每張分段高度」先切一次。
2. **調整分段**：整頁縮圖上下滑動確認；按住紅線（或右側 ↕ 把手）上下拖曳調整每張的分界位置與長度，最上／最下的線可裁掉頁首頁尾。可新增／刪除分界線、微調 ▲▼，或「第一張長度套用到後續」一次重排。
3. **合併 PDF**：確認後輸出分段截圖到 `Pictures/EPUB整合工具/網頁_日期_時間/`（每次一個批次），接著同樣可勾選批次、排序、指定封面、建立 PDF、合併後刪除截圖。預設頁面高度依圖片比例（不留白）。

## 安裝注意
- v2.0 使用新的簽章金鑰，**若手機已裝 v1.0，請先解除安裝 v1.0 再安裝 v2.0**（否則會顯示「應用程式未安裝」）。
- 需允許「安裝不明來源應用程式」。
- 權限：相片與影片（偵測截圖批次）、網路（網頁長截圖）。Android 14 以上若只授權「部分相片」，只會偵測到你選的那些。

## 已知限制
- 網頁長截圖使用 App 內建的瀏覽器（WebView），不會帶入 Chrome 的登入狀態；需要登入的網頁請在 App 內登入。
- 內容放在「內層捲動區」的網頁（整頁高度固定、只有中間區塊會捲動），只能擷取到可見範圍。
- 「隱藏固定標題列」會隱藏 `position: fixed` 的元素；若整頁變空白，取消勾選後重新試作。
- 自動翻拍會截下整個螢幕（含狀態列），可用裁切框框掉；有 DRM 保護（禁止截圖）的閱讀器會截到黑畫面。

## 建置
不需要 Gradle，使用 `build.sh`（aapt2 → javac → d8 → apksigner）：

```bash
export ANDROID_HOME=~/Android/Sdk          # 需 build-tools 與 platforms/android-35
export KEYSTORE=/path/to/release.jks KS_PASS=... KEY_ALIAS=epubtool KEY_PASS=...
./build.sh                                  # 產出 build/EPUB-Tool_Android_v2.0.apk
```

未設定 `KEYSTORE` 時會自動產生 debug 金鑰。沒有 Android SDK 時，也可分別指定 `AAPT2`、`ANDROID_JAR`、`COMPILE_JAR`、`DX_JAR`、`APKSIG_JAR`（見 `build.sh` 開頭說明）。

## 原始碼
`app/src/main/java/com/openai/epubtool/`
- `MainActivity` 分頁、權限、回呼分派
- `MergePanel` 批次偵測／勾選排序／封面／裁切／建立 PDF／刪除（兩個分頁共用）
- `MediaRepo` 相簿掃描與分批、縮圖、儲存與刪除
- `PdfMaker` 逐張寫入 PDF
- `WebCapturePanel`、`SegmentEditorView` 網頁長截圖與分段編輯器
- `FlipService`、`FlipPanel` EPUB 自動翻拍（無障礙服務）
- `CropView` 裁切框

v1.0 原始碼未保存於本 repo，v2.0 是依 v1.0 APK 的功能重新撰寫。
