# AirVision 偵測（AirVisionProbe）

偵測 ASUS AirVision M1 接上 Android 手機（目標裝置 Samsung Galaxy Z Fold8 Ultra）時，
Android 能否讀到眼鏡的 USB 裝置與可能的 IMU／頭部方向資料。
這是「懸浮／3DoF 畫面固定」功能的第一步：先確認資料通道存在，再談渲染。

- 原生 Java、零第三方相依（不用 AndroidX）
- package：`tw.lin.airvisionprobe`，minSdk 26，target/compile SDK 34
- 無網路權限；宣告 `android.hardware.usb.host`（required=false）
- 未宣告 `USB_DEVICE_ATTACHED` intent-filter，避免插上眼鏡時強制跳出 App

## 功能

1. **掃描**：列出 `UsbManager` 所有裝置（deviceName、VID/PID hex、ASUS VID `0x0B05` 特別標示、
   manufacturer/product/serial、device class/subclass/protocol），以及每個 interface
   （id/class/subclass/protocol/alternate setting）與 endpoint
   （address/方向/type/maxPacketSize/interval）。
2. **顯示器**：列出 `DisplayManager` 所有 display（id、name、解析度、支援 modes/refresh rate、
   flags、是否 presentation）。
3. **請求權限並讀取**：對選定裝置（自動優先 ASUS）`requestPermission`；授權後 `openDevice`，
   dump `getRawDescriptors` 完整 hex；只 claim HID（class 3）與 vendor-specific（class 255）
   interface（不 claim audio/video，避免干擾影音）；對 HID interface 以
   `controlTransfer` 讀 HID report descriptor（GET_DESCRIPTOR，descriptor type `0x22`）。
4. **記錄模式**：背景執行緒輪詢 interrupt/bulk IN endpoint（`bulkTransfer` timeout 100ms），
   統計每個 endpoint 的封包數、bytes、長度範圍、每個 byte 位置的 min/max/不同值數量，
   保留前 2000 筆原始封包樣本（時間戳、長度、hex），即時顯示封包計數。
5. **報告**：完整文字報告（手機型號、Android 版本、裝置/介面/端點、descriptors、
   HID report descriptor、封包統計與樣本、display 資訊），可複製到剪貼簿或以
   `ACTION_SEND` 分享。
6. **外接螢幕測試**：在 presentation display 顯示格線、中央十字、解析度與時間，
   驗證 Presentation API；找不到外接螢幕會提示可能 DeX 影響。
7. 監聽 USB attach/detach 與權限結果 broadcast，自動刷新清單並寫入 log。
   所有錯誤顯示在畫面 log；停止記錄/離開時正確 release interface 並 close connection。

## 建置方式

工具放在 `~/workspace/tools/`：

- Temurin JDK 17（`jdk17/`）
- Android SDK（`android-sdk/`）：platforms/android-34、build-tools/34.0.0、
  cmdline-tools/latest

注意：此 VM 的 egress proxy 會讓 `sdkmanager` 的 Java HTTPS tunneling 失敗，
platform 與 build-tools 是直接從 `https://dl.google.com/android/repository/`
下載 zip（`platform-34-ext7_r03.zip`、`build-tools_r34-linux.zip`）解壓安裝的。

建置（手動 aapt2 → javac → d8 → zipalign → apksigner，無 Gradle）：

```bash
~/workspace/airvision-probe/build.sh
# 產出 ~/workspace/your_files/airvision-probe/AirVisionProbe.apk（debug 簽名）
```

`debug.keystore` 留在專案目錄（密碼 `android`），不要交付給使用者。
可用環境變數 `TOOLS`、`JAVA_HOME`、`ANDROID_HOME`、`OUT`、`KEYSTORE` 覆寫路徑。

## 偵測結果判讀方法

- **掃描不到任何 USB 裝置**：眼鏡可能只以 DisplayPort 顯示器身分出現，USB data 通道
  沒有暴露給手機（或線材不支援資料、DeX 佔用、眼鏡未供電）。先換原廠線、關 DeX 再試；
  若仍無裝置，手機端 App 無法取得 IMU，懸浮功能需另尋方案（例如外接感測器）。
- **有 ASUS 裝置但只有 audio/video interface**：同上，IMU 資料沒有開放。
- **有 HID 或 vendor-specific interface，且記錄時有封包**：好消息。看封包統計：
  - 封包頻率穩定（例如每 5–20ms 一包）、長度固定 → 很像 IMU 串流。
  - 轉頭時某些 byte 位置的 min/max 範圍大、不同值多 → 那些位置可能是
    陀螺儀/加速度計/四元數資料；靜止時應幾乎不變，可對照樣本時間戳判讀。
  - 只有點觸控板時才有封包 → 那是觸控板事件，不是 IMU。
- **HID report descriptor** 能讀到的話，裡面會宣告 report 的欄位用途與位元長度，
  是解碼 IMU 格式的關鍵，一併傳回分析。
- **外接螢幕測試圖能在眼鏡看到**：Presentation API 可用，之後懸浮版可用它輸出
  反向位移的畫面；看不到則先處理 DeX/鏡像模式問題。

## 已知限制

- 未經真機驗證（建置環境無實體手機與眼鏡）。
- 只讀 HID/vendor interface 的 IN endpoint；若 IMU 需要先送 vendor command 才開始
  串流，本 App 記錄不到封包，需依 descriptors 再做第二版主動探測。
- 報告樣本上限 2000 筆；長時間記錄統計仍完整，樣本只保留前段。

## v1 真機實測結果（2026-12-24，SM-F9760 / Android 17 API 37）

- USB 裝置 1 個：VID `0x0B05` PID `0x1B3C`，product `ASUS AirVision M1`，
  manufacturer `STMicroelectronics`，deviceClass 239 (MISC) subclass 2 protocol 1，
  interfaceCount 5，hasPermission=true（序號不記錄於此）。
- interface 0：HID subclass 0 protocol 0，endpoint `0x82` IN interrupt max64、
  `0x02` OUT interrupt max64；raw descriptor 中 HID report descriptor 長度 39 bytes。
  這是最可能的 IMU／控制通道。
- interface 1/2：audio（alt setting 含 isochronous IN `0x81`）。
- interface 3：HID boot mouse（subclass 1 protocol 2），endpoint `0x83` IN interrupt
  max4；HID report descriptor 長度 23 bytes，疑似觸控板。
- Display：內建 1080x2520；外接 `M1` 1920x1080@60、presentation=true。顯示端正常。
- v1 問題：報告只有「(沒有 HID interface，或 claim 失敗)」且封包總數 0。
  原因判讀：v1 用 `claimInterface(iface, false)`，很可能因 Android kernel HID
  driver 已佔用而失敗，且 claim 結果只寫畫面 log、沒進報告，無法判讀。

## v2（versionCode 2 / versionName 1.1）改進與判讀

- Force claim：interface 0 先 `claimInterface(false)`，失敗再 `claimInterface(true)`
  強制接管，兩段結果都進報告；interface 3（觸控板）第二階段才 claim，
  claim 前畫面提示滑鼠功能暫時失效；audio 不 claim。
- 報告完整性：完整操作 log、每次 claim 結果、所有 controlTransfer 請求與回傳碼、
  讀取執行緒啟停、timeout/錯誤計數都進報告；序號遮罩（只留末 2 碼）。
- HID report descriptor：讀取完整 hex 並解析 usage page/usage/report ID/
  input/output/feature 的 bit size×count；依宣告的 report ID 嘗試標準
  GET_REPORT（input/feature），另嘗試 SET_IDLE(0)、SET_PROTOCOL(report)。
  不送 vendor 指令、不寫 OUT endpoint、不改眼鏡設定。
- 一鍵自動測試：掃描 → 權限 → claim interface 0 → 讀 descriptor →
  分段記錄 endpoint `0x82`（靜止 3s／左右轉頭 5s／上下點頭 5s／點觸控板 3s）→
  觸控板階段（靜止 2s／操作觸控板 6s）→ 釋放 → 分享報告。
  統計含總計與分段（封包數、bytes、長度分布、每 byte min/max/不同值數、
  timeout/錯誤），樣本上限 3000 筆並標時間與段落。
- 判讀：
  - `0x82` 有連續封包，且「左右轉頭/上下點頭」段落某些 byte 變化明顯大於
    「靜止」段落 → IMU 通道打通，下一步解碼格式做懸浮渲染。
  - claim 成功、descriptor 可讀，但零封包（只有 timeout）→ 眼鏡需要 vendor
    啟動指令才串流 IMU，下一步分析 Windows AirVision App 協定
    （例如在 Windows 上抓 USB 封包比對）。
  - force claim 仍失敗 → 看報告中的例外/回傳，評估是否需 root 或其他通道。
  - 只有 `0x83` 在操作觸控板段落有封包 → 那是觸控板事件，不是 IMU。

## v3 懸浮原型（versionCode 3 / versionName 3.0 懸浮原型）

依 v2 實測解碼格式（interface 0、endpoint 0x82、64-byte、byte 8=0x02、
LE float32：12/16/20 陀螺 mdps、24/28/32 加速度 m/s²、36/40/44 磁力計）實作：
只 force claim interface 0（不 claim 觸控板 interface 3、不寫 OUT endpoint），
背景執行緒讀封包，靜止 2 秒校準陀螺偏差，陀螺積分＋加速度互補修正 pitch/roll
（yaw 純陀螺，磁力計僅顯示），Presentation API 投到 M1 1920×1080，
虛擬畫布（格線＋中央 1280×720 框＋十字）依 yaw/pitch 反向平移（34 px/deg、gain 可調、
平滑＋clamp）。預設軸向假設（未實機驗證）：X=右、Y=上、Z=朝向眼睛，
pitch=+gx、yaw(右)=-gy、roll(右)=-gz；UI 提供左右/上下反轉、gain、加速度修正開關。
APK 直接輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v3.apk`
（`OUT=... ./build.sh`），同目錄附安裝與實測說明。

## v4 懸浮原型（versionCode 4 / versionName 4.0 懸浮原型）

v3 真機實測（2026-12-24）：連接、force claim、封包讀取與 Presentation 投影成功
（138,890 封包、無效 0、錯誤 0，display id=7 1920×1080），但使用者把左右/上下
反轉都打開、多次置中，log pitchRef 約 ±85~89°，校準 bias gx=-11.549 dps
（gy=0.084、gz=1.944，samples=1994），顯示 v3 軸向假設錯誤且校準期間可能有移動。
截圖加速度 (-0.34, 4.33, -8.82)，v2 靜止約 (-0.17, 6.0, -7.94)：主導 -Z、次要 +Y，
推測 yaw 軸=gz、pitch 軸=gx、roll 軸=gy，但不靠猜測。

v4 修正：
- 軸向自動偵測精靈：校準後依序引導「向右轉頭再轉回」「低頭再抬頭」（各 3 秒，
  前有 2 秒準備倒數，最後 1.5 秒看正前方校正中心），提示同時顯示在手機與眼鏡
  畫面中央，偵測期間凍結平移。每段記錄三軸陀螺（扣 bias）RMS 與累積積分極值；
  以正規化 RMS 份額聯合指派 yaw/pitch 軸（兩軸不同），符號由 directed 動作的
  積分極值方向判定（向右轉先行→yaw 符號；低頭先行→pitch 符號），roll 符號由
  右手座標系（pitch/roll/yaw 方向向量 left×forward=down）推導。RMS < 4 dps
  判定訊號太弱、保留原軸向並提示重測。反轉開關保留為手動覆寫（切換自動置中）。
- 靜止校準品質檢查：2 秒期間任一軸 |mean| > 2 dps、mean|gyro| > 2 dps 或
  sd > 5 dps 判定失敗，整段丟棄不存 bias、提示並自動重試；bias 與品質
  （mean/mean|g|/sd）顯示在 UI 與 log。
- pitch/roll 絕對角：改以置中/精靈結尾捕捉的重力向量為基準，
  accAngle(axis)=循環 atan2(a_j,a_k)（其時間導數 = +g_axis，對任何偵測軸向
  都與陀螺率一致），互補修正目標為 pitchRef/rollRef 加上相對重力角差，
  正常平視 pitch ≈ 0°，不再出現 pitchRef≈90°。加速度修正預設開、可關閉比較。
- 保留 v3：只 force claim interface 0、只讀 endpoint 0x82、不 claim interface 3、
  不寫 OUT；Presentation 投影、虛擬畫布反向平移、gain、反轉開關、重新置中、
  手機預覽與即時數值、USB 拔除與找不到 display 提示。UI 顯示軸向指派、bias、
  校準品質、相對 yaw/pitch 與 pitchRef，方便截圖回報。

預設（偵測前）猜測：yaw=gz(+1)、pitch=gx(+1)、roll=gy(+1)。
APK 輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v4.apk`，
同目錄附安裝與實測說明。尚未實機驗證：偵測結果、漂移、延遲、修正效果。

## v5 懸浮螢幕（versionCode 5 / versionName 5.0 懸浮螢幕）

v4 真機驗證成功（2026-12-24）：軸向偵測 yaw=gy(+1)、pitch=gx(-1)、roll=gz(+1)，
校準品質檢查攔下移動中的校準後 bias 正常（gx 0.28/gy -0.53/gz -0.09 dps），
使用者佩戴重新置中後確認綠框移動方向正確、像固定在空中。

v5 實用版：
- 預設軸向直接用已驗證值，連接後只靜止校準 2 秒（保留品質檢查/自動重試），
  精靈保留為「重新偵測軸向」備用；軸向、gain、反轉、加速度修正、畫面大小
  以 SharedPreferences 保存。
- MediaProjection 擷取手機主螢幕投到眼鏡虛擬畫布，沿用 v4 姿態融合反向平移
  （34 px/deg、gain、低通、clamp）。擷取路徑：VirtualDisplay → ImageReader
  （RGBA、最大邊 1280、節流約 30 fps、背景執行緒轉 Bitmap）→ 既有 Canvas
  繪製。選 ImageReader 而非 SurfaceTexture/TextureView：平移/縮放語意可預測、
  擷取不受 Presentation 關閉/重建影響、手機預覽不畫擷取畫面避免遞迴鏡像。
- Android 14+ 規範：授權 token 單次使用；先啟動 mediaProjection 前景服務
  （CaptureService，manifest 宣告 foregroundServiceType 與
  FOREGROUND_SERVICE / FOREGROUND_SERVICE_MEDIA_PROJECTION 權限）再
  createVirtualDisplay；registerCallback 在 createVirtualDisplay 之前；
  onStop 時釋放 VirtualDisplay/ImageReader/服務；onCapturedContentResize
  處理展開/旋轉的尺寸變化。API 34+ 用
  MediaProjectionConfig.createConfigForDefaultDisplay() 只擷取主螢幕，
  避免抓到眼鏡 Presentation 造成無限鏡像。
- 未擷取時眼鏡顯示 v4 測試框（fallback）；懸浮畫面大小滑桿 50%–120%
  （以 1280×720 虛擬框為基準等比縮放、置中）。
- 保留：只 force claim interface 0、只讀 endpoint 0x82、不 claim interface 3、
  不寫 OUT；重新置中、反轉、gain、加速度修正、USB/display 移除處理。

APK 輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v5.apk`，
同目錄附安裝與使用說明。尚未實機驗證：擷取授權流程、延遲、效能/發熱、
展開/旋轉 resize；DRM 內容黑屏為系統正常限制。

## v6 懸浮螢幕（versionCode 6 / versionName 6.0 懸浮螢幕）

v5 真機驗證成功（2026-12-24）：使用者回報功能符合要求，但希望手機螢幕外
的位置透明。M1 為 micro-OLED，純黑像素不發光即看穿透明。

v6 變更：
- 「透明背景」開關（預設開、SharedPreferences 保存）：擷取模式下眼鏡
  Presentation 畫布填純黑 `Color.BLACK`（0xFF000000），不畫格線/HUD/文字，
  只畫擷取 bitmap（依 yaw/pitch 反向平移、大小滑桿、clamp 沿用 v5）；
  擷取已啟動但尚無畫面時眼鏡保持全黑。關閉時回到 v5 格線背景。
  Presentation window 背景與 FloatView 底色同設純黑，避免切換閃爍非黑底。
- 「畫面邊框」開關（預設關、保存）：開啟才在擷取畫面四周畫細綠框，
  關閉完全無邊框（v5 原本固定畫綠框）。
- 未擷取 fallback：透明開時只留中央測試框＋十字於黑底（無格線/文字）；
  軸向精靈期間維持格線＋HUD＋大字提示可讀，結束自動回透明；
  透明模式校準提示只顯示在手機 UI。
- 手機預覽同步反映透明/格線模式，透明區以深灰（rgb 48,48,48）示意，
  UI 文字註明眼鏡上該區為透明看穿。
- 其餘 v5 功能全保留：靜止校準品質檢查、已驗證軸向預設、重新置中、
  gain/大小滑桿、反轉、加速度修正、MediaProjection 與前景服務、
  只 force claim interface 0、只讀 endpoint 0x82、不 claim interface 3、
  不寫 OUT。

APK 輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v6.apk`，
同目錄附安裝與使用說明。尚未實機驗證：透明看穿效果、邊緣乾淨程度。

## v7 懸浮螢幕（versionCode 7 / versionName 7.0 懸浮螢幕）

v6 真機驗證（2026-12-24）：透明背景功能可以，但使用者回報有延遲、
畫質變差。主因是 v5/v6 擷取管線：VirtualDisplay → ImageReader
（長邊上限 1280、約 30 fps 節流、CPU 轉 Bitmap、Canvas 縮放）。

v7 效能改造：
- GPU 直通渲染：眼鏡 Presentation 改 OpenGL ES 2.0（GLSurfaceView，
  RGBA8888 config），VirtualDisplay 直接輸出到 SurfaceTexture，
  shader 取樣 external OES texture 畫 textured quad，依預測後
  yaw/pitch 反向平移（34 px/deg、gain、大小、clamp、純黑 clear
  保留透明背景、邊框開關）。擷取路徑完全移除 ImageReader/Bitmap
  CPU 複製。GPU 支援 NPOT 時先渲染到 FBO texture 並產生 mipmap，
  原生解析度縮小到懸浮框時 minification 乾淨不 aliasing；
  FBO/mipmap 失敗自動退回 OES 直接取樣。GL 初始化失敗（shader、
  attach、3 秒 watchdog 逾時）整體退回 v6 Canvas＋ImageReader
  路徑，UI 統計顯示目前渲染路徑（GPU/Canvas）與擷取/渲染 fps。
  透明 Canvas overlay 疊在 GL 之上只畫測試框/HUD/精靈提示文字，
  不畫擷取畫面（避免遞迴鏡像）；手機預覽行為沿用 v6。
- 擷取解析度：預設手機原生解析度（直式 1080×2520），UI 畫質
  選擇 原生/1080p（長邊 1920）/720p（長邊 1280），保存設定，
  擷取中切換即時 resize VirtualDisplay＋SurfaceTexture buffer。
  虛擬螢幕 fit 1280×720 框×screenScale 行為沿用 v6。
- 幀率：解除 30 fps 節流。SurfaceTexture onFrameAvailable 觸發
  requestRender 並計擷取 fps；Choreographer vsync 每幀
  requestRender 保證手機畫面靜止時轉頭仍 60Hz 跟隨（非忙碌迴圈）。
- 姿態預測：reader 執行緒保存平滑後有效 yaw/pitch 角速度
  （約 20 ms 時間常數），渲染偏移以 relYaw/relPitch 加
  角速度×預測時間外推，預設 25 ms、滑桿 0–50 ms 保存；
  偏移低通改時間式約 15 ms 時間常數（v6 固定 0.40/幀
  約 32 ms 造成拖影）。
- 生命週期：SurfaceTexture 由 Activity 持有跨擷取 session 重用，
  renderer attach/detach 對應 GL context；dismiss Presentation
  先 queueEvent detach 再 onPause；display 移除不中斷擷取，
  重建後重新 attach 並 latch 最新幀；停止擷取/onStop/拔除
  處理沿用。首幀競態修正：擷取狀態旗標在 createVirtualDisplay
  前設定，避免靜止畫面首幀被重置遺失。
- 保留：只 force claim interface 0、只讀 endpoint 0x82、不 claim
  interface 3、不寫 OUT；校準品質檢查、已驗證軸向與精靈、
  重新置中、透明/邊框、gain/大小、反轉、加速度修正、
  MediaProjection 前景服務與 API 34+ 只擷取主螢幕。

APK 輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v7.apk`，
同目錄附安裝與使用說明。尚未實機驗證：實際延遲、畫質、fps、
發熱耗電、GL 相容性（NPOT/FBO/attach 行為）。

## v8 懸浮螢幕（versionCode 8 / versionName 8.0 懸浮螢幕）

使用者要求加上放大縮小懸浮螢幕功能。v7 已有大小滑桿但只有
50%–120%，範圍不夠、戴眼鏡時也不直覺。v8 變更：

- 縮放範圍擴大為 30%–200%（100% 基準不變：擷取畫面 fit
  1280×720 虛擬框、置中於虛擬畫布中心為錨點），滑桿即時生效、
  SharedPreferences 保存（舊設定值自動 clamp 到新範圍）。
- 四種操作：滑桿；大按鈕「－ 縮小／＋ 放大」（點按 ±10 個百分點、
  長按 450ms 後每 90ms 連續 ±2 點）；預設尺寸快捷
  小 60%／中 100%／大 150%／特大 200%；手機預覽區雙指 pinch
  （攔截 ScrollView 搶手勢）；硬體音量鍵（上=放大、下=縮小，
  首次 ±5 點、長按 repeat ±2 點），只在擷取/懸浮進行中且 App
  在前景時攔截，其餘時間放行照常調整音量。切到其他 App 後
  音量鍵屬於該 App/系統，無法攔截（Android 限制）。
- 縮放平滑動畫約 150ms（ease-out cubic，中央動畫狀態，
  GPU quad 與 Canvas fallback、手機預覽與測試框都用動畫後尺寸；
  測試框也跟著縮放，未擷取時就能預覽大小）。
- 平移 clamp 隨尺寸調整：至少 v7 的 ±900/±500px，且至少為
  顯示寬/高的一半，200% 時（顯示大於眼鏡視口）仍能把中心
  平移到畫面邊緣、不卡住；縮小時維持原 clamp 不縮水。
- UI 大字顯示目前縮放百分比，統計區同步（擷取與未擷取都顯示）。
- 保留 v7 全部：GPU 直通、原生解析度/畫質選擇、60Hz、
  姿態預測、透明/邊框、校準品質檢查、已驗證軸向
  yaw=gy(+1)/pitch=gx(-1)/roll=gz(+1)、重新置中、gain、反轉、
  加速度修正、MediaProjection 流程；只 force claim interface 0、
  只讀 endpoint 0x82、不 claim interface 3、不寫 OUT。

APK 輸出至 `~/workspace/goals/airvision-m1/files/AirVisionFloat-v8.apk`，
同目錄附安裝與使用說明。尚未實機驗證：200%/30% 實際觀感、
放大後邊緣與平移、pinch 與音量鍵手感、長按連續調整。
