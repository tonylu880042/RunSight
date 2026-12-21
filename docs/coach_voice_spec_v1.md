# RunSight Console 語音提示與音檔製作規格書

版本 1.0 · 美國展示優先 · 適用 Android Console／RK3288

**首次交付請生成 4 個英文扶握音檔。** 完整台詞共 22 組，每組有美式英文與台灣中文。檔案清單見 [coach_voice_manifest_v1.json](coach_voice_manifest_v1.json)。收到兩份文件即可製作，無須存取 GitHub、影片或跑者資料。

| 批次 | JSON 篩選條件 | 音檔數 | 用途 |
|---|---|---:|---|
| 預設 | `group=rail`、`locale=en-US` | 4 | 新增扶握英文提示 |
| 既有英文 | `group=core`、`locale=en-US` | 18 | 重製現有教練語音 |
| 全英文 | `locale=en-US` | 22 | 統一更換美國版聲線 |
| 全雙語 | 全部 | 44 | 英文及台灣中文各 22 個 |

### 可直接交給生成 agent 的提示詞

```text
Produce the RunSight treadmill coaching clips described in coach_voice_manifest_v1.json.
Use default_job unless the requester explicitly chooses another batch.
For the default job, deliver exactly four separate US English M4A files.
Filter clips by group and locale. Speak only each selected spoken_text once, verbatim.
Use one consistent, natural US running coach voice. Sound calm, clear, and supportive
over treadmill noise. Speak in short phrases, with a brief natural pause at punctuation.
For the two-hand cue, keep "If you feel comfortable" audible and unhurried.
Make praise warm and understated. Do not shout, scold, or sound like an alarm.
No intros, clip names, translated repeats, stage directions, music, beeps, or effects.
Use the manifest's relative paths inside a fresh output folder. Never overwrite app assets.
Encode AAC-LC, M4A, 24 kHz mono, target 96 kbps. Check every file by listening.
Return a ZIP containing voice/ and a QA report listing path, duration, voice, model,
locale, and any deviations. If synthesis is unavailable, report the missing capability.
Do not claim text files or silent placeholders are generated audio.
```

## 1. 製作邊界

- Console 已整合四句扶握提示、一般 Coaching 與共用冷卻。預錄檔非同步載入，缺檔或開始播放前出錯時僅使用同語系 TTS。系統缺少該語言時保留畫面提示。
- 18 組一般台詞採自本機工作區 `tools/voice/generate_coach_voice.py` 的雙語清單。該腳本目前只有一般台詞，直接執行不會生成扶握組。
- 生成工作僅交付音檔與檢查報告，不變更提示條件、跑步機設定或 App 程式。上表的篩選條件決定交付範圍。表格供審稿，實際朗讀依 JSON 的 `spoken_text`，其中數字已展開。
- 英文用自然美式口音，中文用台灣國語。一般教練語氣有活力、清楚俐落。扶握提醒放慢半拍，避免責備或要求立即放手。若需匹配當前本機樣音，可優先試用既有的 Fenrir 聲線，其他引擎請維持同一位講者與錄音距離。

## 2. 扶握提示全文 · rail

| Clip ID | 選用情境 | English · US | 繁體中文 · 台灣 |
|---|---|---|---|
| `coach_rail_single` | 持續單手扶握，左右共用 | Keep your shoulders relaxed and your posture upright. | 放鬆肩膀，保持身體直立。 |
| `coach_rail_both` | 持續雙手扶握 | If you feel comfortable, try a slower pace and let your arms swing naturally. | 如果覺得舒適，可以放慢速度，讓手臂自然擺動。 |
| `coach_rail_sustained` | 長時間扶握，單手或雙手 | Consider reducing your speed to a more comfortable pace. | 可以考慮放慢速度，調整到更舒適的節奏。 |
| `coach_rail_recovery` | 已確認恢復自然擺臂 | Nice work. Keep that natural arm swing. | 做得很好，保持自然擺臂。 |

**不生成音檔的情形**包括短暫扶握、資料不足、無法確認側別的畫面狀態與切換動畫。畫面文字 “Possible rail hold”、“Possible rail hold · Arm swing may be limited.”、重播用的 “Possible grip · Left hand”、“Possible grip · Right hand”、“Possible grip · Both hands” 和 “No confirmed grip” 均不朗讀。不要自行加入「放開扶手」或診斷原因的台詞。

### 2.1 現有扶握訊號

手機對左右腕分別計時。可用的靜止候選持續 1.2 秒才確認，活動持續 0.6 秒才解除。未知會中斷候選，已確認狀態最多保留 350 ms，樣本間隔超過 250 ms 即重置。Avatar 各手以 500 ms 過渡。這些時間不等於語音播報門檻。

以 `motion.rail_filtered=true` 搭配 `rail_left` 和 `rail_right` 判斷。只確認一手時可用單手中性提示，另一手未知不得推論雙手或恢復。兩手皆 true 才用雙手句。舊手機只有 `rail`，沿用 Console 的時間確認，不推測左右。正面、背面或方位衝突時停用扶握語音。協議位於 `docs/websocket_protocol_v1.md`。

### 2.2 Console 播放規則

時間從手機或相容層首次確認扶握且步態可信時起算。以 sample_ms 累計，封包間隔大於 250 ms、接收逾 350 ms 或失去可靠步態即中止。重複封包及機台更新不延長事件。以同一位跑者、同一拍攝設定、同一段持續扶握為一個事件。所有教練語音共享 45 秒冷卻，從上一句開始播放時計算。

| 條件 | 行為 |
|---|---|
| 尚未確認、確認後未滿 8 秒 | 僅畫面與動畫，靜音。 |
| 慢跑或跑步，持續確認達 8 秒 | 依當下單手／雙手二選一。首次提醒每次事件最多一次。手別改變不重播。 |
| 仍持續達 30 秒 | 長時間提示具備資格，每次事件最多一次。若首次提醒仍未播，改用長時間句，丟棄舊句。 |
| 步行 | 降低打擾。略過 8 秒提示，只在持續達 30 秒後考慮長時間句。 |
| 明確恢復自然擺臂 5 秒 | 僅在該事件確實播過提醒、雙手已有有效活動證據且冷卻已滿時，選播一次鼓勵。沒有可靠的恢復證據或冷卻未滿就略過。 |
| 失鎖、失聯、暫停、切換跑者或鏡頭、步態未知 | 作廢待播事件。不得因資料消失播出恢復鼓勵。 |

例如第 8 秒播過首次提醒，第 30 秒仍在冷卻，最早第 53 秒才可播放長時間句。若第 40 秒已解除，取消長時間句。若第 8 秒只有左手取得確認，右手未知，播單手中性句；若兩手都已確認，才播帶有條件語氣的雙手句。

播放準備最多保留 5 秒，實際開始播放才計算 45 秒冷卻。沒有開始播放的提示不得觸發恢復鼓勵。同時只播一句。較高優先級的有效機台位置提醒優先，扶握提醒其次，恢復鼓勵最低。扶握期間降低可能受手臂支撐影響的姿態提示優先序，避免與放慢速度的建議同時要求升坡。冷卻結束須重新檢查當前證據，禁止排隊補播過期內容。不得根據扶握自動調速、調坡或假設使用者能夠放手。

## 3. 一般 Coaching 全文 · core

| Clip ID | 選用情境 | English · US | 繁體中文 · 台灣 |
|---|---|---|---|
| `coach_fatigue` | 整體跑姿疲勞 | Form is slipping. Relax your shoulders. Slow down 0.5 kilometers per hour. | 跑姿開始走樣，放鬆肩膀，建議降速 0.5 公里。 |
| `coach_pelvic_drop` | 骨盆下沉，支撐側不明 | Hips are dropping. Engage your glutes. Slow down 0.5 kilometers per hour. | 骨盆下沉，收緊臀部，建議降速 0.5 公里。 |
| `coach_drop_left_support` | 左腳支撐，右髖下沉 | Right hip drops on left support. Slow down 0.5 kilometers per hour. | 左腳支撐時右髖下沉，建議降速 0.5 公里。 |
| `coach_drop_right_support` | 右腳支撐，左髖下沉 | Left hip drops on right support. Slow down 0.5 kilometers per hour. | 右腳支撐時左髖下沉，建議降速 0.5 公里。 |
| `coach_check_side` | 斜角觀察到軀幹變化 | Trunk position changed. Check from a side view. | 軀幹姿態有變化，請從正側面確認前傾角度。 |
| `coach_overstride` | 跨步過大 | Overstriding. Land closer under your hips with soft knees. | 跨步過大，讓腳落在臀部下方、膝蓋微彎吸震。 |
| `coach_cadence_low` | 跑步步頻偏低 | Cadence is low. Shorter, quicker steps. | 步頻偏低，縮小步幅、加快腳步。 |
| `coach_jog_rhythm` | 慢跑節奏偏離基準 | Ease back into your usual jogging rhythm. | 請逐漸回到平常的慢跑節奏。 |
| `coach_bounce` | 上下振幅偏高 | Too much bounce. Brace your core. Raise incline 1 percent. | 上下彈跳過大，收緊核心，建議坡度加 1%。 |
| `coach_lean_forward` | 前傾過多 | Leaning too far. Chest up, don't bend at the waist. | 上身前傾過多，挺胸抬頭，不要彎腰。 |
| `coach_lean_back` | 後仰 | Leaning back. Lean slightly forward from the ankles. | 身體後仰，從腳踝微微前傾。 |
| `coach_belt_back` | 跑帶位置偏後 | Drifting back. Move to the middle of the belt. | 往後退了，往跑帶中間跑。 |
| `coach_belt_forward` | 跑帶位置偏前 | Too far forward. Ease back a little. | 太靠前了，稍微往後一點。 |
| `coach_asymmetry` | 左右不對稱，側別不明 | Uneven stride. Keep both feet on the same rhythm. | 左右步伐不對稱，注意兩腳節奏一致。 |
| `coach_long_contact_left` | 左腳觸地時間較長 | Left foot stays on the belt longer. Keep an even rhythm. | 左腳觸地時間較長，注意兩腳節奏一致。 |
| `coach_long_contact_right` | 右腳觸地時間較長 | Right foot stays on the belt longer. Keep an even rhythm. | 右腳觸地時間較長，注意兩腳節奏一致。 |
| `coach_long_step_left` | 跨到左腳的步時較長 | The step to your left foot takes longer. Keep an even rhythm. | 跨到左腳的步時較長，注意兩腳節奏一致。 |
| `coach_long_step_right` | 跨到右腳的步時較長 | The step to your right foot takes longer. Keep an even rhythm. | 跨到右腳的步時較長，注意兩腳節奏一致。 |

### 3.1 台詞選用與數字

- 依目前預設，跑步有效時間前 30 秒暖身，30 至 90 秒建立個人基準，之後進入監測。一般問題持續 3 秒才符合提示條件，仍需有可用量測、足夠信心和冷卻時間。同一持續建議只播一次。步行及未知步態暫停一般跑姿評分語音。
- 左右均指跑者本人。骨盆下沉檔名的左右代表支撐腳，句中下沉的髖在另一側。觸地時間與步時分開，側別未知用通用句。慢跑節奏使用 `coach_jog_rhythm`。
- 速度數字代表降幅，沿用 Console 的公制單位。英文讀 “zero point five kilometers per hour”。中文保留現有台詞「零點五公里」，表示時速降幅。坡度讀 “one percent” 或「百分之一」。不得把 0.5 讀成 5，或自行換算成英里。若實際降速不是 0.5 km/h，或升坡不是 1 個百分點，使用實際數值的動態 TTS，禁止套用固定檔。
- 需要換詞或換單位時，先同步更新中英文、檔名映射、生成清單及驗收案例。不要把畫面標籤、速度按鈕、倒數、提示音或未提供的語音加入批次。

## 4. 交付與驗收

1. 交付新資料夾內的 `voice/en/<id>.m4a` 或 `voice/zh-rTW/<id>.m4a`。路徑區分大小寫。美式英文語系標記為 `en-US`，實體目錄為 `en`。台灣中文標記為 `zh-TW`，實體目錄為 `zh-rTW`。
2. 每檔一個音軌，M4A 容器、AAC-LC、24,000 Hz、單聲道、目標 96 kbps。建議保留短前導與自然尾音。整批音量一致、無削波、無底噪、無長空白。長句完整念完，不硬切、不加速搶拍。
3. 預設四檔為 `coach_rail_single.m4a`、`coach_rail_both.m4a`、`coach_rail_sustained.m4a`、`coach_rail_recovery.m4a`，均放在 `voice/en/`。交付 ZIP 根目錄另附 `qa.csv`，欄位為 `path,locale,voice,model,duration_s,codec,sample_rate_hz,channels,listen_check,notes`。未試聽請標記 pending。
4. 試聽逐句比對台詞、左右、條件語氣、數字與尾音。測試時先驗證同語系的檔案可獨立解碼，再於實機檢查背景音樂降低、取消播放、缺檔回退、失鎖撤回、冷卻與不重疊。生成 agent 無裝置時請將實機項目留給整合端。
5. 整合端驗收後才複製到 `runsight-console/app/src/main/assets/` 下的同名相對路徑。RK3288 優先離線播放短檔，避免每幀解碼或在裝置上生成。無對應音檔時使用相同語系的系統 TTS，無法播報時保留畫面提示。生成音檔本身不代表 App 已支援新事件。

### 驗收案例

| 輸入 | 預期 |
|---|---|
| IMG_2599 舊訊號在 6.535、6.635 秒為 true，6.735 秒未知 | 單憑這兩筆不得播雙手句。新版在同時段只確認左手，仍須等到語音門檻。 |
| 一手靜止、另一手活動，持續 9 秒且無冷卻 | 僅播一次 `coach_rail_single`。 |
| 雙手持續 60 秒，第一次第 8 秒播出 | 第 8 秒雙手句，第 53 秒才可播長時間句。第 30 秒不插播。 |
| 解除後右手被遮住，或手機離線 | 無恢復鼓勵。 |
| 左腳支撐、右髖下沉，建議降速 0.5 km/h | 選 `coach_drop_left_support`，確認英文先說 Right hip。 |
| 實際降速 0.3 km/h | 走動態 TTS，不播放任何固定 0.5 音檔。 |
