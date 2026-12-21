# RunSight WebSocket Protocol v1

雙端（`runsight-console` ⇄ `runsight-mobile`）唯一的通訊合約。三個程式碼庫（Console Kotlin、Mobile Kotlin、Mobile Swift）各自實作 DTO，**以本文件為準**。

- **Console**：`runsight-console`。邏輯上的 Server：產生配對、驗證 token、做所有教練判斷
- **Mobile**：`runsight-mobile`（Android / iOS）
- **傳輸**：雙方都主動連到**雲端中繼**（`runsight-relay`），`wss://`，UTF-8 JSON text frame。中繼只做轉送，不解析業務訊息
- 以下「Server」指 Console，「Client」指 Mobile

---

## 1. 責任分工（誰算什麼）

| 計算 / 決策 | 擁有者 | 說明 |
|---|---|---|
| 骨架推論、步頻、骨盆傾斜、垂直振幅、步時、落點、手勢偵測 | Mobile | 只回報「量測值」，不做建議判斷 |
| 步態模式、V3 關節軌跡、接觸事件、疑似扶握 | Mobile | Console 依步頻及接觸相位插值，用 2.5D 顯示 |
| 速度、坡度、心率、運動狀態 | Console（FitOS AIDL） | 1 Hz 回傳給 Mobile |
| 步長、步幅、跑步經濟性（Vertical Ratio 等） | Console | 需要「速度 × 步頻」融合，在 Console 算 |
| 評估窗口（暖身 / 基準 / 守護）、異常判定、建議、語音冷卻、達標確認 | Console | Domain 層 `GenerateCoachingAdviceUseCase` |
| 手勢的「意義」（確認 / 靜音） | Console | Mobile 只回報「哪隻手舉起」 |

> 融合規則：Console 以**收到封包的本地時間**對齊 gait 與 treadmill 資料。經中繼的延遲約 50–150 ms，相對 1 Hz 的速度資料可忽略，因此 v1 **不做時鐘同步**。

---

## 2. 配對 QR Code 與雲端中繼

### 2.1 QR Code URI

Console 每次產生新配對時顯示：

```
runsight://pair?relay=wss%3A%2F%2Frunsight-relay-xxxx.asia-east1.run.app%2Frunsight%2Fv1&room=Zp4mQ0x7Ns2Kd9LwYt3BvA&token=q3Jd8fK2mXz9Lw4tPa7RvQ&name=TM-07
```

| 參數 | 必填 | 說明 |
|---|---|---|
| `relay` | ✅ | 中繼的基底網址（URL-encoded），含版本路徑 `/runsight/v1` |
| `room` | ✅ | 房間碼：128-bit 隨機值，base64url 無 padding（22 字元）。由 Console 產生 |
| `token` | ✅ | 128-bit 隨機值，base64url 無 padding（22 字元）。只有 Console 驗證，中繼不知道其意義 |
| `name` | ❌ | 顯示用名稱（URL-encoded），例如跑步機編號 |

- scheme 固定 `runsight`、host 固定 `pair`。Mobile 遇到不認識的 scheme／缺必填參數 → 顯示「非 RunSight 配對碼」。
- 未知參數一律忽略（向前相容）。
- **生命週期**：`room` 與 `token` 在 Console App 啟動時產生；舊值立即失效。同一組值在失效前可用於斷線重連。
- 房間碼與 token 分開：房間碼讓中繼把兩端配在一起（不可猜測，防止陌生人占用）；token 由 Console 端對端驗證，中繼被入侵也無法冒充手機。

### 2.2 連線 URL

```
Console: {relay}/rooms/{room}/console
Mobile:  {relay}/rooms/{room}/phone
例：wss://runsight-relay-xxxx.asia-east1.run.app/runsight/v1/rooms/Zp4mQ0x7Ns2Kd9LwYt3BvA/phone
```

主版號放在路徑上；不相容變更改為 `/runsight/v2`。`room` 格式不符（非 22 字元 base64url）→ HTTP 404。

### 2.3 中繼規則

| 規則 | 說明 |
|---|---|
| 轉送 | text frame **原封不動**轉給同房間另一端；binary frame 丟棄。對方不在線時直接丟棄（不暫存） |
| 開房 | Console 連上即開房。Mobile 連到沒有 Console 的房間 → close `4004`，Mobile 依 4.4 退避重試 |
| 同角色搶占 | 同房間同角色有新連線 → 舊連線收到 close `4008`（Wi-Fi／行動網路切換時的半開 socket） |
| Console 離線 | 中繼以 `4004` 關閉 Mobile；Mobile 退避重試，Console 回來後重新送 `hello` |
| 單一訊息上限 | 16 KB，超過以 `1009` 關閉 |
| 心跳 | 中繼每 15 秒對兩端送 Ping |
| 中繼控制訊息 | 只有 `relay.*` 兩種，見 5.10、5.11 |

---

## 3. 封包信封（Envelope）

所有訊息共用同一信封：

```json
{
  "type": "gait.metrics",
  "seq": 1024,
  "ts": 1765238400123,
  "payload": { }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `type` | string | 訊息類型，見第 5 節 |
| `seq` | int64 | 每個發送端各自單調遞增，從 0 開始；重連後**不歸零** |
| `ts` | int64 | 發送端 Unix epoch 毫秒 |
| `payload` | object | 依 `type` 而定 |

**通用規則**

1. 收到未知 `type` → 記 log 後忽略，**不可斷線**。
2. `payload` 內未知欄位 → 忽略。
3. 數值欄位可為 `null`，代表「目前無法計算」（例如步數不足）。UI 應顯示 `--` 而非 0。
4. 欄位名稱帶單位後綴：`_kmh`、`_pct`、`_bpm`、`_cm`、`_deg`、`_ms`、`_spm`、`_s`、`_m`。
5. 浮點數建議保留 1 位小數。
6. 單一訊息上限 16 KB；超過時接收端以 close code `1009` 關閉。
7. 對於 `gait.metrics`、`treadmill.state` 這類「最新值覆蓋」訊息，接收端丟棄 `seq` 小於已處理值的封包。

---

## 4. 連線生命週期

```mermaid
sequenceDiagram
    participant M as Mobile (Client)
    participant C as Console (Server)
    participant R as Relay (雲端)
    C->>R: 連線 /rooms/{room}/console
    Note over C: 顯示 QR (relay, room, token)
    M->>M: 掃描 QR
    M->>R: 連線 /rooms/{room}/phone
    R->>C: relay.peer {connected: true}
    M->>C: hello {token, device_id, ...}（經中繼轉送，以下同）
    alt token 正確
        C->>M: hello.ack {runner, targets}
        loop 運動中
            M-->>C: gait.metrics (10 Hz)
            M-->>C: gait.step (每次落地)
            M-->>C: pose.status (1 Hz)
            C-->>M: treadmill.state (1 Hz)
            C-->>M: session.phase (變化時)
            M-->>C: gesture (偵測到時)
        end
    else token 錯誤
        C->>M: error {code: AUTH_FAILED}
        C->>R: relay.kick {code: 4001}
        R--xM: close 4001
    end
```

### 4.1 握手
- Mobile 連上中繼後立即送出 `hello`。Console 在收到 `relay.peer {connected: true}` 後 **5 秒內**沒收到正確的 `hello` → `relay.kick {code: 4001}`。
- Console 收到 `hello` 前，忽略其他所有訊息。
- Token 比對使用 constant-time compare。

### 4.2 單一連線與重連搶占
- Console 同時只服務 **一台** Mobile，由中繼保證（同房間只有一個 `phone` 連線）。
- 新的 Mobile 連進同一房間 → 中繼以 `4008` 關閉舊的，**後掃碼者優先**。配對碼只顯示在那台跑步機上，能掃到的人就在現場，因此不再回 `BUSY`。

### 4.3 心跳
使用 **WebSocket 原生 Ping/Pong 控制幀**，不定義應用層心跳：

| 端點 | 設定 |
|---|---|
| 中繼 | 每 15 秒對兩端送 Ping |
| Console／Android (OkHttp) | `pingInterval(5, SECONDS)`；OkHttp 在未收到 Pong 時自動斷線 |
| iOS (URLSessionWebSocketTask) | 每 5 秒 `sendPing`，15 秒無回應視為斷線 |

### 4.4 斷線重連
- 指數退避：0.5 s → 1 s → 2 s → 4 s → 8 s（上限 8 s，持續重試）。
- Console 與 Mobile 都會自動重連。重連使用同一組 `relay/room/token`。Mobile 收到 `4001`（token 已失效）→ **停止重試**，提示使用者重新掃碼；收到 `4004`（Console 不在線）→ 繼續退避重試。
- 斷線期間 Mobile 持續推論但不暫存；重連後直接送最新資料（不補送歷史）。

### 4.5 Close Codes

| Code | 名稱 | Reason 字串 | 發送端 | Client 行為 |
|---|---|---|---|---|
| 1000 | Normal | — | 任一 | 不重連 |
| 1009 | Message Too Big | — | 任一 | 重連 |
| 4001 | Auth Failed | `"auth failed"` | 中繼（依 Server `relay.kick`） | 不重連，要求重新掃碼 |
| 4003 | Busy | — | — | 保留未使用（中繼模式改為後掃碼者優先） |
| 4004 | Room Not Open | `"room not open"` / `"console left"` / `"console reconnected"` | 中繼 | 退避重試（Console 尚未連上或已離線） |
| 4008 | Superseded | `"superseded"` | 中繼 | 不重連（已被同房間同角色的新連線取代） |

> 註：iOS `URLSessionWebSocketTask` 會把 `4xxx` 自訂 close code 轉成 `.invalid`，因此中繼關閉連線時必須帶上表列的固定英文 `Reason 字串` 作為協議契約的一部分。

---

## 5. 訊息類型

### 5.0 一覽

| type | 方向 | 頻率 |
|---|---|---|
| `hello` | M → C | 連線後一次 |
| `hello.ack` | C → M | 回應 hello 一次 |
| `gait.metrics` | M → C | 10 Hz |
| `gait.step` | M → C | 每次落地（約 3 Hz） |
| `pose.status` | M → C | 1 Hz |
| `gesture` | M → C | 事件 |
| `treadmill.state` | C → M | 1 Hz |
| `session.phase` | C → M | 變化時 + hello.ack 後立即一次 |
| `error` | 任一 | 事件 |
| `relay.peer` | 中繼 → C | Mobile 連上／離開時 |
| `relay.kick` | C → 中繼 | 驗證失敗時 |

---

### 5.1 `hello`（M → C）

```json
{
  "type": "hello",
  "seq": 0,
  "ts": 1765238400000,
  "payload": {
    "token": "q3Jd8fK2mXz9Lw4tPa7RvQ",
    "device_id": "6f1c2a9e-3b7d-4c55-9a10-2e8f4d7b1c33",
    "platform": "android",
    "device_model": "Pixel 8",
    "app_version": "0.1.0",
    "camera_fps": 30,
    "camera_position": "back_left",
    "camera_lens": "1x",
    "mock": false
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `token` | string | QR 內的 token |
| `device_id` | string | 每次安裝產生一次並持久化的 UUID，用於重連搶占判斷 |
| `platform` | `"android"` \| `"ios"` | |
| `device_model` | string | 除錯用 |
| `app_version` | string | SemVer |
| `camera_fps` | int | 實際相機幀率 |
| `camera_position` | string（選填） | 手機相對跑者的架設方位（以跑者面向正前方為準）：`"front"`、`"front_right"`、`"right"`、`"back_right"`、`"back"`、`"back_left"`、`"left"`、`"front_left"` |
| `camera_lens` | string（選填） | 目前鏡頭，`1x` 廣角或 `0.5x` 超廣角。後續以實際啟用的鏡頭為準 |
| `mock` | bool | `true` 表示資料來自 Mock 產生器，Console 需顯示 MOCK 標記 |

---

### 5.2 `hello.ack`（C → M）

```json
{
  "type": "hello.ack",
  "seq": 0,
  "ts": 1765238400050,
  "payload": {
    "console_name": "TM-07",
    "runner": {
      "height_cm": 175
    },
    "targets": {
      "cadence_spm": [170, 180]
    }
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `console_name` | string | |
| `runner.height_cm` | number \| null | 用於像素 → 公分換算（垂直振幅、落點偏移）。`null` 時 Mobile 以 170 cm 估算 |
| `targets.cadence_spm` | [min, max] | 步頻目標區間，Mobile 可選擇顯示 |

---

### 5.3 `gait.metrics`（M → C，10 Hz）

滑動視窗彙總後的步態量測值。

```json
{
  "type": "gait.metrics",
  "seq": 1024,
  "ts": 1765238460123,
  "payload": {
    "camera_position": "back_left",
    "camera_yaw_deg": -42.3,
    "camera_lens": "1x",
    "camera_epoch": "dada49d8-c9ac-4b41-85cc-36bfc5444ac4",
    "runner_lock": "locked",
    "camera_mismatch": false,
    "camera_setup": {
      "framing": "clear",
      "oblique_deg": 42,
      "hint": "clear",
      "available": ["cadence", "bounce", "pelvis", "balance", "stride", "belt"]
    },
    "window_ms": 4000,
    "step_count": 312,
    "gait_mode": "running",
    "cadence_spm": 172.4,
    "vertical_oscillation_cm": 8.6,
    "pelvic_tilt_deg": -2.1,
    "pelvic_drop_max_deg": { "left": 4.2, "right": 6.8 },
    "ground_contact_ms": { "left": 235, "right": 241 },
    "step_time_ms": { "left": 338, "right": 352 },
    "trunk_lean_deg": 6.2,
    "belt_position_cm": 41.5,
    "overstride_cm": 14.2,
    "knee_flexion_deg": 21.3,
    "confidence": 0.91,
    "metric_confidence": {
      "cadence_spm": 0.87,
      "vertical_oscillation_cm": 0.87,
      "pelvic_tilt_deg": 0.91,
      "pelvic_drop_max_deg": 0.87,
      "ground_contact_ms": 0.82,
      "step_time_ms": 0.87,
      "trunk_lean_deg": 0.91,
      "belt_position_cm": 0.91,
      "overstride_cm": 0.84,
      "knee_flexion_deg": 0.84
    }
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `window_ms` | int | 本次彙總的時間窗長度 |
| `step_count` | int | 本次步態引擎累計步數。切換相機或重建引擎時可能歸零 |
| `gait_mode` | 選填字串 | walking、slow_jog、running 或 unknown。新手機每個量測包皆送出。 |
| `cadence_spm` | number \| null | 每分鐘步數（左右腳合計） |
| `vertical_oscillation_cm` | number \| null | 視窗內骨盆中心（COM 近似）上下位移峰對峰平均值 |
| `pelvic_tilt_deg` | number \| null | **瞬時**骨盆傾斜角（經 One Euro Filter），供 HUD 水平儀即時繪製。見下方符號定義 |
| `pelvic_drop_max_deg` | {left, right} \| null | 視窗內**該側腳支撐期間**，對側骨盆下沉的最大角度（≥ 0）。供異常判定 |
| `ground_contact_ms` | {left, right} \| null | 左右平均觸地時間。側面及斜角在跑帶校正完成、雙側支撐期有效時才可用 |
| `step_time_ms` | {left, right} \| null | 對側腳落地到本腳落地的平均步時。以可靠的觸地時間優先計算左右比例，缺少時改用步時。左側占比為 `left / (left + right) × 100%` |
| `trunk_lean_deg` | number \| null | 視窗內軀幹平均前傾角（髖中點 → 肩中點連線與垂直線夾角，已依相機偏角還原）。**正值 = 前傾**，負值 = 後仰 |
| `belt_position_cm` | number \| null | 視窗內骨盆的前後位置（已依相機偏角還原），**正值 = 往前（靠近 Console）**。原點任意，只有「與基準的差值」有意義 |
| `overstride_cm` | number \| null | 觸地時腳踝相對同側髖的前伸距離估計，前方為正 |
| `knee_flexion_deg` | number \| null | 觸地時屈膝角估計，伸直為 0°。跨步過大需同時有可靠的前伸距離與屈膝角 |
| `confidence` | 0.0–1.0 | 最近 500 ms 有效軀幹關鍵點品質，無可用資料時為 0 |
| `camera_setup` | object（選填） | 本筆相機架設提示與可用量測，見下節。不可跨封包沿用 |
| `metric_confidence` | object（選填） | 以上十個量測欄位各自的品質分數，鍵名與量測相同。左右成對的量測共用一個分數 |
| `camera_position` | string（選填） | 跑者座標系下的架設方位，列舉見 §5.1 |
| `camera_yaw_deg` | number（選填） | 本筆量測採用的有號水平角估計，範圍 −180° 至 180° |
| `camera_lens` | string（選填） | 目前使用的鏡頭，見 §5.1 |
| `camera_epoch` | string（選填） | 量測座標系識別碼，現用 UUID。只比較相等性，不依數值排序 |
| `runner_lock` | string（選填） | 跑者鎖定狀態，取值為 `searching`、`locked`、`uncertain`、`lost`。見下方狀態表 |
| `camera_mismatch` | bool（選填） | 影像關鍵點與所選方位持續矛盾時為 `true` |

**`pelvic_tilt_deg` 符號定義**（從跑者**正後方**觀看）：
- 角度 = 左髖 → 右髖連線與水平線夾角
- **正值 = 右髖較低**，負值 = 左髖較低，0 = 水平

**手機架設引導與即時 Coaching 可用性**

預設建議 `back_left`，從跑者正後方朝跑者左側偏轉 40°～45°。初始幾何參數 40°，不覆蓋已選方位。直式固定在髖部附近高度，優先使用 1x，空間不足可用 0.5x。頭部、雙腳和擺腿空間都要入鏡。停下後再調整手機。40°～45° 是推薦起點，非通過標準，也不是實測角度。

`camera_setup` 僅附於 `gait.metrics`。Console 仍以可靠度篩選及跑者鎖定為準，提示不改變跑姿數值、基準或語音決策。舊版缺整個物件時沿用原 HUD，不顯示先前的架設結果。未知提示當作檢查中，未知項目忽略。缺少清單視為無已確認能力。約 600 ms 未更新、斷線或追蹤失效時撤回可用項目。不得傳送原始骨架、影像或色樣作為架設資料。

| 欄位 | 型別 | 語意 |
|---|---|---|
| `framing` | string | `unknown` 尚無穩定結果、`center` 重新居中、`closer` 移近、`wider` 移遠、`head` 確認頭部、`feet` 確認鞋與腳踝、`clear` 取景通過。只代表關鍵點證據。 |
| `oblique_deg` | int，選填 | 從所選正前／正後軸偏轉的估計角，20–70°，不帶正負號。只在斜角已鎖定、無衝突且至少 20 個有效校正樣本後傳送，最後一次有效估算超過 1 秒即省略。不可用 `camera_yaw_deg` 的起始值填補。 |
| `hint` | string | 當前最優先的改善動作。即使主提示是角度，仍可同時查看 `framing`。 |
| `available` | string[] | 通過本筆品質門檻且方位允許的量測，非正在發生的異常。無資料時傳空陣列。 |

- 使用濾波及重力校正前的影像座標。髖中心超出寬度 20%～80% 建議居中。肩髖長度低於畫面高度 15%（超廣角 10%）提示移近，高於 36% 提示移遠。頭部至少一個參考點、雙踝、每腳至少一個足跟或大拇趾點需在內側 2%～98% 且品質至少 0.40。視窗 800 ms，至少 5 幀、涵蓋 400 ms，三分之二同意才切換，原結果低於三分之一則回到未知。無相機尺寸時不宣稱取景通過。
- `position` 提醒核對方位，`relock` 等待原跑者，`searching` 提醒居中踏步，`unstable` 建議固定手機並檢查照明。斜角估計取整後 ≥60° 時，`toward_back` 或 `toward_front` 提醒往對應正軸移動並居中，≤30° 時 `toward_side` 提醒往側面調整。另有上述取景動作、`hips`（累積至少六步後連續 600 ms 缺可靠下沉量測，短暫缺值仍立即從可用清單移除）、`checking`、`clear`。取景通過不保證每項量測皆可用，未通過也不一律停用可靠項目。
- `cadence` 步頻、`bounce` 垂直振幅、`pelvis` 骨盆下沉、`balance` 左右平衡（有效步時或觸地時間）、`stride` 跨步（前伸與屈膝均可靠）、`lean` 前傾指導（只限純側面）、`belt` 跑帶位置。以封包精度及既有單項門檻判定。Console 只顯示清單與本地可靠量測的交集。跑帶偏移提醒另需位置基準。跑姿疲勞由 Console 依守護期、跑速及個人基準另判，至少兩個可對照訊號（步頻、振幅、骨盆、正側面前傾），不由手機宣告。

**Console 自動顯示**

配對後收到 `camera_setup` 即自動更新畫面，不需使用者在手機或 Console 再按確認。跑步機待機或暫停時，中央區顯示所選方位、估計偏角、架設提示和逐項狀態。可量測數量的分母只計此方位支援的量測，疲勞另需個人基準。跑步時自動縮為常駐摘要，保留骨架、暖身／基準進度和教練建議。無可靠資料時顯示等待狀態，失鎖時撤下舊清單。這些顯示變更不會自動啟動跑帶、變更方位或觸發額外語音。

**八個方位的量測與提示**

Mobile 應在每筆 `gait.metrics` 及 `pose.status` 附上上述五個相機欄位及 `runner_lock`。Console 先讀 `hello`，再依序更新，以本筆封包明示的值為準。同一連線的量測及狀態共用序號，重複或倒退的 `seq` 一律略過。舊版 v1 缺欄時可沿用最近的相機資訊，方位、鏡頭或識別碼改變時不可沿用舊角度及衝突旗標。完全沒有方位時沿用舊版判定順序。

| 方位 | 預設水平角 | Console 判讀重點 |
|---|---:|---|
| `front` 正面 | 180° | 骨盆下沉、左右步時 |
| `back` 背面 | 0° | 骨盆下沉、左右步時 |
| `left` 左側 | −90° | 前伸與屈膝、軀幹前傾、跑帶前後位置 |
| `right` 右側 | +90° | 同左側，前後方向經投影校正 |
| `front_left` 左前 | −140° | 骨盆、步頻、垂直振幅優先，前傾需側面確認 |
| `front_right` 右前 | +140° | 同左前 |
| `back_left` 左後 | −40° | 同左前 |
| `back_right` 右後 | +40° | 同左前 |

- Mobile 按水平角還原投影。斜角相對正面或背面的夾角預設 40°，可自動估計至 20°–70°。當 `abs(sin(yaw)) < 0.30`，正背面不提供前傾、跑帶前後位置、觸地時間、著地型態、前伸及屈膝。當 `abs(cos(yaw)) < 0.30`，純側面不提供骨盆傾斜、下沉及橫向落點。不可觀測欄位送 `null`。
- 左右以跑者本人為準。`pelvic_drop_max_deg.left` 代表左腳支撐時右髖下沉，左右差小於 1°，或 Console 篩選後沒有可靠的左右步時及觸地時間時，僅給整體提示，不指名支撐側。時間不對稱提示說明較長的一側及時間種類。
- 校正跑帶後，若觸地判定時腳已往後移，且前一幀距今不超過 50 ms、離跑帶平面不超過 3.5 cm，採前一幀估算前伸與屈膝。預設前伸大於 22 cm 且屈膝小於 18° 才提示跨步過大。
- 各視角皆可用可靠的步頻、步時及垂直振幅。多項惡化的疲勞提示優先。斜角前傾易混入側移，異常時只提示改從側面確認（`CHECK_SIDE_VIEW`），不指示前傾或後仰，也不計入疲勞。

**跑者鎖定與量測資格**

`runner_lock` 描述目前骨架與跑者的連續性。整體與單項信心分數只代表關鍵點品質，即使接近 1.0 也不能取代鎖定狀態。狀態改變時 Mobile 立即發送量測及狀態，正常情況維持 10 Hz 及 1 Hz。

| `runner_lock` | 相容的 `tracking` | Mobile 與 Console 行為 |
|---|---|---|
| `searching` | `searching` | 正在取得候選者，尚未累積足夠連續影格與腿部動作。暫停提示 |
| `locked` | `ok` | 可檢查方位和各項信心，再決定是否可用 |
| `uncertain` | `lost` | 目標不連續或失去有效人體。立刻撤回舊數值、建議和語音，短時間保留原有追蹤參考 |
| `lost` | `lost` | 超過 500 ms 無相符觀測。重新建立追蹤前不輸出跑姿建議 |

- iOS 先對跑步機所在的直式取景區估算骨架。對較小且靠邊的跑者放大取景，遠景才用 Vision 選取人框。鎖定期間不因出現更大的人框切換目標。畫面中的骨盆中心須落在寬度 5%–95%、高度 28%–82% 的範圍內，肩髖長度占畫面高度 12%–48%（超廣角下限 7.5%）。這是取景範圍估計，沒有辨識跑帶實際邊界。
- Swift 與 Android Domain 使用相同規則。相機端以未濾波的關鍵點和影像尺寸建立 `RunnerObservation`，可提供軀幹三通道色彩中位數（各 0–255）。相鄰觀測肩髖長度比須在 0.72–1.38 內，骨盆移動不超過前次肩髖長度的 50%，有色樣時通道差異的均方根不得超過 95。色樣只在裝置上比對，封包不傳送影像、色樣或人體識別碼。
- 新目標及重新鎖定需要至少 5 次連續相符觀測，且雙膝、雙踝或雙腳跟任一對的相對高度變化達肩髖長度的 14%。無法取得有效骨架時應呼叫 `missingFrame`。失配超過 1.5 秒才放棄原始參考。舊版直接傳入已選定骨架而沒有相機觀測資料時，仍檢查幾何連續性，首次取得目標則依賴上游選取。
- 失鎖當下 Mobile 清空步態、手勢、跑帶校正及步數視窗，更新 `camera_epoch`，傳送零信心和不可用量測。Console 同時停止使用 `gait.step`、`gesture`，撤回待播及顯示中的建議。即使識別碼未改，失鎖再恢復也需要重建守護期基準。從來沒有 `runner_lock` 的舊手機相容 v1。欄位省略時沿用本連線前次結果，收到未知狀態或失鎖後須明確收到 `locked` 才能恢復。
- 足部受遮擋時，雙踝的獨立位移與品質可佐證骨盆週期估算的步頻。不能混用腳跟與腳踝高度產生虛假步伐，也不據此補出左右著地、觸地時間或膝角。雙腳與雙踝皆不足時，應保留不可用狀態。

**品質與重新校正**

- Swift 與 Android 將角度及步態量測四捨五入至小數一位，品質分數至小數兩位。Console 依封包值判定。
- 步態統計預設使用 4 秒滑動視窗。品質依最近 500 ms 內各指標所需的關鍵點計算，範圍 0–1。整體低於 0.50 時停止提示。單項低於 0.50 時只排除該項，斜角投影量測門檻提高至 0.65。舊版缺單項分數時沿用整體分數。`null` 不當成零，也不加入基準或疲勞判定。
- 步頻以視窗內的骨盆低點間隔估算。若至少 5 個間隔在中位數 ±25% 內，同腳相鄰低點間隔為中位數的 1.7–2.3 倍時，僅在估算步頻時按兩個間隔計算。未判定腳別時不補算。此規則不新增 `gait.step`，不改 `step_count`、步時、觸地時間或支撐側。
- 判斷骨盆下沉時，取相鄰兩個骨盆高點之間、距低點不超過 100 ms 的影格。至少兩幀同意低點支撐側，雙腳高度差至少 4 cm，足部品質至少 0.50，或至少 0.40 且雙踝品質至少 0.50、同向高度差至少 4 cm。最近 500 ms 也需符合足部品質門檻（較低門檻需雙踝佐證），或符合下列膝踝條件。
- 足部無法確認支撐側，或至少兩幀膝踝證據反對原支撐側時，只對骨盆下沉使用膝踝推估。在同一步骨盆低點前後 70 ms 內，至少兩幀雙膝品質達 0.50、雙踝達 0.40，兩踝各在同側膝下，左右膝與左右踝的高度差同向且分別至少 2 cm 和 4 cm。所有合格影格必須同意同一支撐側。若有品質達 0.50、差距至少 4 cm 的足部反證則不採用。最近 500 ms 需至少兩幀膝踝證據且最近 600 ms 內有通過下沉量測的低點，才能替代近期足部品質條件。此推估不回填左右步時、落地事件、步數、觸地時間或步頻。
- 雙髖水平投影寬度小於肩髖中心距的 15% 時，該幀傾斜角送 `null`，不參與下沉估算。雙髖品質須達斜角 0.65、正背面 0.50。每步取至少兩幀支持的最大下沉角（次大值），左右各至少兩次有效支撐才送各側最大值，否則送 `null`。通過這些檢查後，`metric_confidence.pelvic_drop_max_deg` 使用近期雙髖品質。不可用時送 0。
- 選純左／右側時，若左右髖水平投影寬度的中位數絕對值超過肩髖中心距的 0.22，原則上提示確認方位。接近側面的例外須同時滿足足跟至大拇趾水平投影絕對值至少 0.25、髖寬小於 0.28、肩寬小於 0.35，且過半視窗可見雙肩雙髖。各值均先依肩髖中心距正規化再取帶方向的中位數。例外不豁免左右反向，也不開啟純側面骨盆下沉量測。
- 選斜角且髖投影窄、足部朝側面時，須有過半視窗的雙肩雙髖可見才據此判純側面。若右肩減左肩的水平投影除以肩髖中心距後，其中位數朝所選前後方向超過 0.10，保留斜角。此規則不取消前後或左右顛倒的檢查。
- 方位偵測預設採最近 45 個有效影格，短暫缺乏觀測時保留上次判斷。首次判定矛盾即暫停，移動拍攝時需連續 6 次支持同一新方位才替換原建議。連續 8 次有效判定未再出現矛盾才解除衝突（純側面仍需依靠上述邊界例外時延長至 20 次），並清除衝突期間的投影視窗。手機提示使用者確認，未自動更改所選方位。若 `camera_mismatch` 為真，或水平角的方向與所選方位不符，Console 暫停判讀並提示確認架設位置。追蹤非 `ok` 或約 600 ms 未收到量測時撤回建議，失聯時間不計入異常持續時間。
- Mobile 在改變方位、切換實體相機或鏡頭、變更身高設定或有效追蹤中斷超過 500 ms 時更新 `camera_epoch`，清除舊座標系的量測。Console 遇到方位、鏡頭、識別碼或衝突狀態改變，或與參考水平角相差至少 15° 時，清除舊基準、待確認異常和現有建議，保留運動進度。守護期須連續收集至少 5 秒且至少 20 筆有效量測重建基準，期間不發跑姿建議。
- 以上數值是目前實作的預設值。品質分數反映關鍵點可用性，無法保證真人量測誤差，也不包含超廣角畸變校正。

---

#### 選填擴充 `gait.metrics.payload.motion`（V3 跑者示意）

沿用約 10 Hz 的量測封包及同一組 `seq`，不新增訊息類型。只傳動作參數，不傳影像或絕對座標。以下為 payload 片段。

```json
{
  "camera_position": "back_left",
  "camera_epoch": "capture-a",
  "runner_lock": "locked",
  "camera_mismatch": false,
  "motion": {
    "v": 1,
    "sample_ms": 1234,
    "joints": [10, -20, null, 33, 45, 60],
    "rail": false,
    "rail_filtered": true,
    "rail_left": true,
    "rail_right": false,
    "contact": {"foot": "left", "ts": 1190, "source": "belt"}
  }
}
```

| 欄位 | 定義 |
|---|---|
| `v` | 整數 1。未知版本、格式錯誤、缺少或空白的 motion 只停用此擴充。 |
| `sample_ms` | 非負整數，該幀的手機擷取時鐘毫秒。只在同一連線、方位、焦段及 epoch 內遞增。與外層傳送時間分開。 |
| `joints` | 固定六項，依序為手肘、手腕、髖旋轉代理值、膝、踝前後、踝上下。各為 −100 至 100 的整數或 null，表示相對運動，無角度或長度單位。 |
| `rail` | 雙手相容欄位。雙手均確認才為 true，至少一手為 false 時為 false，其餘為 null。不可據此控制機台或判定安全。 |
| `rail_filtered` | 可選布林。只有 true 表示手機已完成時間確認，Console 不再重複等待。舊手機缺省時由 Console 對 `rail` 做相同的時間確認，無法區分左右手。 |
| `rail_left`、`rail_right` | 可選布林，表示跑者本人的左右手。只在 `rail_filtered=true` 且視角支援時使用。true 表示持續疑似扶握，false 表示有活動，缺省或 null 是未知。不可把單手訊號套用到另一手。 |
| `contact` | 可省略或 null。foot 為 left 或 right，ts 為與 sample_ms 同時基的整數毫秒，兩者相差 0 至 600 ms。source 為 belt（估計首次接觸跑帶）或 midstance（骨盆低點估計支撐中期）。 |

手機使用當前及過去的關鍵點，依拍攝側統一前後方向。手肘與手腕取右減左，其餘取左減右，右側拍攝反轉水平差，上下軸以影像向下為正。用軀幹長度正規化，在近 650 ms 取範圍中點與半幅，至少四筆且當前兩點分數皆達 0.43 才輸出。正面與背面只保留踝上下。影格間隔超過 250 ms 清空軌跡，最近有效影格超過 200 ms 不傳動作。

**扶握判斷與顯示**

- 正面與背面不推斷扶握。其餘六向要求 |sin yaw| ≥ 0.30。逐手檢查腕點信心 ≥ 0.55、同側肩點信心 ≥ 0.43、腕點低於肩點超過 0.45 倍軀幹長。最近 900 ms 有接觸事件，近一秒視窗跨度至少 850 ms，該手當前可用、至少八筆有效且占八成才計算。水平範圍小於 0.22 × 軀幹長 × clamp(|sin yaw|, 0.8, 1)，垂直範圍小於 0.22 × 軀幹長，才視為靜止候選。
- 每手以 `sample_ms` 計時。候選持續 1200 ms 才確認，持續活動 600 ms 才解除。未知打斷待確認狀態，最多保留已確認結果 350 ms。相鄰樣本間隔超過 250 ms 重置，重複或倒序樣本不累計。失鎖、拍攝設定變更及連線重建需丟棄舊狀態。
- Console 各手用 500 ms 平滑插值，維持步頻、接觸相位與腿部軌跡。僅確認後顯示扶握提示。未知手的擺臂為示意。扶握為影像估計，不觸發任何機台動作。Console 在可信慢跑或跑步持續扶握 8 秒後可播首次語音，步行僅使用 30 秒長時間提示。全部提示共用 45 秒冷卻。雙手明確恢復活動 5 秒且該事件曾實際播報，才可在冷卻已滿時鼓勵一次。詳見[語音規格](coach_voice_spec_v1.md)。

優先採近 180 ms 的跑帶接觸，否則使用既有步態事件。相鄰事件至少相隔 160 ms，同腳連續事件至少相隔 360 ms。相同事件可跨封包重送，Console 依接觸時間去重，不能再加一次步數。`gait.step` 既有語義保持不變。這是最新狀態同步，丟包時可能漏步。

Console 要求明確鎖定、已知且無衝突的方位、相符的 epoch、可信量測與可用步頻。右腳相位 0，左腳 0.5，支撐中期再加 0.135 個週期。以手機端時間差補償取樣延遲，無法消除網路延遲。缺少的軌跡以步頻示意補間，不寫回評分。350 ms 無新樣本停止動畫，900 ms 無新接觸取消同步標記。斷線、失鎖及切換拍攝設定時撤回舊動作。舊手機仍可使用原本的骨架顯示，舊 Console 可忽略 motion。

#### 自動步態模式 `gait.metrics.payload.gait_mode`

Swift 與 Kotlin 手機在約 10 Hz 的量測時點判讀，不需接收速度，沿用同一個 WebSocket 封包。模式表示動作估計，與跑步機馬達的 `RUNNING` 狀態互相獨立。以下為開發中的判斷門檻，未經真人三分類準確率驗證。

| 值 | Avatar | Console Coaching |
|---|---|---|
| `walking` | 低抬腳、雙支撐、放鬆手臂 | 顯示步行節奏或疑似扶握提示，暫停跑姿評分、一般跑姿語音及跑步計時，保留長時間扶握提醒 |
| `slow_jog` | 縮小跨步與垂直位移，保留慢跑擺動 | 低於 6.5 km/h 也可累積暖身與基準。步頻依個人基準和速度變化判斷，語音提示回到習慣節奏 |
| `running` | 依步頻及軌跡調整跑姿 | 啟用一般跑姿規則，包括既有隨速度調整的步頻下限 |
| `unknown` | 可信步頻可用時以保守幅度示意，否則不播放 V3 | 顯示辨識中或追蹤提示，撤回建議並暫停跑步計時 |

1. 跑者已鎖定、方位無衝突、影格距今不超過 200 ms、軀幹與步頻可信度皆至少 0.50 才判讀。預設四秒視窗內至少四步，步頻 65～240 spm。令 P 為 60000 / spm 毫秒。末步距今不超過兩個 P 且不超過 1100 ms。近三個間隔中至少兩個在 0.65～1.35 P。
2. 側面或斜角優先參考雙腳最新完整支撐時間。兩側各需在 1800 ms 內完成，接觸觀測間隔不超過 150 ms，支撐長度 110～950 ms，較長側不超過較短側的 1.5 倍，接觸品質至少 0.50。平均支撐時間 / P 在 1.06～1.65 判步行，0.35～0.94 判跑步類。這是支撐相對於一步的時長估計，不能直接量出騰空時間。原有跑步 GCT 仍只接受 110～420 ms。
3. 支撐資料不足或比值不在上述範圍時，改用已由雙足或雙踝活動佐證的骨盆起伏（1～20 cm）。步頻 ≤125，或 ≤140 且起伏 ≤4 cm 時判步行。步頻 ≥135 且起伏 ≥5 cm，或 ≥160 且起伏 ≥2.5 cm 時判跑步類。其餘輸出 unknown。此處不改變垂直振幅的對外評分可信度。
4. 跑步類初始以 165 spm 為分界，慢跑升到 ≥169 才切到跑步，跑步降到 <161 才切回慢跑。新模式需要兩個不同步點投票一致，同一步重複送包不累加。切換待確認期間輸出 unknown。證據中斷超過一秒或追蹤視窗重建時清除記憶。
5. 舊手機未送欄位時沿用 6.5 km/h 規則。同一連線曾送出此欄位後，缺值、未知字串、失鎖、方位衝突、缺少明確 camera_epoch 或無可信步頻一律視為 unknown。Console 依本機時鐘處理逾時，超過 600 ms 無量測撤回提示。模式不會自動控制機台。
6. 累積跑步時間前 30 秒暖身、接續 60 秒建立基準。中途步行後回到相同跑態保留進度。慢跑與跑步互換時清除舊基準及待確認異常，守護期需重建至少 5 秒、20 筆有效量測才恢復評分。慢跑步頻目標為個人基準加上每 km/h 速度差 × 3 spm，低於此值超過 5 spm 才視為下降。原本 3 秒持續判斷及 45 秒語音冷卻仍適用。

RK3288 端共用快取貼圖，僅在 View 內插值與繪圖，目標 30 fps，持續錯過更新時降至 20 fps。此為排程目標，實機仍須量測幀時間、溫度與長時間運作穩定度。

---

### 5.4 `gait.step`（M → C，每次落地）

供落點能量波紋與跨步交叉偵測使用。

```json
{
  "type": "gait.step",
  "seq": 1025,
  "ts": 1765238460140,
  "payload": {
    "foot": "left",
    "strike_ts": 1765238460098,
    "lateral_offset_cm": -1.5,
    "strike_pattern": "midfoot"
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `foot` | `"left"` \| `"right"` | |
| `strike_ts` | int64 | 落地時間（Mobile 時鐘，epoch ms）。**v1 引擎以支撐中期（骨盆最低點）近似**，約比實際觸地晚 ~100 ms |
| `lateral_offset_cm` | number \| null | 落點相對身體中線的橫向距離。**向外為正**，跨過中線（交叉步）為**負**。斜角視角會把腳的前後位置混進來（左右腳方向相反），Mobile 以最近 8 步左右腳平均扣除；左右腳都有資料前，或位於純側面（`left` / `right`）無法觀測橫向時送 `null`。單步雜訊約 ±10 cm，Console 應看連續數步（v1：最近 4 步有 3 步為負才判定交叉步） |
| `strike_pattern` | "heel" \| "midfoot" \| "forefoot" \| null | 跑帶校正後依腳跟和大拇趾的相對高度估計，無法觀測時送 `null` |

---

### 5.5 `pose.status`（M → C，1 Hz）

追蹤品質與裝置健康，Console 據此顯示「請調整手機位置」或「手機過熱」。

```json
{
  "type": "pose.status",
  "seq": 1100,
  "ts": 1765238461000,
  "payload": {
    "tracking": "ok",
    "fps": 58.7,
    "inference_ms": 11.2,
    "thermal": "fair",
    "battery_pct": 76,
    "camera_position": "back_left",
    "camera_yaw_deg": -42.3,
    "camera_lens": "1x",
    "camera_epoch": "dada49d8-c9ac-4b41-85cc-36bfc5444ac4",
    "runner_lock": "locked",
    "camera_mismatch": false
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `tracking` | `"ok"` \| `"searching"` \| `"lost"` | 與 §5.3 的鎖定狀態表對應。無法確認跑者時立即送 `lost` |
| `fps` | number | 實際處理幀率 |
| `inference_ms` | number | Stage 1 + Stage 2 平均推論時間 |
| `thermal` | `"nominal"` \| `"fair"` \| `"serious"` \| `"critical"` | iOS `ProcessInfo.thermalState`；Android `PowerManager.currentThermalStatus` 對應：NONE/LIGHT→nominal、MODERATE→fair、SEVERE→serious、CRITICAL 以上→critical |
| `battery_pct` | int \| null | |
| `camera_position`、`camera_yaw_deg`、`camera_lens`、`camera_epoch`、`camera_mismatch`、`runner_lock` | 選填 | 與 §5.3 的型別及語義相同，供 Console 更新架設狀態 |

---

### 5.6 `gesture`（M → C，事件）

Mobile 只回報偵測結果，**意義由 Console 決定**（例如右手 = 確認建議、左手 = 切換靜音）。

```json
{
  "type": "gesture",
  "seq": 1200,
  "ts": 1765238470000,
  "payload": {
    "gesture": "hand_raise",
    "hand": "right",
    "hold_ms": 1000
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `gesture` | `"hand_raise"` | 單手手腕高於同側肩膀並維持 `hold_ms` |
| `hand` | `"left"` \| `"right"` | |
| `hold_ms` | int | 實際維持時間（≥ 1000） |

Mobile 觸發後同一手需放下再舉起才會再次觸發（防止連發）。

---

### 5.7 `treadmill.state`（C → M，1 Hz）

FitOS AIDL 讀值的鏡像。

```json
{
  "type": "treadmill.state",
  "seq": 300,
  "ts": 1765238461000,
  "payload": {
    "status": "running",
    "speed_kmh": 10.5,
    "incline_pct": 1.0,
    "heart_rate_bpm": 148,
    "elapsed_s": 312,
    "distance_m": 905,
    "mock": false
  }
}
```

| 欄位 | 型別 | 說明 |
|---|---|---|
| `status` | `"idle"` \| `"running"` \| `"paused"` \| `"finished"` | 由 FitOS `workout_status` 對應而來。Mobile 可在 `idle` / `finished` 時降低推論頻率以省電 |
| `speed_kmh` | number | |
| `incline_pct` | number | |
| `heart_rate_bpm` | int \| null | 無心率帶時為 `null` |
| `elapsed_s` | int | 本次運動已進行秒數 |
| `distance_m` | number \| null | |
| `mock` | bool | 來自 Mock FitOS 模擬器時為 `true` |

---

### 5.8 `session.phase`（C → M，變化時）

Console 端評估窗口狀態，Mobile 可用於顯示（例如「建立基準中 0:42」）。

```json
{
  "type": "session.phase",
  "seq": 301,
  "ts": 1765238430000,
  "payload": {
    "phase": "baseline",
    "phase_started_ts": 1765238430000
  }
}
```

| `phase` | 時段 | 說明 |
|---|---|---|
| `idle` | 未運動 | |
| `warmup` | 0–30 s | 暖身過濾，不評分 |
| `baseline` | 30–90 s | 黃金 60 秒，建立個人基準 |
| `guarding` | 90 s 以後 | 滑動視窗守護，異常持續 > 3 s 觸發建議 |

> 依 §5.3 的 gait_mode 控制跑步計時與提示。僅舊手機沿用 6.5 km/h 門檻。更換方位後重新校正沿用當前階段，不增加協議階段。階段時間、3 秒門檻、45 秒語音冷卻都是 Console Domain 層的參數，不屬於協議。

---

### 5.9 `error`（任一方向，事件）

```json
{
  "type": "error",
  "seq": 1,
  "ts": 1765238400050,
  "payload": {
    "code": "AUTH_FAILED",
    "message": "token mismatch"
  }
}
```

| `code` | 說明 | 後續 |
|---|---|---|
| `AUTH_FAILED` | token 錯誤或已失效 | Server close `4001` |
| `BUSY` | 已有其他裝置連線 | Server close `4003` |
| `BAD_MESSAGE` | JSON 無法解析或缺必填欄位 | **不斷線**，僅通知 |

`message` 僅供除錯，不可作為程式判斷依據。

---

### 5.10 `relay.peer`（中繼 → C）

中繼通知 Console：房間的 Mobile 連上或離開。`seq` 固定 0。

```json
{ "type": "relay.peer", "seq": 0, "ts": 1765238400000, "payload": { "connected": true } }
```

Console 收到 `connected: false` → 視為 Mobile 斷線（清掉已驗證狀態，等待下一個 `hello`）。

### 5.11 `relay.kick`（C → 中繼）

Console 要求中繼以指定 close code 關閉房間內的 Mobile。中繼不轉送此訊息。

```json
{ "type": "relay.kick", "seq": 12, "ts": 1765238400060, "payload": { "code": 4001, "reason": "token mismatch" } }
```

| 欄位 | 說明 |
|---|---|
| `code` | 只接受 `4001`；其他值忽略 |
| `reason` | 除錯用 |

---

## 6. 平台注意事項

| 平台 | 必要設定 |
|---|---|
| Console (Android) | `INTERNET` 權限。Debug 版允許對 `10.0.2.2`（模擬器連本機中繼）使用明文 `ws://` |
| Mobile Android | `INTERNET`、`CAMERA` 權限 |
| Mobile iOS | `Info.plist`：`NSCameraUsageDescription` |
| 中繼 | `runsight-relay/`（Rust）。部署在 Cloud Run `asia-east1`，`--max-instances=1`（房間在記憶體）；Cloud Run 提供 `wss://`，單一連線最長 60 分鐘，到時兩端依 4.4 自動重連 |

**安全性說明**：正式環境一律 `wss://`。房間碼不可猜測，token 由 Console 端對端驗證。中繼看得到明文的步態數值與心率（不含影像、不含姓名）；若日後需要對中繼保密，v2 再加端對端加密。

---

## 7. 相容性規則

- **可在 v1 內進行（不改路徑）**：新增訊息類型、新增選填欄位、新增 enum 值（接收端須把未知 enum 當 `null` / 忽略處理）。
- **必須升 v2**：刪除或改名欄位、改變單位或符號定義、改變必填性。
