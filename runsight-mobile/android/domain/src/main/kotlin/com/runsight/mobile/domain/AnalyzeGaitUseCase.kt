package com.runsight.mobile.domain

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 都是校正旋鈕：上線後依實測資料調整。 */
data class GaitConfig(
    /** 來自 hello.ack 的 runner.height_cm；未提供時 170。 */
    val heightCm: Double = 170.0,
    /** 肩中點到髖中點 ≈ 身高 × 0.288（成人約 45–50 cm），作為像素 → 公分的比例尺。 */
    val torsoRatio: Double = 0.288,
    /** 手機相對跑者的架設方位（8 方位）。 */
    val cameraPosition: CameraPosition = CameraPosition.BACK_LEFT,
    /** 四個斜角方位（左後／右後／左前／右前）偏離正前／正後軸的初始水平角度（預設 40°）。 */
    val obliqueDeg: Double = 40.0,
    /** 是否在斜角方位自動由雙髖寬度與腳掌投影比反推真實水平架設角（收斂範圍 20°–70°）。 */
    val autoCalibrateYaw: Boolean = true,
    val windowMs: Long = 4_000,
    /** 骨盆上下移動超過此距離才算轉折點，濾掉殘餘抖動。 */
    val extremumHysteresisCm: Double = 1.0,
    /**
     * 兩腳在最近 [footTravelWindowMs] 內都要有這麼大的上下移動，骨盆低點才算一步。
     * 站著揮手時骨盆也會晃出低點，但腳不動。實測跑步時每 1.5 s 最少 4.8 cm（中位 12 cm）。
     */
    val stepMinFootTravelCm: Double = 3.0,
    val footTravelWindowMs: Long = 1_500,
    /** 估計落點前後偏差用的最近步數（左右合計）。 */
    val footBiasSteps: Int = 8,
    /** 軀幹像素比例尺平滑視窗（幀數）：以移動中位數抑制跑步時軀幹俯仰造成的比例尺呼吸雜訊。 */
    val scaleWindowFrames: Int = 30,
    val minScore: Float = 0.3f,
    val gestureHoldMs: Long = 1_000,
)

/**
 * 步態引擎（純數學、無平台依賴），與 iOS `AnalyzeGait.swift` 逐行對應。每一幀呼叫 [process]，以 10 Hz 呼叫 [snapshot] 取得彙總值。
 *
 * 統一水平投影模型（未鏡像畫面，α = `cameraPosition.azimuthDeg`）：
 *   Δx_img ∝ ΔX_左右 · cos(α) + ΔZ_前後 · sin(α)
 * - `|cos(α)| < 0.3`（正左／正右 90°）：不輸出骨盆傾斜／下沉與落點橫向偏移；允許遠側肩髖被近側身體遮擋
 * - `|sin(α)| < 0.3`（正面／背面）：不輸出軀幹前傾與跑帶前後位置
 *
 * 核心觀念：跑步每一步，骨盆（Mid-Hip）都會在「支撐中期」降到最低、在「騰空期」升到最高。
 * - 一個「最低點」= 一步 → 步頻
 * - 最低點那一刻，位置較低的腳 = 支撐腳（擺動腳正向後上方踢起）
 * - 相鄰兩個「最高點」之間 = 該支撐腳的一個週期 → 垂直振幅、對側骨盆下沉
 * - 比例尺用肩到髖的軀幹像素長度動態換算，手機遠一點或近一點都不影響公分值
 *
 * 跑帶平面可校正時，BeltContactTracker 估計觸地時間及著地型態。
 * strike_ts 仍為支撐中期近似。每次切換方位或鏡頭須重建引擎，重新產生 cameraEpoch。
 */
class AnalyzeGaitUseCase(private val config: GaitConfig = GaitConfig()) {

    private class Sample(
        val ts: Long,
        val pelvisY: Double,
        val hipMidX: Double,
        val tiltDeg: Double?,
        val cmPerPx: Double,
        val score: Double,
        val hipScore: Double,
        val footScore: Double,
        val legSupport: Side?,
        val ankleScore: Double,
        val ankleY: Sided<Double?>,
        val contactScore: Double,
        val legScore: Double,
        val leanDeg: Double?,
        val beltCm: Double?,
        val footY: Sided<Double?>,
        val heelX: Sided<Double?>,
    )

    private class StepRecord(val foot: Side?, val valley: Sample) {
        var voCm: Double? = null
        var dropFoot: Side? = null
        var dropDeg: Double? = null
    }

    private var activeObliqueDeg = config.obliqueDeg
    private var cosYaw = cos(Math.toRadians(config.cameraPosition.azimuthDeg(config.obliqueDeg))).takeIf { abs(it) >= 0.3 }
    private var sinYaw = sin(Math.toRadians(config.cameraPosition.azimuthDeg(config.obliqueDeg))).takeIf { abs(it) >= 0.3 }
    private var yawCalibrator = YawCalibrator()
    private var modes = GaitModeTracker()
    private var motion = MotionTracker()
    private var beltContact = BeltContactTracker()
    private var beltOriginX: Double? = null
    private var epoch = java.util.UUID.randomUUID().toString()
    private val detector = PositionMismatchDetector()
    var suggestedPosition: CameraPosition? = null
        private set

    private var missingPelvisSince: Long? = null
    private val framing = FramingWindow()
    private val gate = RunnerGate()
    val runnerLock get() = gate.state

    fun missingFrame(ts: Long) {
        framing.clear()
        gate.miss(ts)
        discardWindow()
    }

    private fun expire(now: Long) {
        val last = samples.lastOrNull() ?: return
        if (now - last.ts <= 500) return
        missingFrame(now)
    }

    private fun discardWindow(keepView: Boolean = false) {
        modes = GaitModeTracker()
        motion = MotionTracker()
        missingPelvisSince = null
        if (samples.isEmpty()) return
        stepCount = 0
        samples.clear()
        steps.clear()
        rawOffsets.clear()
        recentScales.clear()
        lookingForValley = true
        candidate = null
        lastPeak = null
        pendingStep = null
        raisedSince.clear()
        gestureFired.clear()
        beltContact = BeltContactTracker()
        beltOriginX = null
        epoch = java.util.UUID.randomUUID().toString()
        if (!keepView) {
            detector.reset()
            suggestedPosition = null
        }
        yawCalibrator = YawCalibrator()
        activeObliqueDeg = config.obliqueDeg
        cosYaw = cos(Math.toRadians(currentAzimuthDeg)).takeIf { abs(it) >= 0.3 }
        sinYaw = sin(Math.toRadians(currentAzimuthDeg)).takeIf { abs(it) >= 0.3 }
    }

    val currentAzimuthDeg: Double get() = config.cameraPosition.azimuthDeg(activeObliqueDeg)
    private val samples = ArrayDeque<Sample>()
    private val steps = ArrayDeque<StepRecord>()
    private var stepCount = 0
    private val rawOffsets = ArrayDeque<Pair<Side, Double>>()
    private val recentScales = ArrayDeque<Double>()

    private var lookingForValley = true
    private var candidate: Sample? = null
    private var lastPeak: Sample? = null
    private var pendingStep: StepRecord? = null

    private val raisedSince = mutableMapOf<Side, Long>()
    private val gestureFired = mutableSetOf<Side>()

    /** 相機端用未濾波骨架建立 capture，無人體時須呼叫 missingFrame。 */
    @JvmOverloads
    fun process(f: PoseFrame, capture: RunnerObservation? = null): List<GaitEvent> {
        require(f.keypoints.size == Halpe26.COUNT) { "需要 Halpe-26 的 26 個關鍵點" }
        expire(f.tsMs)
        val ls = f[Halpe26.L_SHOULDER]; val rs = f[Halpe26.R_SHOULDER]
        val lh = f[Halpe26.L_HIP]; val rh = f[Halpe26.R_HIP]

        val shoulders = listOf(ls, rs).filter { it.score >= config.minScore }
        val hips = listOf(lh, rh).filter { it.score >= config.minScore }
        if (shoulders.isEmpty() || hips.isEmpty() || (cosYaw != null && (shoulders.size < 2 || hips.size < 2))) {
            missingFrame(f.tsMs)
            return emptyList()
        }
        val observation = capture ?: RunnerObservation.from(f)
        framing.observe(observation.framing, f.tsMs)
        if (!gate.accept(observation, f)) {
            discardWindow()
            return emptyList()
        }
        val wasConflicted = suggestedPosition != null
        suggestedPosition = detector.observe(f, config.cameraPosition, config.obliqueDeg)
        if (wasConflicted && suggestedPosition == null) discardWindow(keepView = true)
        if (config.autoCalibrateYaw && config.cameraPosition.isFullMetrics) {
            yawCalibrator.observe(f)?.let { calibrated ->
                activeObliqueDeg = calibrated
                val r = Math.toRadians(config.cameraPosition.azimuthDeg(calibrated))
                cosYaw = cos(r)
                sinYaw = sin(r)
            }
        }
        val hipMidX = hips.map { it.x.toDouble() }.average()
        val pelvisY = hips.map { it.y.toDouble() }.average()
        val shMidX = shoulders.map { it.x.toDouble() }.average()
        val shMidY = shoulders.map { it.y.toDouble() }.average()
        val torsoPx = hypot(shMidX - hipMidX, shMidY - pelvisY)
        if (torsoPx < 1) return emptyList()
        val rawCmPerPx = config.heightCm * config.torsoRatio / torsoPx
        recentScales.addLast(rawCmPerPx)
        if (recentScales.size > max(1, config.scaleWindowFrames)) recentScales.removeFirst()
        val cmPerPx = recentScales.sorted()[recentScales.size / 2]

        // 斜角視角下水平距離被壓縮 |cos(α)|，垂直距離不受影響；純側面 cosYaw == null 不輸出。
        val tiltDeg = cosYaw?.takeIf { abs(rh.x - lh.x) >= 0.15 * torsoPx }?.let { Math.toDegrees(atan2((rh.y - lh.y).toDouble(), abs(rh.x - lh.x) / abs(it))) }
        val visibleTorso = shoulders + hips

        if (beltOriginX == null) beltOriginX = hipMidX
        val left = min(f[Halpe26.L_HEEL].score, f[Halpe26.L_BIG_TOE].score)
        val right = min(f[Halpe26.R_HEEL].score, f[Halpe26.R_BIG_TOE].score)
        val s = Sample(
            ts = f.tsMs,
            pelvisY = pelvisY,
            hipMidX = hipMidX,
            tiltDeg = tiltDeg,
            cmPerPx = cmPerPx,
            score = visibleTorso.map { it.score.toDouble() }.average(),
            hipScore = hips.minOf { it.score }.toDouble(),
            footScore = min(max(f[Halpe26.L_HEEL].score, f[Halpe26.L_BIG_TOE].score),
                max(f[Halpe26.R_HEEL].score, f[Halpe26.R_BIG_TOE].score)).toDouble(),
            legSupport = legSupport(f, cmPerPx),
            ankleScore = min(f[Halpe26.L_ANKLE].score, f[Halpe26.R_ANKLE].score).toDouble(),
            ankleY = Sided(
                f[Halpe26.L_ANKLE].takeIf { it.score >= config.minScore }?.y?.toDouble(),
                f[Halpe26.R_ANKLE].takeIf { it.score >= config.minScore }?.y?.toDouble(),
            ),
            contactScore = min(left, right).toDouble(),
            legScore = max(
                minOf(left, lh.score, f[Halpe26.L_KNEE].score, f[Halpe26.L_ANKLE].score),
                minOf(right, rh.score, f[Halpe26.R_KNEE].score, f[Halpe26.R_ANKLE].score),
            ).toDouble(),
            // 前後方向投影係數為帶號 sin(α)（右側 +、左側 −），自動還原壓縮與左右象限正負號。
            leanDeg = sinYaw?.let { Math.toDegrees(atan2((shMidX - hipMidX) / it, pelvisY - shMidY)) },
            beltCm = sinYaw?.let { (hipMidX - (beltOriginX ?: hipMidX)) * cmPerPx / it },
            footY = Sided(footY(f, Halpe26.L_HEEL, Halpe26.L_BIG_TOE), footY(f, Halpe26.R_HEEL, Halpe26.R_BIG_TOE)),
            heelX = Sided(
                f[Halpe26.L_HEEL].takeIf { it.score >= config.minScore }?.x?.toDouble(),
                f[Halpe26.R_HEEL].takeIf { it.score >= config.minScore }?.x?.toDouble(),
            ),
        )
        samples.addLast(s)
        while (samples.first().ts < s.ts - config.windowMs) samples.removeFirst()
        beltContact.observe(f, cmPerPx, sinYaw, config.heightCm, config.minScore, config.windowMs)

        val events = mutableListOf<GaitEvent>()
        detectExtremum(s, events)
        detectGesture(f, Side.LEFT, Halpe26.L_WRIST, ls, events)
        detectGesture(f, Side.RIGHT, Halpe26.R_WRIST, rs, events)
        if (suggestedPosition == null) {
            motion.observe(f, torsoPx, sinYaw, events.filterIsInstance<GaitStep>().firstOrNull(), beltContact.latestContact())
        } else motion = MotionTracker()
        return events
    }

    fun snapshot(nowMs: Long): GaitMetrics {
        gate.expire(nowMs)
        expire(nowMs)
        val from = nowMs - config.windowMs
        while (steps.isNotEmpty() && steps.first().valley.ts < from) steps.removeFirst()
        val recent = steps.toList()
        val window = samples.filter { it.ts >= from }

        val cadence = estimateCadence(recent.map { it.valley.ts to it.foot })

        fun perSide(values: List<Pair<Side, Double>>, agg: (List<Double>) -> Double): Sided<Double>? {
            val l = values.filter { it.first == Side.LEFT }.map { it.second }
            val r = values.filter { it.first == Side.RIGHT }.map { it.second }
            return if (l.isEmpty() || r.isEmpty()) null else Sided(agg(l), agg(r))
        }

        val contact = beltContact.snapshot(nowMs, config.windowMs)

        val fresh = window.filter { nowMs - it.ts <= 500 }
        fun quality(value: (Sample) -> Double) =
            if (fresh.isEmpty()) 0.0 else fresh.map(value).average().coerceIn(0.0, 1.0)
        val torso = quality { it.score }
        val hip = quality { it.hipScore }
        val feet = min(hip, quality { it.footScore })
        val leg = quality { it.legScore }
        // 雙踝只佐證步頻，不能據此補出落點、觸地或左右時序。
        val cadenceQuality = max(feet, min(hip, quality { it.ankleScore }))
        val drops = recent.mapNotNull { r -> r.dropFoot?.let { f -> r.dropDeg?.let { f to it } } }
        val confirmed = drops.count { it.first == Side.LEFT } >= 2 && drops.count { it.first == Side.RIGHT } >= 2
        val freshSupport = feet >= 0.50 || (feet >= 0.40 && quality { it.ankleScore } >= 0.50)
        val freshLegs = fresh.count { it.legSupport != null } >= 2 &&
            recent.any { nowMs - it.valley.ts <= 600 && it.dropDeg != null }
        val drop = if (confirmed && (freshSupport || freshLegs)) perSide(drops) { it.max() } else null
        val times = perSide(recent.zipWithNext().mapNotNull { (a, b) -> b.foot?.let { it to (b.valley.ts - a.valley.ts).toDouble() } }) { it.average() }
        val vo = recent.mapNotNull { it.voCm }.takeIf { it.isNotEmpty() }?.average()
        val scores = mapOf(
            "cadence_spm" to if (cadence == null) 0.0 else cadenceQuality,
            "vertical_oscillation_cm" to if (vo == null) 0.0 else min(feet, torso),
            "pelvic_tilt_deg" to if (window.lastOrNull()?.tiltDeg == null) 0.0 else hip,
            "pelvic_drop_max_deg" to if (drop == null) 0.0 else hip,
            "step_time_ms" to if (times == null) 0.0 else feet,
            "trunk_lean_deg" to if (sinYaw == null) 0.0 else min(hip, torso),
            "belt_position_cm" to if (sinYaw == null) 0.0 else hip,
            "ground_contact_ms" to if (contact.gct == null) 0.0 else quality { it.contactScore },
            "overstride_cm" to if (contact.overstrideCm == null) 0.0 else leg,
            "knee_flexion_deg" to if (contact.kneeFlexionDeg == null) 0.0 else leg,
        )
        val hipThreshold = if (config.cameraPosition.isFullMetrics) 65 else 50
        missingPelvisSince = if (config.cameraPosition.measuresLateral && stepCount >= 6 && suggestedPosition == null &&
            (drop == null || kotlin.math.floor(hip * 100 + 0.5) < hipThreshold)) missingPelvisSince ?: nowMs else null
        val mode = modes.update(nowMs, recent.takeLast(4).map { it.valley.ts },
            cadence?.takeIf { runnerLock == RunnerLock.LOCKED && suggestedPosition == null &&
                min(torso, cadenceQuality) >= .5 && fresh.lastOrNull()?.let { nowMs - it.ts in 0..200 } == true },
            vo, beltContact.modeSupport(nowMs)?.takeIf { quality { it.contactScore } >= .5 })
        return GaitMetrics(
            gaitMode = mode,
            windowMs = config.windowMs,
            stepCount = stepCount,
            cadenceSpm = cadence,
            verticalOscillationCm = vo,
            pelvicTiltDeg = window.lastOrNull()?.tiltDeg,
            pelvicDropMaxDeg = drop,
            groundContactMs = contact.gct,
            stepTimeMs = times,
            // 前傾隨步伐擺動，取視窗平均。
            trunkLeanDeg = window.mapNotNull { it.leanDeg }.takeIf { it.isNotEmpty() }?.average(),
            beltPositionCm = window.mapNotNull { it.beltCm }.takeIf { it.isNotEmpty() }?.average(),
            overstrideCm = contact.overstrideCm,
            kneeFlexionDeg = contact.kneeFlexionDeg,
            confidence = torso,
            cameraPosition = config.cameraPosition, cameraYawDeg = currentAzimuthDeg,
            cameraEpoch = epoch, runnerLock = runnerLock, cameraMismatch = suggestedPosition != null,
            pelvisLimited = nowMs - (missingPelvisSince ?: nowMs) >= 600,
            framing = framing.result(nowMs), estimatedObliqueDeg = yawCalibrator.estimate(nowMs),
            metricConfidence = scores,
            motion = if (runnerLock == RunnerLock.LOCKED && suggestedPosition == null) motion.snapshot(nowMs) else null,
        )
    }

    // 只校正節奏，不補造落地事件。見 Swift estimateCadence。
    internal fun estimateCadence(events: List<Pair<Long, Side?>>): Double? {
        if (events.size < 3) return null
        val intervals = events.zipWithNext { a, b -> b.first - a.first }
        val span = intervals.sum()
        if (span <= 0) return null
        val typical = intervals.sorted()[intervals.size / 2].toDouble()
        var count = intervals.size
        if (typical > 0 && intervals.count { abs(it / typical - 1) <= 0.25 } >= 5) {
            intervals.forEachIndexed { i, dt ->
                val foot = events[i].second
                if (dt / typical in 1.7..2.3 && foot != null && events[i + 1].second == foot) count++
            }
        }
        return count * 60_000.0 / span
    }

    /** 腳的最低點 = 腳跟與大拇指中較低者（y 較大）。 */
    private fun footY(f: PoseFrame, heel: Int, toe: Int): Double? =
        listOf(f[heel], f[toe]).filter { it.score >= config.minScore }.maxOfOrNull { it.y.toDouble() }

    /** 遲滯式極值偵測：骨盆反向移動超過門檻，才確認上一個候選點是最低／最高點。 */
    private fun detectExtremum(s: Sample, events: MutableList<GaitEvent>) {
        val hystPx = config.extremumHysteresisCm / s.cmPerPx
        val c = candidate ?: s.also { candidate = it }
        if (lookingForValley) { // y 向下：最低點 = y 最大
            if (s.pelvisY >= c.pelvisY) candidate = s
            else if (c.pelvisY - s.pelvisY >= hystPx) { onValley(c, events); lookingForValley = false; candidate = s }
        } else {
            if (s.pelvisY <= c.pelvisY) candidate = s
            else if (s.pelvisY - c.pelvisY >= hystPx) { onPeak(c); lookingForValley = true; candidate = s }
        }
    }

    private fun onValley(v: Sample, events: MutableList<GaitEvent>) {
        if (!feetMoving(v)) return
        val l = v.footY.left; val r = v.footY.right
        val foot = if (l != null && r != null) (if (l > r) Side.LEFT else Side.RIGHT) else null
        stepCount++
        StepRecord(foot, v).also { steps.addLast(it); pendingStep = it }
        if (foot == null) return

        events += GaitStep(foot, v.ts, lateralOffset(foot, v), beltContact.latestStrikePattern(foot))
    }

    /**
     * 落點相對身體中線的橫向距離，向外為正、跨過中線為負。
     * 帶號 [cosYaw]（後視 +、前視 −）統一前後視角的解剖左右方向；純側面 [cosYaw] == null 回傳 null。
     * 斜角視角下腳的前後位置投影在畫面 x 上，對左右腳方向相反（右腳 +b、左腳 −b），
     * 用最近幾步左右腳平均的差估計 b 再扣掉。左右腳都還沒有資料前回傳 null。
     */
    private fun lateralOffset(foot: Side, v: Sample): Double? {
        val cy = cosYaw ?: return null
        val heelX = (if (foot == Side.LEFT) v.heelX.left else v.heelX.right) ?: return null
        val q = (heelX - v.hipMidX) / cy * v.cmPerPx
        val raw = if (foot == Side.RIGHT) q else -q
        rawOffsets.addLast(foot to raw)
        if (rawOffsets.size > config.footBiasSteps) rawOffsets.removeFirst()
        val l = rawOffsets.filter { it.first == Side.LEFT }.map { it.second }
        val r = rawOffsets.filter { it.first == Side.RIGHT }.map { it.second }
        if (l.isEmpty() || r.isEmpty()) return null
        val bias = (l.average() - r.average()) / 2
        return if (foot == Side.LEFT) raw - bias else raw + bias
    }

    /** 兩腳最近一段時間的上下移動（公分）都超過門檻。看不到腳就無法確認是在跑，不算步。 */
    private fun feetMoving(v: Sample): Boolean {
        val recent = samples.filter { it.ts >= v.ts - config.footTravelWindowMs && it.ts <= v.ts }
        fun travel(ys: List<Double>) = if (ys.size < 2) 0.0 else (ys.max() - ys.min()) * v.cmPerPx
        fun moving(l: List<Double>, r: List<Double>) = min(travel(l), travel(r)) >= config.stepMinFootTravelCm
        return moving(recent.mapNotNull { it.footY.left }, recent.mapNotNull { it.footY.right }) ||
            moving(recent.mapNotNull { it.ankleY.left }, recent.mapNotNull { it.ankleY.right })
    }

    // 膝踝只佐證骨盆下沉的支撐側，不產生落地事件或改變原始步時。
    private fun legSupport(f: PoseFrame, scale: Double): Side? {
        val lk = f[Halpe26.L_KNEE]
        val rk = f[Halpe26.R_KNEE]
        val la = f[Halpe26.L_ANKLE]
        val ra = f[Halpe26.R_ANKLE]
        if (min(lk.score, rk.score) < max(0.50f, config.minScore) ||
            min(la.score, ra.score) < max(0.40f, config.minScore) ||
            la.y <= lk.y || ra.y <= rk.y) return null
        val knee = (lk.y - rk.y) * scale
        val ankle = (la.y - ra.y) * scale
        return when {
            knee >= 2 && ankle >= 4 -> Side.LEFT
            knee <= -2 && ankle <= -4 -> Side.RIGHT
            else -> null
        }
    }

    private fun supportSide(stance: List<Sample>, valley: Sample, foot: Side?): Side? {
        val near = stance.filter { abs(it.ts - valley.ts) <= 70 }
        val votes = near.mapNotNull { it.legSupport }
        if (foot != null && votes.count { it != foot } < 2) {
            val support = stance.count { s ->
                val l = s.footY.left ?: return@count false
                val r = s.footY.right ?: return@count false
                if ((if (foot == Side.LEFT) l - r else r - l) * s.cmPerPx < 4) return@count false
                if (s.footScore >= 0.50) return@count true
                val a = s.ankleY.left ?: return@count false
                val b = s.ankleY.right ?: return@count false
                s.footScore >= 0.40 && s.ankleScore >= 0.50 &&
                    (if (foot == Side.LEFT) a - b else b - a) * s.cmPerPx >= 4
            }
            if (support >= 2) return foot
        }
        if (votes.size < 2 || votes.any { it != votes.first() }) return null
        val side = votes.first()
        for (s in near) {
            if (s.footScore < 0.50) continue
            val l = s.footY.left ?: continue
            val r = s.footY.right ?: continue
            if ((if (side == Side.LEFT) r - l else l - r) * s.cmPerPx >= 4) return null
        }
        return side
    }

    private fun onPeak(p: Sample) {
        val step = pendingStep
        val prev = lastPeak
        if (step != null && prev != null) {
            step.voCm = (step.valley.pelvisY - (prev.pelvisY + p.pelvisY) / 2) * step.valley.cmPerPx
            val stance = samples.filter { abs(it.ts - step.valley.ts) <= 100 && it.ts in prev.ts..p.ts }
            step.dropFoot = supportSide(stance, step.valley, step.foot)
            step.dropDeg = step.dropFoot?.let { foot ->
                val minimum = if (config.cameraPosition.isFullMetrics) 0.65 else 0.50
                stance.mapNotNull { s ->
                    if (s.hipScore < minimum) return@mapNotNull null
                    val tilt = s.tiltDeg ?: return@mapNotNull null
                    max(0.0, if (foot == Side.LEFT) tilt else -tilt)
                }.sortedDescending().getOrNull(1)
            }
        }
        lastPeak = p
        pendingStep = null
    }

    /** 手腕高過同側肩膀維持 gestureHoldMs 觸發一次；放下才重新上膛。 */
    private fun detectGesture(f: PoseFrame, side: Side, wristIdx: Int, shoulder: Keypoint, events: MutableList<GaitEvent>) {
        val wrist = f[wristIdx]
        if (shoulder.score >= config.minScore && wrist.score >= config.minScore && wrist.y < shoulder.y) {
            val since = raisedSince.getOrPut(side) { f.tsMs }
            if (side !in gestureFired && f.tsMs - since >= config.gestureHoldMs) {
                gestureFired += side
                events += GestureEvent(side, f.tsMs - since)
            }
        } else {
            raisedSince.remove(side)
            gestureFired -= side
        }
    }
}

/**
 * 依未鏡像關鍵點交叉檢查「跑者實際朝向」是否與使用者選的 [CameraPosition] 矛盾。
 * 與 iOS `PositionMismatchDetector` 逐行對應。
 */
class PositionMismatchDetector(
    private val minScore: Float = 0.5f,
    private val windowSize: Int = 45,
) {
    private var lastMismatch: CameraPosition? = null
    private var agreementFrames = 0
    private var pending: CameraPosition? = null
    private var pendingFrames = 0
    private val hipNorms = ArrayDeque<Double>()
    private val shoulderNorms = ArrayDeque<Double?>()
    private val footNorms = ArrayDeque<Double>()

    fun reset() {
        lastMismatch = null
        agreementFrames = 0
        pending = null
        pendingFrames = 0
        hipNorms.clear()
        shoulderNorms.clear()
        footNorms.clear()
    }

    fun observe(f: PoseFrame, selected: CameraPosition, obliqueDeg: Double = 40.0): CameraPosition? {
        if (f.keypoints.size != Halpe26.COUNT) return lastMismatch
        val shoulders = listOf(f[Halpe26.L_SHOULDER], f[Halpe26.R_SHOULDER]).filter { it.score >= minScore }
        val hips = listOf(f[Halpe26.L_HIP], f[Halpe26.R_HIP]).filter { it.score >= minScore }
        if (shoulders.isEmpty() || hips.isEmpty()) return lastMismatch

        val shMidX = shoulders.map { it.x.toDouble() }.average()
        val shMidY = shoulders.map { it.y.toDouble() }.average()
        val hipMidX = hips.map { it.x.toDouble() }.average()
        val hipMidY = hips.map { it.y.toDouble() }.average()
        val torsoPx = hypot(shMidX - hipMidX, shMidY - hipMidY)
        if (torsoPx < 20) return lastMismatch

        val footDxs = buildList {
            if (f[Halpe26.L_HEEL].score >= minScore && f[Halpe26.L_BIG_TOE].score >= minScore) {
                add((f[Halpe26.L_BIG_TOE].x - f[Halpe26.L_HEEL].x) / torsoPx)
            }
            if (f[Halpe26.R_HEEL].score >= minScore && f[Halpe26.R_BIG_TOE].score >= minScore) {
                add((f[Halpe26.R_BIG_TOE].x - f[Halpe26.R_HEEL].x) / torsoPx)
            }
        }
        if (footDxs.isEmpty()) return lastMismatch

        val hipNorm = if (f[Halpe26.L_HIP].score >= minScore && f[Halpe26.R_HIP].score >= minScore) {
            (f[Halpe26.R_HIP].x - f[Halpe26.L_HIP].x) / torsoPx
        } else 0.0
        val footNorm = footDxs.average()

        shoulderNorms.addLast(if (shoulders.size == 2 && hips.size == 2)
            (shoulders[1].x - shoulders[0].x) / torsoPx else null)
        hipNorms.addLast(hipNorm)
        footNorms.addLast(footNorm)
        if (hipNorms.size > windowSize) { hipNorms.removeFirst(); shoulderNorms.removeFirst(); footNorms.removeFirst() }
        if (hipNorms.size < windowSize) return lastMismatch

        val h = hipNorms.sorted()[hipNorms.size / 2]
        val ft = footNorms.sorted()[footNorms.size / 2]
        val rad = Math.toRadians(selected.azimuthDeg(obliqueDeg))
        val cosA = cos(rad); val sinA = sin(rad)

        val frontBackFlip = (cosA > 0.3 && h < -0.14) || (cosA < -0.3 && h > 0.14)
        val leftRightFlip = (sinA > 0.3 && ft < -0.14) || (sinA < -0.3 && ft > 0.14)
        val widths = shoulderNorms.filterNotNull().sorted()
        // 側面偏轉時仍可見少量髖寬。足部側向投影強，且肩髖都窄時保留側面。
        val nearSide = abs(ft) >= 0.25 && abs(h) < 0.28 && widths.size > windowSize / 2 &&
            abs(widths[widths.size / 2]) < 0.35
        val centerVsSide = (abs(sinA) < 0.3 && abs(ft) > 0.22) || (abs(cosA) < 0.3 && abs(h) > 0.22 && !nearSide)
        val straightView = selected.isFullMetrics && abs(h) > 0.35 && abs(ft) < 0.08
        // 接近側面時髖投影會縮短。雙肩仍支持所選前後方向時，不能只靠窄髖判純側。
        val sideView = selected.isFullMetrics && widths.size > windowSize / 2
            && widths[widths.size / 2] * (if (cosA > 0) 1.0 else -1.0) <= 0.10
            && abs(h) < 0.08 && abs(ft) > 0.32
        if (!frontBackFlip && !leftRightFlip && !centerVsSide && !straightView && !sideView) {
            // 邊界視角短暫恢復時，避免反覆解除衝突並重建基準。
            pending = null
            pendingFrames = 0
            val required = if (abs(cosA) < 0.3 && abs(h) > 0.22 && nearSide) 20 else 8
            if (lastMismatch != null && ++agreementFrames >= required) lastMismatch = null
            return lastMismatch
        }
        agreementFrames = 0

        val fb = when { h > 0.12 -> 1; h < -0.12 -> -1; else -> 0 }
        val lr = when { ft > 0.12 -> 1; ft < -0.12 -> -1; else -> 0 }
        val inferred = when (fb to lr) {
            1 to 0 -> CameraPosition.BACK
            1 to 1 -> CameraPosition.BACK_RIGHT
            0 to 1 -> CameraPosition.RIGHT
            -1 to 1 -> CameraPosition.FRONT_RIGHT
            -1 to 0 -> CameraPosition.FRONT
            -1 to -1 -> CameraPosition.FRONT_LEFT
            0 to -1 -> CameraPosition.LEFT
            1 to -1 -> CameraPosition.BACK_LEFT
            else -> null
        }
        // 矛盾立即暫停，移動中需連續六次支持同一新方位才替換建議。
        if (inferred == null || inferred == selected) return lastMismatch
        pendingFrames = if (pending == inferred) pendingFrames + 1 else 1
        pending = inferred
        if (lastMismatch == null || pendingFrames >= 6) lastMismatch = inferred
        return lastMismatch
    }
}

internal class YawCalibrator {
    private val hipWidths = ArrayDeque<Double>()
    private val footLengths = ArrayDeque<Double>()
    private var smoothedDeg: Double? = null
    private var lastEstimate: Long? = null
    fun estimate(now: Long): Double? = smoothedDeg?.takeIf { lastEstimate?.let { now - it <= 1000 } == true }

    fun observe(f: PoseFrame): Double? {
        val lh = f[Halpe26.L_HIP]; val rh = f[Halpe26.R_HIP]
        if (lh.score < 0.5f || rh.score < 0.5f) return smoothedDeg
        val feet = buildList {
            if (f[Halpe26.L_HEEL].score >= 0.5f && f[Halpe26.L_BIG_TOE].score >= 0.5f) {
                add(abs(f[Halpe26.L_BIG_TOE].x - f[Halpe26.L_HEEL].x).toDouble())
            }
            if (f[Halpe26.R_HEEL].score >= 0.5f && f[Halpe26.R_BIG_TOE].score >= 0.5f) {
                add(abs(f[Halpe26.R_BIG_TOE].x - f[Halpe26.R_HEEL].x).toDouble())
            }
        }
        val footPx = feet.maxOrNull()?.takeIf { it > 2.0 } ?: return smoothedDeg
        val hipPx = abs(rh.x - lh.x).toDouble().takeIf { it > 2.0 } ?: return smoothedDeg

        hipWidths.addLast(hipPx)
        footLengths.addLast(footPx)
        if (hipWidths.size > 120) { hipWidths.removeFirst(); footLengths.removeFirst() }
        if (hipWidths.size < 20) return smoothedDeg

        lastEstimate = f.tsMs
        val hipRef = percentile70(hipWidths)
        val footRef = percentile70(footLengths)
        val rawDeg = Math.toDegrees(atan2(footRef / 0.74, hipRef)).coerceIn(20.0, 70.0)
        smoothedDeg = smoothedDeg?.let { it * 0.85 + rawDeg * 0.15 } ?: rawDeg
        return smoothedDeg
    }

    private fun percentile70(xs: Collection<Double>): Double {
        val s = xs.sorted()
        val idx = ((s.size - 1) * 0.70).toInt().coerceAtMost(s.size - 1)
        return s[idx]
    }
}
