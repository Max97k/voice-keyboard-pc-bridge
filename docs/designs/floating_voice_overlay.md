# AKeyboard 懸浮語音視窗轉型規格（非 IME 架構）

*   **Author:** Max97k
*   **Status:** Approved
*   **Date:** 2026-12-12

--------------------------------------------------------------------------------

## Overview

AKeyboard（Application ID `com.max97k.akeyboard`、Kotlin namespace `com.akeyboard`，v0.6.3）原為基於 Android `InputMethodService` 的語音輸入法（IME），並附帶透過藍牙 RFCOMM 傳輸至 Windows 的電腦遠端語音模式。由於企業環境下的 Microsoft Teams 與 Outlook 會封鎖第三方鍵盤，本設計將 AKeyboard 轉型為**非鍵盤的懸浮語音視窗 App**。

改版後移除 `AKeyboardImeService` 及系統鍵盤註冊，改以 `SYSTEM_ALERT_WINDOW` 懸浮圖示搭配 `FOREGROUND_SERVICE_MICROPHONE` 前景服務運行。使用者點擊懸浮圖示後，螢幕下方展開不可取得焦點（`FLAG_NOT_FOCUSABLE`）的懸浮語音面板，沿用既有的 `VoiceDictationSession`、`AudioCaptureManager` 與 `GeminiLiveClient` 進行按住說話與即時語音辨識；轉錄定稿後自動寫入 Android 系統剪貼簿並自動收合回懸浮圖示以露出下方輸入框與系統鍵盤剪貼簿列，同時於記憶體保留最近 3 筆轉錄紀錄供展開面板一鍵重新複製。既有的 Windows 藍牙遠端語音模式（`RemoteDictationActivity` 與 `tools/akeyboard_bridge.py`）及其最近 3 筆重傳、貼上剪貼簿至電腦、Backspace 與 Enter 維持保留。

## The Problem

1. **企業 App 封鎖第三方 IME**：在公司受控裝置或 Intune 原則下，Teams 與 Outlook 會強制切換回系統預設鍵盤，使註冊 `BIND_INPUT_METHOD` 的 `AKeyboardImeService` 無法於工作通訊與郵件中開啟。
2. **純剪貼簿輸出與無 `AccessibilityService` 邊界**：若改用 `AccessibilityService` 跨 App 自動執行 `ACTION_PASTE` 或 `ACTION_SET_TEXT` 填入對話框，會觸發 Google Play 無障礙政策限制、Android 13 以上側載受限設定與 Work Profile 隔離問題。因此本規格採用純系統剪貼簿寫入，不宣告任何無障礙服務。
3. **移除 IME 後既有面板元件的功能衝突**：原 `KeyboardScreen` 中的 `TouchpadSurface`、`Backspace`、`Enter` 與 `Paste`（讀取剪貼簿貼入目標欄）皆依賴 `InputConnection` 與 `EditorInfo`。改為非 IME 且維持 `FLAG_NOT_FOCUSABLE` 的懸浮視窗後，無法向外部 App 傳送按鍵事件或 `performEditorAction`，且 Android 10 以上禁止無焦點視窗讀取剪貼簿；此外觸控板游標佔用過大空間，無法同時容納即時預覽與最近 3 筆紀錄。

## Goals

*   **移除 Android IME 註冊**：自 `AndroidManifest.xml` 與程式碼移除 `AKeyboardImeService`、`BIND_INPUT_METHOD` 宣告及 `res/xml/method.xml`。
*   **懸浮圖示與非搶焦點語音面板**：實作基於 `SYSTEM_ALERT_WINDOW` 的可拖曳懸浮圖示，點擊後展開 `FLAG_NOT_FOCUSABLE` 底部面板，保留按住說話手勢並重用 `VoiceDictationSession` 與 `GeminiLiveClient`。
*   **自動剪貼簿輸出、自動收合與最近 3 筆再複製**：錄音期間於面板內顯示即時辨識文字（interim）；定稿文字寫入系統剪貼簿與僅存記憶體的最近 3 筆紀錄清單（含單筆「複製」與「清除」動作），寫入成功後自動收合回懸浮圖示，失敗時維持展開並提示錯誤。
*   **精簡手機端無效控制項**：移除 `TouchpadSurface`、`TouchpadCursorController`，以及手機面板上的 `Backspace`、`Enter`、`Paste`、`Switch IME`、Autofill inline suggestions、`EditorInfo` 密碼欄判斷與 IME 啟用引導。
*   **保留電腦藍牙語音模式**：`RemoteDictationActivity`、`RemoteDictationViewModel`、`BluetoothBridgeClient` 與 `tools/akeyboard_bridge.py` 維持現有 UI 互動、藍牙 RFCOMM 協定與最近 3 筆重傳／按鍵控制規格（共用抽離的 `RecentTranscriptHistory` 與 `HoldToSpeakMicButton`）。
*   **平台合規與核心隱私原則**：不使用 `AccessibilityService` 以維持 Google Play 上架資格；維持「轉錄內容僅存記憶體不寫入磁碟、關閉服務即清空、`SettingsActivity` 套用 `FLAG_SECURE`」核心原則，並於實作時同步更新 `PRIVACY.md`。
*   **Android 12–17（`minSdk = 31`, `targetSdk = 37`）前景生命週期合規**：於設定頁確認授權後啟動具 `FOREGROUND_SERVICE_MICROPHONE` 的前景服務與常駐通知，並提供非阻擋式的 `POST_NOTIFICATIONS`（API 33+）授權引導。

## Non-Goals

*   不實作透過 `AccessibilityService` 自動將文字貼入或寫入其他 App（`ACTION_PASTE` / `ACTION_SET_TEXT`）。
*   不保留 Android IME 與懸浮視窗並存的雙模式切換。
*   不在手機懸浮面板中保留觸控板游標、`Backspace`、`Enter` 或讀取剪貼簿再貼上的按鈕。
*   不在手機懸浮面板中實作跨多句累加與編輯的本地草稿編輯器。
*   不試圖繞過公司 Intune MAM 對跨 App 剪貼簿貼上的管控或 Android Work Profile 隔離限制。
*   不更動 Gemini Live WebSocket 協定、`ApiKeyStore` 加密儲存格式或 PC 藍牙橋接協定（`tools/akeyboard_bridge.py`）。
*   不將最近 3 筆語音轉錄紀錄寫入本地資料庫、檔案或雲端同步。

## Resolved Decisions & Open Questions

*   **Q1（已由實測確認）**：企業手機環境下的 Teams 與 Outlook 支援手動貼上外部 App 複製至剪貼簿的文字，純剪貼簿複製路徑可行。
*   **Q2（已定案）**：語音定稿並成功寫入系統剪貼簿後，浮動面板**預設自動收合回懸浮圖示**，以立即露出底部系統鍵盤與剪貼簿建議列供貼上；僅於發生剪貼簿寫入失敗（`ClipboardFailed`）或使用者主動展開瀏覽歷史紀錄時維持展開。
*   **Q3（已定案）**：初版不納入 Android Quick Settings `TileService`，以維持單一前景服務授權生命週期並避開 Android 14+ OEM 背景啟動麥克風前景服務限制；列於 `Future Improvements`。

## Risks & Mitigations

*   **`FOREGROUND_SERVICE_MICROPHONE` 政策與 Android 14+ `while-in-use` 限制**：Android 14+ 禁止未具備前景互動上下文時從背景啟動 `microphone` 前景服務（`SecurityException`）。本設計限制僅於 `SettingsActivity` 前景畫面且已具 `RECORD_AUDIO` + `SYSTEM_ALERT_WINDOW` 權限時呼叫 `startForegroundService`，於常駐通知明確說明「懸浮按鈕常駐待命，僅按住說話時收音」，並在呼叫端與 `onStartCommand` 加入 `ForegroundServiceStartNotAllowedException` / `ForegroundServiceDidNotStartInTimeException` 防護。
*   **企業 MDM 禁用 `SYSTEM_ALERT_WINDOW` 或系統撤銷權限**：若工作裝置鎖定懸浮視窗權限，或使用者於系統設定撤銷 `SYSTEM_ALERT_WINDOW` / `RECORD_AUDIO`，`SettingsActivity` 於 `ON_RESUME` 主動停止 `FloatingVoiceService` 並引導重新授權；所有 `WindowManager` 視窗操作皆包覆 `BadTokenException` / `IllegalArgumentException` 防護。
*   **雙通道麥克風與 WebSocket 資源搶佔**：若懸浮氣泡常駐時使用者從 `SettingsActivity` 或懸浮面板開啟 `RemoteDictationActivity`，兩端同時呼叫 `AudioRecord` 會觸發 `MIC_BUSY`。於 `RemoteDictationActivity.onStart()` 統一偵測並發送 `ACTION_STOP` 關閉懸浮服務，徹底消除雙端並發衝突。
*   **系統剪貼簿暫留**：定稿寫入系統剪貼簿後，該筆文字受系統剪貼簿管理（Android 13+ 系統會自動呈現複製提示且部分系統於一段時間後清除敏感紀錄）；最近 3 筆應用內清單仍維持僅存記憶體、停服即清空。

## Critical User Journeys (CUJs)

### CUJ 1: 在 Teams / Outlook 使用懸浮語音轉錄並手動貼上

*   **Given**：使用者已完成必要設定（已授予 `RECORD_AUDIO`、`SYSTEM_ALERT_WINDOW`，且已設定有效的 Gemini API Key；API 33+ 已提示授權 `POST_NOTIFICATIONS`），懸浮前景服務正在執行並顯示懸浮圖示，使用者目前開啟 Microsoft Teams 或 Outlook 對話輸入框。
*   **When**：使用者點擊懸浮圖示展開底部語音面板，按住麥克風圓鈕口述訊息後放開。
*   **Then**：懸浮面板保持 `FLAG_NOT_FOCUSABLE` 不搶走 Teams / Outlook 輸入框焦點；錄音期間面板顯示即時暫定文字；放開完成定稿後，完整文字自動寫入系統剪貼簿、新增至最近 3 筆清單並自動收合回懸浮圖示，露出下方對話框與系統鍵盤剪貼簿列供使用者手動貼上。

### CUJ 2: 從最近 3 筆記憶體紀錄一鍵重新複製

*   **Given**：使用者已在本次懸浮服務生命週期內完成至少 1 至 3 次語音轉錄，或期間系統剪貼簿被其他內容覆蓋。
*   **When**：使用者點擊懸浮圖示展開面板，點擊最近 3 筆清單中任一筆紀錄旁的「複製」按鈕（或點擊「清除」清空清單）。
*   **Then**：點選「複製」後該筆文字立即寫入系統剪貼簿並在狀態列顯示「已複製」（API 31–32 同步顯示短暫 `Toast`）；點選「清除」後記憶體內的最近 3 筆清單立即清空，不影響已寫入系統剪貼簿的內容。

### CUJ 3: 首次啟用懸浮視窗的權限引導與未授權阻擋

*   **Given**：使用者首次開啟或升級進入 `SettingsActivity`，尚未授予「顯示於其他應用程式上層」（`SYSTEM_ALERT_WINDOW`）、「麥克風」（`RECORD_AUDIO`）或尚未設定 Gemini API Key（API 33+ `POST_NOTIFICATIONS` 亦提供非阻擋式授權按鈕）。
*   **When**：使用者嘗試在設定頁開啟懸浮語音開關。
*   **Then**：若缺少 `RECORD_AUDIO` 或 `SYSTEM_ALERT_WINDOW`，系統停留在設定頁、依序引導完成缺少的權限授權（請求麥克風或前往系統懸浮視窗授權頁），且在未完成必要權限前不啟動前景服務。

### CUJ 4: 進入電腦藍牙語音模式並使用最近 3 筆重傳

*   **Given**：使用者已開啟懸浮服務或位於設定頁，並已與執行 `tools/akeyboard_bridge.py` 的 Windows 電腦完成藍牙配對。
*   **When**：使用者從懸浮面板頂部入口或設定頁進入 `RemoteDictationActivity`，連線至電腦並進行語音聽寫，或點擊 `remote_recent_resend_btn_*`、`remote_backspace_btn`、`remote_enter_btn`、`remote_paste_btn`。
*   **Then**：進入 `RemoteDictationActivity` 時自動停止運行中的懸浮服務以釋放麥克風與連線資源；電腦模式介面、藍牙 RFCOMM 傳輸協定與最近 3 筆重傳規格維持不變（透過共用 `RecentTranscriptHistory` 與 `HoldToSpeakMicButton` 保持相同外部行為）。

### CUJ 5: 透過通知列或設定頁關閉懸浮服務並清空記憶體紀錄

*   **Given**：懸浮語音前景服務正在執行，懸浮圖示顯示於螢幕上，且記憶體內存有最近 3 筆轉錄紀錄。
*   **When**：使用者點擊常駐前景通知上的「停止」動作，或在 `SettingsActivity` 關閉懸浮語音開關。
*   **Then**：安全中止 `VoiceDictationSession` 與 `GeminiLiveClient` 連線，移除懸浮視窗與前景服務通知，並隨服務銷毀釋放記憶體中的最近 3 筆紀錄（不留存於磁碟）。

--------------------------------------------------------------------------------

## Technical Plan (Architecture)

本節定義移除 `AKeyboardImeService` 後的雙通道系統架構：手機端以 `FloatingVoiceService` 驅動 `SYSTEM_ALERT_WINDOW` 懸浮圖示與 `FLAG_NOT_FOCUSABLE` 底部面板，透過系統剪貼簿輸出文字；電腦端保留 `RemoteDictationActivity` 與 Windows 藍牙橋接。兩者共用 `AKeyboardApp` 單例（包含記錄 API token 統計的 `UsageRepository`）、`VoiceDictationSession`（搭配 `AudioCaptureManager` 16 kHz 收音）、抽離後的 `RecentTranscriptHistory` 與共用 `HoldToSpeakMicButton`。

### 整體元件與資料流架構

```text
+------------------------------------------------------------------------------+
|                                AKeyboardApp                                  |
|  OkHttpClient | ApiKeyStore | SettingsRepository | UsageRepository           |
+----------------------+-------------------------------+-----------------------+
                       |                               |
       [手機懸浮語音通道（新增，取代 IME）]            [電腦藍牙語音通道（保留）]
                       v                               v
+--------------------------------------+  +------------------------------------+
| SettingsActivity / SettingsViewModel |  | RemoteDictationActivity            |
| - 權限檢查 (MIC / Overlay / Notify)  |  | (exported="false", onStart 停用    |
| - 懸浮服務啟停開關 / SetupChecklist  |  |  運行中之 FloatingVoiceService)    |
| - FLAG_SECURE 維持                   |  | -> RemoteDictationViewModel        |
+------------------+-------------------+  | -> BluetoothBridgeClient (RFCOMM)  |
                   | start/stop           | -> tools/akeyboard_bridge.py       |
                   v                      +-----------------+------------------+
+--------------------------------------+                    |
| FloatingVoiceService                 |                    | 共用
| (LifecycleService + SavedState,      |                    | VoiceDictationSession
|  FOREGROUND_SERVICE_MICROPHONE,      |                    | AudioCaptureManager
|  stopWithTask="false",               |                    | GeminiLiveClient
|  START_NOT_STICKY)                   |                    | RecentTranscriptHistory
+--------+-------------------+---------+                    | HoldToSpeakMicButton
         | 單向觀察          | 委派指令                     |
         | StateFlow         v                              |
         |          +------------------+                    |
         |          | FloatingVoice    |<-------------------+
         |          | Controller       |
         |          | (純 Kotlin 狀態  |
         |          |  機 + Port 介面) |
         |          +--------+---------+
         v                   | onSessionFinal -> sanitizeSingleLine
+-----------------+          v
| FloatingOverlay | +----------------------------------------+
| Window          | | ClipboardManager.setPrimaryClip        |
| - 收合態：Bubble| | + RecentTranscriptHistory (上限 3 筆)  |
| - 展開態：Panel | | 成功 -> 自動收合；失敗 -> 維持展開錯誤 |
| - 單向依 uiState| +--------+-------------------------------+
|   切換視窗與    |          | 使用者手動貼上
|   KEEP_SCREEN_ON|          v
+-----------------+ [Teams / Outlook 對話框]
```

### 核心元件設計與職責切分

#### 1. `FloatingVoiceService`（前景服務生命週期與安全收音）

*   **宿主介面**：直接繼承既有依賴 `androidx.lifecycle.LifecycleService`，僅額外實作 `SavedStateRegistryOwner`（移除手動 `ServiceLifecycleDispatcher` 與無用的 `ViewModelStoreOwner` 樣板）。
*   **啟動前置檢查與崩潰防護**：呼叫端（`SettingsActivity`）必須先驗證 `canDrawOverlays()` 與 `RECORD_AUDIO` 再以 `try-catch` 包覆 `ContextCompat.startForegroundService`。於 `onStartCommand` 區分 `ACTION_STOP`（由 `startService` 派發：`stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`）、`ACTION_COLLAPSE`（由 `startService` 派發：執行 `controller.collapse()`）與 `ACTION_START` / `null`（必須立即呼叫 `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_MICROPHONE)` 以免觸發 `ForegroundServiceDidNotStartInTimeException`，若捕捉 `SecurityException` 或權限撤銷則補停服 `stopSelf()`）。`android:stopWithTask="false"` 確保滑掉工作清單不中斷服務；`onStartCommand` 回傳 `START_NOT_STICKY`。
*   **進程內狀態同步與鎖屏防護**：透過 `companion object` 對外暴露唯讀 `StateFlow<Boolean> isRunning`。動態註冊 `Intent.ACTION_SCREEN_OFF` 接收器（須傳入 `ContextCompat.RECEIVER_NOT_EXPORTED`），螢幕關閉時強制呼叫 `controller.collapse()` 中止錄音與 WebSocket。從懸浮面板啟動 `SettingsActivity` 或 `RemoteDictationActivity` 前一律先執行 `controller.collapse()`、附加 `Intent.FLAG_ACTIVITY_NEW_TASK` 並以 `try-catch` 捕獲例外提示 `Toast`。

#### 2. `FloatingOverlayWindow`（單向驅動之雙態懸浮視窗）

*   **視窗切換與 Composition 釋放**：觀察 `FloatingVoiceController.uiState` 單向驅動 `WindowManager` 互斥掛載單一 `TYPE_APPLICATION_OVERLAY` 視窗。每次新建 `ComposeView` 均採 `ViewCompositionStrategy.DisposeOnDetachedFromWindow`（避免切換收合／展開時 Composition 與動畫協程洩漏），並於 `addView` 前設定 `setViewTreeLifecycleOwner` 與 `setViewTreeSavedStateRegistryOwner`；所有 `WindowManager` 操作皆加上已附著檢查與 `BadTokenException` / `IllegalArgumentException` 防護。
*   **收合態（懸浮圖示 `FloatingBubbleIcon`）**：`WRAP_CONTENT × WRAP_CONTENT`、`Gravity.TOP or Gravity.START`、`FLAG_NOT_FOCUSABLE`。於外層 `FrameLayout` `OnTouchListener` 使用 `event.rawX` / `event.rawY` 與 `scaledTouchSlop` 區分點擊與拖曳（消除移動視窗回饋抖動），放開後水平吸附左右邊緣並依 `currentWindowMetrics` 安全視區夾緊座標，同時設定 `systemGestureExclusionRects` 避免與系統返回手勢衝突。收合時由 Controller 關閉 `GeminiLiveClient`。
*   **展開態（底部面板 `FloatingPanelScreen`）**：`MATCH_PARENT × WRAP_CONTENT`、`Gravity.BOTTOM`、`FLAG_NOT_FOCUSABLE or FLAG_WATCH_OUTSIDE_TOUCH`（內層內容置中限制最大寬度）。於 `dispatchTouchEvent` 攔截 `ACTION_OUTSIDE`，在非錄音／非定稿／無阻斷錯誤時自動收合回圖示。`FLAG_KEEP_SCREEN_ON` 由 `uiState.keepScreenOn` 單向驅動更新；`onConfigurationChanged` 重新夾緊氣泡座標。

#### 3. `FloatingVoiceController` 與 `FloatingUiState`（純 Kotlin 單向狀態機）

*   **重用既有型別與注入介面**：`FloatingUiState` 直接重用 `VoiceSessionPhase` 與 `VoiceSessionError`（移除無用的 `PASSWORD_FIELD`），僅新增輕量 `sealed interface FloatingError` 表達 `Session(VoiceSessionError)` 與 `ClipboardFailed`。`FloatingVoiceController` 注入純介面 `FloatingVoiceSessionPort`（解除對具體 `final class VoiceDictationSession` 的直接建構子循環依賴，供純 JVM 單元測試直接注入假實作），並透過單向 `StateFlow<FloatingUiState>` 輸出狀態（不注入 `onRequestCollapse` / `onKeepScreenOnChanged` 雙向回呼）。
*   **定稿自動複製與自動收合（A7）**：展開呼叫 `warmUp()`；按住麥克風清除舊錯誤與複製提示；收到 `onFinal` 經 `sanitizeSingleLine` 清理後加入 `RecentTranscriptHistory`（最多 3 筆）並呼叫 `copyToClipboard`：
    *   成功：通知提示（API 31–32 補 `Toast`）並立即呼叫 `collapse()` 自動收合回懸浮圖示。
    *   失敗：維持面板展開、保留該筆於最近 3 筆清單並顯示 `ClipboardFailed` 錯誤供使用者點擊重試複製。
*   **修復 `VoiceDictationSession` 競態**：於 `VoiceDictationSession` 追蹤 `warmUpJob: Job?`，呼叫 `abort()` 與 `close()` 時取消 `warmUpJob` 並將 `WARM` 重置回 `IDLE`，防止快速展開後立即收合導致背景殘留 WebSocket。

#### 4. `FloatingPanelScreen` 與共用 `HoldToSpeakMicButton`

*   自原 `KeyboardScreen` 與 `RemoteDictationActivity` 抽取共用的按住說話脈衝麥克風圓鈕 Composable（`HoldToSpeakMicButton`）。
*   `FloatingPanelScreen` 保留底部圓角外層卡片（頂部左／右圓角）、狀態列（左側狀態／複製確認／可點擊錯誤導引；右側電腦模式、設定與收合鈕）、即時文字預覽、最近 3 筆紀錄（文字預覽 UI 省略＋「複製」按鈕＋「清除」按鈕）與底部置中 `HoldToSpeakMicButton`。移除 `TouchpadSurface`、`TouchpadCursorController`、`Backspace`、`Enter`、`Paste`、`Switch IME` 與 Autofill `InlineSuggestions`。

#### 5. 共用 `RecentTranscriptHistory` 與跨通道互斥

*   將 `RecentTranscriptItem`、`MAX_RECENT_TRANSCRIPTS = 3` 與 `appendRecentTranscript(...)` 抽至 `com.akeyboard.data.RecentTranscriptHistory`（僅做單行正規化、trim、過濾空白與新項目置頂淘汰第 4 筆，不截斷資料層字元長度）。`RemoteDictationViewModel` 於檔案頂層保留 `typealias RecentTranscriptItem` 維持相容。
*   在 `RemoteDictationActivity.onStart()` 檢查若 `FloatingVoiceService.isRunning.value == true` 即發送 `ACTION_STOP` 關閉懸浮服務，確保從任何入口切換至電腦模式均能安全互斥。

#### 6. `SettingsActivity`、`SettingsViewModel`、`SettingsRepository` 與 Manifest 變更

*   **`AndroidManifest.xml`**：移除 `AKeyboardImeService` 與 `res/xml/method.xml`；新增 `SYSTEM_ALERT_WINDOW`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE`、`POST_NOTIFICATIONS`；註冊 `FloatingVoiceService`（`exported="false"`, `foregroundServiceType="microphone"`, `stopWithTask="false"`）。
*   **`SettingsRepository`**：移除 `showSwitchImeKey`、`touchpadStepXDp`、`touchpadStepYDp` 及對應 setter；保留其餘設定。
*   **`SettingsViewModel` / `SettingsActivity`**：移除 IME 狀態／切換鍵盤／觸控板敏感度設定與 `onWindowFocusChanged`；`isSetupComplete` 檢查 `(hasKey, overlayGranted, micGranted)`；頂部新增「懸浮語音視窗」卡片與 `settings_floating_toggle_switch`（未具麥克風或懸浮權限時點擊即引導授權；`ON_RESUME` 若發現權限被撤銷主動停止服務），第 1 節列出 `RECORD_AUDIO`、`SYSTEM_ALERT_WINDOW`（`ACTION_MANAGE_OVERLAY_PERMISSION` 帶 `package:` URI 與 fallback）及非阻擋式 API 33+ `POST_NOTIFICATIONS` 按鈕。
*   **依賴清理**：移除 `androidx.autofill` 依賴。

### 狀態轉換與資源生命週期流程

```text
  [Service Stopped] <----------------------------------------------------+
          |                                                              |
          | Settings 開啟懸浮開關 (RECORD_AUDIO + SYSTEM_ALERT_WINDOW)   | 通知停止 / Settings 關閉 /
          v                                                              | ON_RESUME 權限撤銷 /
  +-----------------------------------+                                  | 進入 RemoteDictationActivity
  | Collapsed (Bubble Icon)           | <--- 點擊收合 / ACTION_OUTSIDE (無錯誤且非錄音) /
  | - AudioRecord 停止                |      ACTION_SCREEN_OFF /
  | - warmUpJob 取消 / WS 關閉        |      onFinal 寫入剪貼簿成功 (自動收合)
  +-------+---------------------------+
          | 點擊懸浮圖示
          v
  +-----------------------------------+
  | Expanded (IDLE / WARM)            | <--- 寫入剪貼簿失敗 (維持展開顯示 ClipboardFailed) /
  | - 顯示最近 3 筆與麥克風按鈕       |      會話失敗 (顯示 Session 錯誤)
  | - warmUp()                        |
  +-------+---------------------------+
          | 按住麥克風 (權限 / 網路 / Key 就緒)
          v
  +-----------------------------------+
  | Recording (KEEP_SCREEN_ON)        |
  | - AudioRecord 收音 + 即時文字     |
  +-------+---------------------------+
          | 放開麥克風 / 達 60 秒上限
          v
  +-----------------------------------+
  | Finalizing (KEEP_SCREEN_ON)       |
  | - 停止 AudioRecord，等待定稿      |
  +-------+---------------------------+
          | 收到 Final / TurnComplete (有暫存文字) -> 寫入最近 3 筆 + 複製剪貼簿 -> 成功收合 / 失敗留存展開
          | Timeout (無文字) / Error -> 結束本次轉錄，保留展開顯示狀態或錯誤
```

### Android 12–17 平台細節與邊界處理

*   **剪貼簿提示去重**：API 33+ 系統於 `setPrimaryClip` 時內建左下角剪貼簿預覽，僅在面板（若仍展開）顯示狀態提示；API 31–32 補顯示短暫 `Toast`。
*   **多語系與 Lint 門檻**：同步更新全部 10 組 `values*` 語系資源（包含刪除廢棄鍵值與重用 `cd_mic_button`），確保 `warningsAsErrors = true` 下無 `MissingTranslation`、`ExtraTranslation`、`UnusedResources` 或 `UnspecifiedRegisterReceiverFlag` 錯誤。

--------------------------------------------------------------------------------

## Alternatives Considered

### Alternative A: 使用 `AccessibilityService` 自動貼入或寫入目標對話框

*   **Pros**：說完放開後不需手動在 Teams / Outlook 點貼上；若採 `ACTION_SET_TEXT` 亦不需覆寫系統剪貼簿。
*   **Cons**：Google Play 無障礙政策限制非輔助用途 App 跨 App 注入文字，上架審查具拒審風險；Android 13 以上側載須手動解除受限設定；Android Work Profile 隔離環境下無法跨區操作；`ACTION_SET_TEXT` 整段覆寫可能干擾 Teams `@提及` span 或編輯器狀態。
*   **Reason for Rejection**：為維持 Google Play 上架合規並避免企業 Work Profile 與受限設定的權限阻礙，改採僅需 `SYSTEM_ALERT_WINDOW` 與 `FOREGROUND_SERVICE_MICROPHONE` 的純剪貼簿寫入方案。

### Alternative B: 保留 Android IME 並新增懸浮語音模式（雙模式並存）

*   **Pros**：一般 App 中仍可使用 `InputConnection` 直寫與觸控板游標。
*   **Cons**：需同時維護兩套獨立生命週期、設定、權限引導與 E2E 測試；若企業 MDM 禁止安裝宣告 `BIND_INPUT_METHOD` 的 App 仍會被攔截。
*   **Reason for Rejection**：產品定位轉為非鍵盤的懸浮語音視窗 App，統一單一懸浮通道並移除系統鍵盤註冊。

### Alternative C: 浮動面板內建本地草稿區（保留觸控板游標、Backspace 與換行鍵）

*   **Pros**：可在複製前於本地組裝並微調多句內容。
*   **Cons**：`TouchpadSurface` 佔用大塊空間，與最近 3 筆清單並存會拉高面板並遮擋 Teams 對話；對單句口述節奏增加複製／清空步驟。
*   **Reason for Rejection**：移除手機端觸控板游標與對外部輸入框無效的 Backspace／Enter／Paste，改採單次定稿自動複製搭配最近 3 筆再複製；Backspace／Enter 保留於電腦藍牙模式。

### Alternative D: 僅使用可拖曳小型錄音氣泡（不展開底部面板）

*   **Pros**：螢幕遮擋面積最小。
*   **Cons**：缺少大面積按住說話容錯區，且無法容納即時轉錄預覽、最近 3 筆再複製清單與錯誤導引。
*   **Reason for Rejection**：需要點擊懸浮圖示後展開底部面板，容納即時預覽與最近 3 筆清單。

### Alternative E: 不使用 `SYSTEM_ALERT_WINDOW`（透過通知／Tile 喚起透明 Dialog Activity）

*   **Pros**：無須申請 `SYSTEM_ALERT_WINDOW` 特殊權限。
*   **Cons**：每次觸發語音皆會強制啟動透明 Activity 搶走 Teams / Outlook 焦點與中斷輸入狀態，且無法維持常駐螢幕邊緣的一鍵入口與即時面板體驗。
*   **Reason for Rejection**：為避免每次說話切換前景視窗與打斷 Teams 對話焦點，維持以 `SYSTEM_ALERT_WINDOW` 實作懸浮氣泡與 `FLAG_NOT_FOCUSABLE` 面板。

--------------------------------------------------------------------------------

## Non-Functional Requirements

*   **Security & Privacy**：語音音訊與轉錄文字（即時預覽與最近 3 筆清單）僅暫存記憶體，服務停止即清空，不寫入磁碟或遠端紀錄；`SettingsActivity` 維持 `FLAG_SECURE`；`FloatingVoiceService` 與 `RemoteDictationActivity` 維持 `exported="false"`。
*   **Performance & Latency**：收合為懸浮圖示、螢幕關閉（`ACTION_SCREEN_OFF`）或啟動電腦模式時立即中止錄音、取消 `warmUpJob` 並關閉 WebSocket。展開面板時（若具備有效 Key 與網路）觸發 `warmUp()` 預熱連線，避免等到按下麥克風才進行 WebSocket 握手（僅開啟檢視最近 3 筆時可能產生一次空轉連線，此為換取低延遲之設計取捨）。
*   **Rollout & Rollback**：升級後 `AKeyboardImeService` 自系統鍵盤清單移除，系統退回裝置預設鍵盤；舊版 DataStore 殘留鍵值將被安全忽略，不影響既有 API Key、模型、語系與藍牙配對記憶。

--------------------------------------------------------------------------------

## Future Improvements

*   **Quick Settings Tile（快速設定方塊）**：待驗證 Android 14+ OEM 從背景 `TileService` 啟動麥克風前景服務之相容性後，評估新增快速設定方塊開關。
*   **自動收合偏好設定**：視實務使用回饋，評估於設定頁新增「定稿複製後維持展開／自動收合」偏好開關。

--------------------------------------------------------------------------------

## Detailed Implementation Plan

本節列出轉型為非 IME 懸浮語音 App 的增量實作階段、完整變更檔案清單及驗證計畫。所有新建 `.kt` 檔案開頭皆須包含 `spotless/copyright.kt` 之兩行版權與 All Rights Reserved 授權檔頭；`SettingsActivity` 保留 `FLAG_SECURE`；`RemoteDictationActivity` 與 `FloatingVoiceService` 維持 `exported="false"`。

### Phasing & Checkpoints

*   **Phase 1（共用資料、會話競態修復與工具函式）**：檔案 #5–#7、#19、#26、#28–#30。檢查點：`:app:testDebugUnitTest` 通過。
*   **Phase 2（懸浮狀態機與共用麥克風元件）**：檔案 #8–#9、#12b、#27、#20（部分 `RemoteDictationActivity` 重用與互斥）。檢查點：`:app:testDebugUnitTest` 通過。
*   **Phase 3（圖示資源、懸浮 UI、視窗宿主與前景服務）**：檔案 #10–#13、#22–#23。檢查點：`:app:assembleDebug` 通過。
*   **Phase 4（移除舊 IME、Manifest/Gradle/Settings 調整與 10 語系同步）**：檔案 #1–#4、#14–#18、#20–#21、#24–#25、#31。檢查點：`:app:spotlessCheck :app:testDebugUnitTest :app:lintDebug` 全數通過。
*   **Phase 5（Maestro E2E 與文件腳本）**：檔案 #32–#36。檢查點：`run_maestro_e2e.ps1` 全數通過。

### Target Files to Create/Modify

#### 建置設定與 Manifest（Config & Manifest）

##### 1. `gradle/libs.versions.toml` (Modify)
*   **Type / Scope**: Gradle Version Catalog
*   **Proposed Changes**: 移除 `androidx-autofill` 函式庫別名。

##### 2. `app/build.gradle.kts` (Modify)
*   **Type / Scope**: App Module Build Script
*   **Proposed Changes**: 移除 `implementation(libs.androidx.autofill)`，維持 `compileSdk = 37`、`minSdk = 31`、`targetSdk = 37` 與 `warningsAsErrors = true`。

##### 3. `app/src/main/AndroidManifest.xml` (Modify)
*   **Type / Scope**: Android App Manifest
*   **Proposed Changes**: 移除 `AKeyboardImeService` 宣告；新增 `SYSTEM_ALERT_WINDOW`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE`、`POST_NOTIFICATIONS` 權限；註冊 `<service android:name=".floating.FloatingVoiceService" android:exported="false" android:foregroundServiceType="microphone" android:stopWithTask="false" />`；維持 `SettingsActivity` 與 `RemoteDictationActivity (exported="false")`。

##### 4. `app/src/main/res/xml/method.xml` (Delete)
*   **Type / Scope**: IME Configuration XML
*   **Proposed Changes**: 刪除整個檔案。

#### 共用資料、會話與工具層（Data, Session & Utilities）

##### 5. `app/src/main/java/com/akeyboard/data/RecentTranscriptHistory.kt` (Create)
*   **Type / Scope**: Kotlin Data & History Helper
*   **Proposed Changes**: 定義頂層 `data class RecentTranscriptItem(val id: Long, val text: String)`、`const val MAX_RECENT_TRANSCRIPTS = 3` 及 `fun appendRecentTranscript(current, nextId, text, maxItems = MAX_RECENT_TRANSCRIPTS)`（經 `VoiceDictationSession.sanitizeSingleLine` 正規化換行並修剪前後空白，空白忽略，新項目置於 index 0 且 `.take(maxItems)` 移除最舊項目，不截斷字元長度）。

##### 6. `app/src/main/java/com/akeyboard/data/SettingsRepository.kt` (Modify)
*   **Type / Scope**: Preferences DataStore Repository
*   **Proposed Changes**: 自 `UserSettings` 與 `SettingsRepository` 移除 `showSwitchImeKey`、`touchpadStepXDp`、`touchpadStepYDp`、`DEFAULT_STEP_*`、`MIN_STEP_DP`、`MAX_STEP_DP`、對應 setter 及 Preference keys；保留其餘設定欄位。

##### 7. `app/src/main/java/com/akeyboard/util/SystemChecks.kt` (Modify)
*   **Type / Scope**: Android Context Extension Helpers
*   **Proposed Changes**: 新增 `Context.canDrawOverlays(): Boolean`（封裝 `Settings.canDrawOverlays(this)`）與 `Context.copyTextToClipboard(label: String, text: String): Boolean`（若 `text.isEmpty()` 回傳 `false`；寫入 `ClipData.newPlainText(label, text)`，捕捉 `RuntimeException` 回傳 `false`）。保留現有 `hasPermission`、`isNetworkAvailable`、`openExternalUrl`、`readClipboardText`。

##### 7b. `app/src/main/java/com/akeyboard/live/VoiceDictationSession.kt` (Modify)
*   **Type / Scope**: Shared Voice Dictation Session
*   **Proposed Changes**: 新增 `private var warmUpJob: Job? = null`；於 `warmUp()` 取消前一個 `warmUpJob` 並記錄新協程；於 `abort()` 與 `close()` 取消 `warmUpJob` 並於 `phase != VoiceSessionPhase.IDLE` 時重設回 `IDLE`，消除快速收合造成背景殘留 WebSocket 與狀態卡在 `WARM` 的競態。

#### 懸浮語音核心與共用 UI（`com.akeyboard.floating` & `com.akeyboard.ui`）

##### 8. `app/src/main/java/com/akeyboard/floating/FloatingUiState.kt` (Create)
*   **Type / Scope**: Kotlin UI State & Error Schema
*   **Proposed Changes**: 直接重用 `VoiceSessionPhase` 與 `VoiceSessionError`，定義 `sealed interface FloatingError { data class Session(val error: VoiceSessionError) : FloatingError; data object ClipboardFailed : FloatingError }` 及 `data class FloatingUiState`（預設 `isExpanded = false`, `phase = VoiceSessionPhase.IDLE`, `interimText = ""`, `recentTranscripts = emptyList()`, `copiedNoticeVisible = false`, `error = null`，含衍生屬性 `keepScreenOn`）。

##### 9. `app/src/main/java/com/akeyboard/floating/FloatingVoiceController.kt` (Create)
*   **Type / Scope**: Pure Kotlin State Machine
*   **Proposed Changes**:
    *   定義介面 `FloatingVoiceSessionPort`（`warmUp()`, `onMicPressed()`, `onMicReleased()`, `abort()`, `resetPhaseToIdle()`, `closeLiveClient()`）解除對具體類別 `VoiceDictationSession` 的直接依賴。
    *   僅輸出單向 `uiState: StateFlow<FloatingUiState>`（無雙向視窗回呼）；注入 `sessionPort`、`copyToClipboard: (String) -> Boolean` 與 `onClipboardCopied: () -> Unit`。
    *   提供 `expand()`, `collapse()`, `onMicPressed()`, `onMicReleased()`, `copyRecent(item)`, `clearRecent()`, `clearError()` 及供 `VoiceDictationSession` 回呼的 `onSessionPhaseChanged`, `onSessionInterim`, `onSessionFinal`, `onSessionFinishComposing`, `onSessionError`。
    *   `onSessionFinal(text)` 清理後加入 `RecentTranscriptHistory` 並呼叫 `copyToClipboard`：成功則觸發 `onClipboardCopied()` 並自動呼叫 `collapse()` 收合回懸浮氣泡；失敗則維持展開、保留紀錄、清除 `copiedNoticeVisible` 並設定 `FloatingError.ClipboardFailed`。`onMicPressed()` 清除 `error` 與 `copiedNoticeVisible`；`onSessionFinal`/`onSessionError`/`onSessionFinishComposing` 清空 `interimText`。

##### 10. `app/src/main/java/com/akeyboard/floating/FloatingOverlayWindow.kt` (Create)
*   **Type / Scope**: Android `WindowManager` Overlay Host
*   **Proposed Changes**:
    *   提供 `render(state: FloatingUiState)`、`onConfigurationChanged()` 與 `destroy()`。
    *   所有 `ComposeView` 皆使用 `ViewCompositionStrategy.DisposeOnDetachedFromWindow`，並在 `addView` 前設定 `setViewTreeLifecycleOwner` 與 `setViewTreeSavedStateRegistryOwner`。
    *   共用 `LayoutParams`：`TYPE_APPLICATION_OVERLAY`、`PixelFormat.TRANSLUCENT`、`layoutInDisplayCutoutMode = SHORT_EDGES`、`fitInsetsTypes = 0`。
    *   氣泡外層 `FrameLayout`：`WRAP_CONTENT × WRAP_CONTENT`、`Gravity.TOP or Gravity.START`、`FLAG_NOT_FOCUSABLE`，使用 `event.rawX`/`rawY` 與 `scaledTouchSlop` 處理拖曳與點擊、放開水平吸附左右邊緣（夾緊至 `currentWindowMetrics` 安全邊界）並設置 `systemGestureExclusionRects`。
    *   面板外層 `FrameLayout`：`MATCH_PARENT × WRAP_CONTENT`、`Gravity.BOTTOM`、`FLAG_NOT_FOCUSABLE or FLAG_WATCH_OUTSIDE_TOUCH`，於 `dispatchTouchEvent` 攔截 `ACTION_OUTSIDE` 並在非錄音／非定稿／無錯誤時收合。`keepScreenOn` 依 `state.keepScreenOn` 透過 `updateViewLayout` 更新。所有 `WindowManager` 操作皆包覆異常防護。

##### 11. `app/src/main/java/com/akeyboard/floating/FloatingVoiceService.kt` (Create)
*   **Type / Scope**: Android Foreground Service (`microphone`)
*   **Proposed Changes**:
    *   繼承 `androidx.lifecycle.LifecycleService()` 並實作 `SavedStateRegistryOwner`；於 `companion object` 定義 `ACTION_START`, `ACTION_STOP`, `ACTION_COLLAPSE`, `NOTIFICATION_CHANNEL_ID = "floating_voice_service"`, `NOTIFICATION_ID = 1001`、唯讀 `isRunning: StateFlow<Boolean>` 及靜態方法 `start(context): Boolean`（先檢查權限並 `try-catch` `startForegroundService`）、`stop(context)`（走 `startService`）、`collapse(context)`（走 `startService`）。
    *   `onStartCommand` 處理 `ACTION_STOP`、`ACTION_COLLAPSE` 與 `ACTION_START`/`null`（使用 `ServiceCompat.startForeground` 與 `FOREGROUND_SERVICE_TYPE_MICROPHONE`，捕獲例外安全 `stopSelf()`，回傳 `START_NOT_STICKY`）。
    *   建立 `IMPORTANCE_LOW` 通知頻道與常駐通知（`ic_mic`、點擊開啟 `SettingsActivity`、`FLAG_IMMUTABLE` 與停止動作按鈕）；以 `ContextCompat.registerReceiver(..., ContextCompat.RECEIVER_NOT_EXPORTED)` 註冊 `ACTION_SCREEN_OFF` 強制收合；觀察 `controller.uiState` 呼叫 `overlayWindow.render(state)`；啟動 Activity 時先 `collapse()` 並加 `FLAG_ACTIVITY_NEW_TASK` 與 `try-catch`；API 31–32 複製成功補顯示 `Toast`。

##### 12. `app/src/main/java/com/akeyboard/ui/FloatingBubbleIcon.kt` (Create)
*   **Type / Scope**: Jetpack Compose Overlay Bubble UI
*   **Proposed Changes**: `56.dp` 圓形 Material 3 主色按鈕＋`ic_mic`，根節點啟用 `testTagsAsResourceId = true` 並標註 `testTag("floating_bubble_btn")`。

##### 12b. `app/src/main/java/com/akeyboard/ui/HoldToSpeakMicButton.kt` (Create)
*   **Type / Scope**: Shared Hold-to-Speak Mic Button Composable
*   **Proposed Changes**: 抽取自原 `KeyboardScreen` 與 `RemoteDictationActivity` 共用的按住說話圓鈕與脈衝放大動畫（支援 `isRecording`、`isFinalizing`、`enabled`、`buttonSize`、`testTag` 與 `contentDescription`）。

##### 13. `app/src/main/java/com/akeyboard/ui/FloatingPanelScreen.kt` (Create)
*   **Type / Scope**: Jetpack Compose Floating Panel UI
*   **Proposed Changes**: 底部圓角卡片（`RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)`、置中 `widthIn(max = 520.dp)`、`navigationBars` + `displayCutout` insets），根節點設 `testTagsAsResourceId = true` 與 `testTag("floating_panel_root")`；狀態列含 `floating_status_text`（對應 `VoiceSessionError` + `ClipboardFailed`，可點擊錯誤：`NO_KEY`, `INVALID_KEY`, `NO_PERMISSION`, `REGION_NOT_SUPPORTED`）、`floating_pc_remote_btn`、`floating_settings_btn`、`floating_collapse_btn`；中段為 `floating_interim_text` 與最近 3 筆清單（`floating_recent_item_0..2`、`floating_recent_copy_btn_0..2`、`floating_recent_clear_btn`）；底部置中 `HoldToSpeakMicButton`（`testTag = "floating_mic_btn"`，重用 `R.string.cd_mic_button`）。

#### 舊 IME 與觸控板元件（Legacy IME & Touchpad）

##### 14–18. Delete Legacy IME & Touchpad Files
*   `app/src/main/java/com/akeyboard/ime/AKeyboardImeService.kt` (Delete)
*   `app/src/main/java/com/akeyboard/ime/ImeState.kt` (Delete)
*   `app/src/main/java/com/akeyboard/ime/TouchpadCursorController.kt` (Delete)
*   `app/src/main/java/com/akeyboard/ui/KeyboardScreen.kt` (Delete)
*   `app/src/main/java/com/akeyboard/ui/TouchpadSurface.kt` (Delete)

#### 電腦藍牙模式與設定頁（Remote & Settings）

##### 19. `app/src/main/java/com/akeyboard/remote/RemoteDictationViewModel.kt` (Modify)
*   **Type / Scope**: PC Remote Dictation ViewModel
*   **Proposed Changes**: 於檔案頂層保留 `typealias RecentTranscriptItem = com.akeyboard.data.RecentTranscriptItem`（合法 Kotlin 頂層別名，保持呼叫端與測試相容），並於 `companion object` 委派 `MAX_RECENT_TRANSCRIPTS` 與 `appendRecentTranscript` 至 `com.akeyboard.data`。

##### 19b. `app/src/main/java/com/akeyboard/remote/RemoteDictationActivity.kt` (Modify)
*   **Type / Scope**: PC Remote Dictation UI & Lifecycle
*   **Proposed Changes**: 改用共用 `HoldToSpeakMicButton`；於 `ON_START`（或 `onStart()`）檢查 `FloatingVoiceService.isRunning.value` 若為 `true` 即呼叫 `FloatingVoiceService.stop(context)`，保證從任何入口進入電腦模式皆與懸浮端互斥。

##### 20. `app/src/main/java/com/akeyboard/settings/SettingsViewModel.kt` (Modify)
*   **Type / Scope**: Settings ViewModel
*   **Proposed Changes**: 移除 `isImeEnabled`、`isImeSelected`、`refreshImeStatus`、`setShowSwitchImeKey`、`setStepXDp`、`setStepYDp` 及 `parseDefaultImePackage`。

##### 21. `app/src/main/java/com/akeyboard/settings/SettingsActivity.kt` (Modify)
*   **Type / Scope**: Settings & Onboarding UI
*   **Proposed Changes**:
    *   保留 `FLAG_SECURE`、揭露頁、API Key、模型、語系、智慧模式、用量、更新、診斷與法律資訊；移除 `InputMethodManager`、`refreshSystemImeStatus`、`onWindowFocusChanged` 與第 5 節觸控板／切換鍵盤區塊。
    *   `isSetupComplete(hasKey, overlayGranted, micGranted)` 與 `SetupChecklistCard` 第 2 步改為 `setup_step_overlay`。
    *   頂部（電腦模式按鈕下方）新增「懸浮語音視窗」卡片與開關 `settings_floating_toggle_switch`（綁定 `FloatingVoiceService.isRunning`；點擊開啟若缺 `RECORD_AUDIO` 則請求麥克風權限，若缺 `SYSTEM_ALERT_WINDOW` 則開啟授權設定頁，皆具足時啟動服務）；第 1 節列出 `settings_mic_status`、`settings_overlay_status` + `settings_grant_overlay_btn`（`ACTION_MANAGE_OVERLAY_PERMISSION` 帶 `package:` URI 與 `ACTION_APPLICATION_DETAILS_SETTINGS` fallback）及 API 33+ 非阻擋 `settings_notification_status` + `settings_grant_notification_btn`（含系統通知設定 fallback）。於 `ON_RESUME` 重新偵測權限，若服務運行中卻遭撤銷任一必要權限即呼叫 `FloatingVoiceService.stop(context)`。

#### 資源與多語系（Drawables & Strings）

##### 22. `app/src/main/res/drawable/ic_language.xml`, `ic_search.xml`, `ic_send.xml`, `ic_arrow_forward.xml` (Delete)
*   **Proposed Changes**: 刪除 4 個無用向量圖示（`ic_mic.xml` 保留予 `FloatingBubbleIcon`、`HoldToSpeakMicButton` 及 `RemoteDictationActivity` 使用）。

##### 23. `app/src/main/res/drawable/ic_close.xml`, `ic_copy.xml`, `ic_computer.xml` (Create)
*   **Proposed Changes**: 依既有 `24dp` / `viewport 24` / `#000000` 規格新增 3 個向量圖示。

##### 24. `app/src/main/res/values/strings.xml` 及 9 個翻譯語系 `values-{de,es,fr,in,ja,ko,pt-rBR,zh-rCN,zh-rTW}/strings.xml` (Modify)
*   **Proposed Changes**:
    *   從**全部 10 組語系檔案**同步移除 19 個舊 IME/觸控板鍵值（防 `ExtraTranslation` 與 `UnusedResources`）。
    *   保留 `cd_mic_button`、`btn_paste`、`remote_*`；將原第 6–8 節標題調整為第 5–7 節；更新 `disclosure_body`。
    *   於全部 10 組語系新增並對齊懸浮模式鍵值：`floating_card_title`、`floating_card_desc`、`floating_toggle_label`、`floating_copied_status`、`floating_recent_label`、`floating_btn_copy`、`floating_btn_clear`、`cd_floating_bubble`、`cd_floating_collapse`、`cd_floating_pc_remote`、`err_clipboard_failed`、`setup_step_overlay`、`perm_overlay_granted`、`perm_overlay_missing`、`btn_grant_overlay`、`perm_notification_granted`、`perm_notification_missing`、`btn_grant_notification`、`floating_notif_channel_name`、`floating_notif_title`、`floating_notif_text`、`floating_notif_stop`。

#### 單元測試、Maestro E2E 與文件（Tests & Docs）

##### 25–27. Delete Legacy IME Unit Tests
*   `app/src/test/java/com/akeyboard/ime/ImeActionResolverTest.kt` (Delete)
*   `app/src/test/java/com/akeyboard/ime/TouchpadCursorControllerTest.kt` (Delete)
*   `app/src/test/java/com/akeyboard/settings/SettingsImeStatusTest.kt` (Delete)

##### 28. `app/src/test/java/com/akeyboard/floating/FloatingVoiceControllerTest.kt` (Create)
*   **Proposed Changes**: 以假 `FloatingVoiceSessionPort` 驗證展開預熱、收合中止、`keepScreenOn`、定稿寫入剪貼簿＋自動收合＋最近 3 筆 FIFO、剪貼簿失敗維持展開並保留歷史、再複製與清除。

##### 29. `app/src/test/java/com/akeyboard/data/RecentTranscriptHistoryTest.kt` (Create)
*   **Proposed Changes**: 驗證單行正規化、trim、空白忽略、新項目置頂與上限 3 筆淘汰。

##### 30. `app/src/test/java/com/akeyboard/data/SettingsRepositoryTest.kt` (Modify)
*   **Proposed Changes**: 新增讀取舊版 `show_switch_ime_key`、`touchpad_step_x_dp`、`touchpad_step_y_dp` DataStore 鍵值之相容測試。

##### 30b. `app/src/test/java/com/akeyboard/live/VoiceDictationSessionTest.kt` (Modify)
*   **Proposed Changes**: 新增測試驗證 `abort()` 取消進行中的 `warmUp()` 並將 `WARM` 重置為 `IDLE`。

##### 31. `app/src/test/java/com/akeyboard/settings/SetupChecklistTest.kt` (Modify)
*   **Proposed Changes**: 改測新版 `isSetupComplete(hasKey, overlayGranted, micGranted)` 真值表。

##### 32. `.maestro/01_onboarding_and_settings.yaml` (Modify)
*   **Proposed Changes**: 替換舊 IME 標籤為 `settings_overlay_status` 與 `settings_floating_toggle_switch`。

##### 33. `.maestro/04_api_key_onboarding.yaml` (Modify)
*   **Proposed Changes**: 第 14 行 `setup_step_keyboard` 改為 `setup_step_overlay`。

##### 34. `.maestro/06_floating_overlay.yaml` (Create) & `.agents/scripts/run_maestro_e2e.ps1` (Modify)
*   **Proposed Changes**: `run_maestro_e2e.ps1` 依序執行 `.maestro/*.yaml`，於執行 `06_floating_overlay.yaml` 前清理 App 並透過 `adb shell pm grant ... RECORD_AUDIO`、`POST_NOTIFICATIONS` 及 `adb shell appops set com.max97k.akeyboard SYSTEM_ALERT_WINDOW allow` 預授權；`06_floating_overlay.yaml` 驗證開啟開關顯示 `floating_bubble_btn`、展開 `floating_panel_root` 內各元件、收合回氣泡及關閉開關清除氣泡（無真實音訊／網路呼叫）。

##### 35. `PRIVACY.md`, `docs/privacy.html`, `README.md`, `README_zh.md`, `docs/play-store-checklist.md` (Modify)
*   **Proposed Changes**: 更新為非 IME 懸浮語音視窗與 Windows 藍牙橋接架構，更新權限說明表與 Play 檢核項目。

##### 36. `tools/capture_play_store_screenshots.py` (Modify)
*   **Proposed Changes**: 移除過時的 `adb shell ime enable/set` 指令，改以 `appops set ... SYSTEM_ALERT_WINDOW allow` 啟動懸浮語音面板擷取商店截圖。

### Verification Plan

*   **Compilation, Formatting, Unit Tests & Lint**：
    `.\gradlew.bat :app:spotlessCheck :app:testDebugUnitTest :app:lintDebug --console=plain`
*   **Headless Emulator + Maestro E2E**：
    `powershell -NoProfile -ExecutionPolicy Bypass -File .agents/scripts/run_maestro_e2e.ps1`
*   **Physical Device Verification**：
    實測懸浮圖示拖曳吸附、展開面板點擊外部收合、定稿複製後自動收合貼進 Teams/Outlook、鎖屏中止連線及 `RemoteDictationActivity` 藍牙重傳。
