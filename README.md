# PTT 股板即時懸浮彈幕（PttStockDanmaku）

一款原生 Android（Kotlin + Jetpack Compose）開源 App，可將透明背景的即時滾動彈幕覆蓋在任何應用程式上方，並直接透過官方 WebSocket（`wss://ws.ptt.cc/bbs`）即時抓取 PTT 看板（預設 `Stock` 股板）特定標題文章底下的推文與圖片連結。

## 功能特色

- **純 App 直連 PTT，免架設後端**：直接連線 `wss://ws.ptt.cc/bbs`，登入時自動協商 UTF-8 模式，透過 `q → r → $` 低延遲刷新推文（可調 1～10 秒），支援斷線自動重連。
- **看板關鍵字即時搜尋**：輸入看板名稱與標題關鍵字（內建 `Stock 盤中閒聊`、`Stock 盤後閒聊` 快捷鍵），自動進入最新符合的文章並透過狀態列行號精準去重。
- **全系統透明懸浮彈幕**：多軌道防重疊橫向滾動，`推`（綠白）、`噓`（紅）、`→`（黃）分色並附深色外框描邊，無論底層 App 是淺色或深色介面皆清晰可讀。
- **支援推文圖片連結縮圖**：自動辨識並於彈幕中顯示圓角圖片縮圖（支援直連 HTTPS `.jpg/.png/.webp/.gif`、`pbs.twimg.com`、以及 `imgur.com` / `meee.com.tw` 免副檔名連結）。
- **通知列快捷控制（不斷開 PTT 連線）**：
  - 左側按鈕 **「停止彈幕」↔「啟動彈幕」**：只移除／掛回懸浮視窗，保持 PTT 連線不斷線，隨時可秒開秒關。
  - 右側按鈕 **「關閉」**（或從多工列表滑掉本 App）：真正斷開 PTT 連線、移除彈幕並清除通知列。
- **免登入測試彈幕**：內建測試彈幕按鈕（含文字與圖片連結範例），不需登入 PTT 即可預覽效果並微調字體大小、速度、透明度與顯示高度。

## 安裝方式（Release APK）

1. 前往本專案的 [Releases](../../releases) 頁面下載最新版本的 `PttStockDanmaku-v1.0.0-release.apk` 並安裝。
2. 開啟 App 後依提示授予 **「重疊顯示於其他應用程式上方」** 與 **「通知」** 權限。

### Android 13+ 側載 APK 遇到「應用程式存取權已遭拒絕」解法

若安裝 APK 後無法開啟懸浮視窗權限（顯示受限制的權限），請依以下步驟操作：

1. 在 App 內點 **「開啟『重疊顯示於其他應用程式上方』權限」** 嘗試開啟一次，跳出「應用程式存取權已遭拒絕」後按「關閉」。
2. 回到 App 點 **「前往『應用程式資訊』解除受限制的設定」**。
3. 點右上角 **「⋮」** 選單 → 選擇 **「解除受限制的設定」**（需驗證指紋或螢幕密碼）。
4. 再回到「重疊顯示於其他應用程式上方」即可順利開啟開關。

> **操作提示**：因 Android 防點擊劫持（Tapjacking）安全機制，開啟懸浮彈幕時部分敏感 App（如銀行、券商下單、系統設定、權限彈窗）可能會暫時拒絕觸控。遇到時只要下拉通知列點 **「停止彈幕」**（不斷線）即可正常操作，操作完再點 **「啟動彈幕」** 立即恢復。

## 資安與隱私設計

本專案完全開源，所有人皆可檢視原始碼並自行編譯：

- **零後端、零第三方資料回傳**：App 只直連 PTT 官方伺服器 `wss://ws.ptt.cc/bbs`（以及推文中的公開 HTTPS 圖片連結），不會將帳密或任何使用紀錄傳送至第三方伺服器。
- **本機硬體金鑰加密儲存**：勾選記住帳密時，僅使用 Android Keystore 支援的 `EncryptedSharedPreferences`（AES256-GCM / AES256-SIV）儲存，絕不退回明文儲存；若取消記住則立即清除。
- **零 Intent 密碼暴露**：PTT 帳密不經由 Android `Intent` extra 傳遞，僅於同行程記憶體單次交接，服務關閉或銷毀時自動清空。
- **全站強制 HTTPS 與防 SSRF 保護**：`AndroidManifest.xml` 啟用 `android:usesCleartextTraffic="false"`；圖片下載器強制僅允許 HTTPS（含重新導向），並透過自訂 DNS 攔截封鎖本機與區域網路私有 IP（RFC1918、`127.0.0.0/8`、`169.254.0.0/16`、`100.64.0.0/10`、`::1`、`fc00::/7` 等），同時限制圖片檔案大小（3 MB）與來源像素上限（防解壓炸彈）。
- **終端機輸入過濾**：送往 PTT 的帳號、密碼、看板與關鍵字均會過濾 ASCII 控制字元，防止指令注入。

## 自行編譯指南

### 環境需求
- JDK 17
- Android SDK（`compileSdk = 35`、`minSdk = 26`）

### 編譯 Debug APK 與執行測試
```bash
./gradlew testDebugUnitTest assembleDebug
```
產出位於 `app/build/outputs/apk/debug/app-debug.apk`。

### 編譯正式簽章 Release APK
1. 於專案根目錄建立自己的簽章金鑰（切勿提交至 Git）：
   ```bash
   keytool -genkeypair -v \
     -keystore release-keystore.jks \
     -storetype PKCS12 \
     -keyalg RSA -keysize 2048 -validity 10000 \
     -alias pttstockdanmaku
   ```
2. 於專案根目錄新增 `keystore.properties`（已列入 `.gitignore`）：
   ```properties
   storeFile=release-keystore.jks
   storePassword=你的金鑰庫密碼
   keyAlias=pttstockdanmaku
   keyPassword=你的金鑰密碼
   ```
3. 執行 R8 壓縮與正式版建置：
   ```bash
   ./gradlew assembleRelease
   ```
產出位於 `app/build/outputs/apk/release/app-release.apk`。

## 免責聲明

本工具僅供個人學習與閱讀 PTT 公開推文使用，請遵守 PTT 站方使用規範，勿將刷新頻率設定過高以免造成伺服器負擔或帳號異常。
