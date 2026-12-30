package com.runsight.console.domain

import kotlin.math.abs
import kotlin.math.max

/** 門檻都是校正旋鈕：上線後依實測資料調整。 */
data class CoachingConfig(
    val warmupEndS: Int = 30,
    val baselineEndS: Int = 90,
    val sustainMs: Long = 3_000,
    val voiceCooldownMs: Long = 45_000,
    val recalibrationMs: Long = 5_000,
    val minRecalibrationSamples: Int = 20,
    val minConfidence: Double = 0.5,
    /** 舊手機未回報步態時，低於此速度視為健走／慢走暖身：凍結跑步基準計時且不發跑步姿態警報。 */
    val minRunningSpeedKmh: Double = 6.5,
    /** 配速每變化 +1 km/h，個人基準預期步頻的自然偏移量（spm）。 */
    val cadenceSpeedSlopeSpmPerKmh: Double = 3.0,
    /** 配速每變化 +1 km/h，個人基準預期前傾角的自然偏移量（度）。 */
    val leanSpeedSlopeDegPerKmh: Double = 0.6,
    val voMaxCm: Double = 10.0,
    val voBaselineFactor: Double = 1.2,
    val pelvicDropMaxDeg: Double = 8.0,
    val pelvicDropBaselineDeltaDeg: Double = 3.0,
    val balanceMaxDevPct: Double = 3.0,
    val leanMinDeg: Double = -2.0,
    val leanMaxDeg: Double = 15.0,
    val leanBaselineDeltaDeg: Double = 5.0,
    val cadenceBaselineDropSpm: Double = 5.0,
    val beltMaxDriftCm: Double = 25.0,
    /** 跨步過大門檻：著地腳踝前伸超過髖前方此距離（cm）且膝蓋過直（< overstrideMaxKneeFlexionDeg）時觸發煞車步提示。 */
    val overstrideMaxCm: Double = 22.0,
    val overstrideMaxKneeFlexionDeg: Double = 18.0,
    /** 同時偏離基準幾項算疲勞。 */
    val fatigueMinSignals: Int = 2,
    val speedStepKmh: Double = 0.5,
    val inclineStepPct: Double = 1.0,
)

/** 黃金 60 秒的個人基準（中位數）。 */
data class Baseline(
    val voCm: Double?,
    val pelvicDropDeg: Double?,
    val cadenceSpm: Double? = null,
    val leanDeg: Double? = null,
    val beltCm: Double? = null,
)

data class CoachingOutput(
    val phase: SessionPhase,
    /** 目前顯示中的建議；異常消失 3 秒後清除。 */
    val advice: CoachingAdvice?,
    /** 這一刻要播語音。冷卻中產生的建議會等冷卻結束才播。 */
    val speak: Boolean,
    /** 目前偏離個人基準的項目（振幅、骨盆、步頻、前傾），守護期以前為空。 */
    val drifted: Set<Issue> = emptySet(),
    val baseline: Baseline? = null,
    val recalibrating: Boolean = false,
    val runningS: Int = 0,
    val gaitMode: GaitMode? = null,
    val railSpeech: RailCue? = null,
    val activeRailSpeech: RailCue? = null,
    /** 跑步結束（FINISHED）時的單次跑姿摘要。 */
    val summary: RunSummary? = null,
    val steadyCadence: Int? = null,
    val recovered: Issue? = null,
    val recoverySpeech: Issue? = null,
    val activeRecovery: Issue? = null,
    val confirmedWalk: Boolean = false,
    val onboardingSpeech: OnboardingCue? = null,
    val activeOnboardingSpeech: OnboardingCue? = null,
) {
    val formDrift: Int get() = drifted.size
}

/**
 * 每收到一筆 gait.metrics（10 Hz）呼叫一次。
 *
 * 0–30 s 暖身不評分 → 30–90 s 收集基準 → 90 s 後守護：
 * 異常持續 > 3 s 給建議，語音全域冷卻 45 s。
 * 異常判定 = 絕對門檻「或」相對個人基準惡化（抓疲勞）。
 */
class GenerateCoachingAdviceUseCase(
    private val config: CoachingConfig = CoachingConfig(),
    // Synchronous clients consume a cue immediately. The Android player confirms actual start.
    private val awaitAudioStart: Boolean = false,
) {
    private val baselineSamples = mutableListOf<GaitMetrics>()
    private val baselineSpeeds = mutableListOf<Double>()
    var baseline: Baseline? = null
        private set
    var baselineSpeedKmh: Double? = null
        private set
    private var lastElapsedS = 0
    private var excludedSeconds = 0
    private var wasScoringPaused = false
    private var mode: GaitMode? = null
    private var modeAt = -1L
    private var baselineMode: GaitMode? = null
    private val onsetMs = mutableMapOf<Issue, Long>()
    private var clearSinceMs: Long? = null
    private var active: CoachingAdvice? = null
    private var spoken = false
    private var lastSpokeMs: Long? = null
    private val rail = RailCoaching()
    private val onboarding = OnboardingCoaching()

    private val feedback = CoachingFeedback(config)
    private var walkingSince: Long? = null
    private var confirmedWalk = false
    private var pendingAdvice: CoachingAdvice? = null
    private var pendingSince: Long? = null

    // Give asynchronous preparation a short reservation. An unavailable engine is not a spoken cue.
    fun voiceStarted(nowMs: Long, cue: RailCue?) {
        if (cue != null) rail.started(cue)
        if (cue == null && pendingAdvice != null && pendingAdvice == active && clearSinceMs == null) {
            feedback.started(nowMs, pendingAdvice, drift, baseline, baselineSpeedKmh)
        }
        pendingAdvice = null
        pendingSince = null
        lastSpokeMs = nowMs
    }
    private var drift = emptySet<Issue>()

    private var reference: CameraContext? = null
    private var lastSampleMs: Long? = null
    private var rebuildSince: Long? = null
    private var recalibrating = false
    private data class Evidence(val direction: Int, val side: Side?, val contact: Boolean, val signals: Set<Issue>)
    private val directions = mutableMapOf<Issue, Evidence>()

    // 單次跑步統計（供 FINISHED 時產生 RunSummary）
    private var guardedMs = 0L
    private var goodFormMs = 0L
    private var lastGuardedTickMs: Long? = null
    private var firstFatigueAtS: Int? = null
    private val issueCounts = mutableMapOf<Issue, Int>()
    private var lastDistanceM: Double? = null
    private var lastCoachingMode: CoachingMode = CoachingMode.GUARD
    private var lastSummary: RunSummary? = null

    // null 是機台或落點更新；明確的低信心封包才表示追蹤中斷。
    operator fun invoke(
        sample: GaitMetrics?,
        t: TreadmillState,
        nowMs: Long,
        coachingMode: CoachingMode = CoachingMode.GUARD,
    ): CoachingOutput {
        if (t.status == WorkoutStatus.IDLE) {
            reset()
            return CoachingOutput(SessionPhase.IDLE, null, false)
        }
        if (t.status == WorkoutStatus.FINISHED) {
            if (lastSummary == null && (lastElapsedS > 0 || t.elapsedS > 0)) {
                lastSummary = buildSummary(t)
            }
            val summary = lastSummary
            reset(keepSummary = true)
            return CoachingOutput(SessionPhase.IDLE, null, false, summary = summary)
        }
        if (lastSummary != null) lastSummary = null
        if (t.elapsedS < lastElapsedS) reset()
        val deltaS = (t.elapsedS - lastElapsedS).coerceAtLeast(0)
        lastElapsedS = t.elapsedS
        lastDistanceM = t.distanceM
        lastCoachingMode = coachingMode

        // A treadmill tick is not a new camera observation.
        feedback.checkLoad(t)
        val measured = sample?.reliable(config.minConfidence)
        if (t.status != WorkoutStatus.RUNNING || nowMs - modeAt > 600 ||
            (measured != null && (measured.gaitMode != GaitMode.WALKING ||
                reference?.let { measured.camera.changedFrom(it) } == true))) {
            walkingSince = null
            confirmedWalk = false
        }
        if (measured?.gaitMode == GaitMode.WALKING && t.status == WorkoutStatus.RUNNING) {
            val since = walkingSince ?: nowMs.also { walkingSince = it }
            confirmedWalk = nowMs - since >= config.sustainMs
        }
        if (measured != null) {
            mode = measured.gaitMode
            modeAt = nowMs
        } else if (mode != null && nowMs - modeAt > 600) mode = GaitMode.UNKNOWN
        val railDue = rail.update(measured, t, nowMs)
        val scoringPaused = t.status == WorkoutStatus.RUNNING && when (mode) {
            null -> t.speedKmh < config.minRunningSpeedKmh
            GaitMode.UNKNOWN, GaitMode.WALKING -> true
            else -> t.speedKmh <= 0
        }
        if (scoringPaused || wasScoringPaused) excludedSeconds += deltaS
        wasScoringPaused = scoringPaused
        val phase = phaseOf(t)
        fun output(formDue: Boolean = false): CoachingOutput {
            val runningS = (t.elapsedS - excludedSeconds).coerceAtLeast(0)
            val available = pendingSince?.let { nowMs - it < 5_000 } != true &&
                lastSpokeMs?.let { nowMs - it < config.voiceCooldownMs } != true
            val priority = formDue && active?.issue == Issue.BELT_DRIFT
            val sayForm = available && formDue && (priority || !rail.holding)
            val sayRail = railDue?.takeIf { available && !sayForm }
            if (sayForm) {
                rail.clearPlayback()
                onboarding.clearPlayback()
                onboarding.markCoachingAlert()
                spoken = true
            }
            if (sayRail != null) {
                rail.select(sayRail)
                onboarding.clearPlayback()
                if (sayRail != RailCue.RECOVERY) onboarding.markCoachingAlert()
            }
            val praise = if (available && measured != null && active == null && !rail.holding && sayRail == null)
                feedback.selectSpeech(nowMs) else null
            if (praise != null) onboarding.clearPlayback()
            if (sayForm || sayRail != null || praise != null) {
                pendingAdvice = active.takeIf { sayForm }
                if (awaitAudioStart) pendingSince = nowMs else voiceStarted(nowMs, sayRail)
            }
            val cameraReady = measured != null && !measured.camera.conflicted &&
                measured.camera.runnerLocked && measured.confidence in config.minConfidence..1.0
            val onboardingDue = onboarding.update(
                nowMs = nowMs,
                t = t,
                phase = phase,
                runningS = runningS,
                measured = measured.takeIf { cameraReady },
                baseline = baseline,
                recalibrating = recalibrating,
                scoringPaused = scoringPaused,
                confirmedWalk = confirmedWalk,
                hasActiveAlert = active != null,
                railHolding = rail.holding,
            )
            val onboardingAvailable = pendingSince?.let { nowMs - it < 5_000 } != true &&
                lastSpokeMs?.let { nowMs - it < OnboardingCoaching.MIN_GAP_MS } != true &&
                !sayForm && sayRail == null && praise == null && active == null && !rail.holding
            val sayOnboarding = onboardingDue?.takeIf { onboardingAvailable }
            if (sayOnboarding != null) onboarding.select(sayOnboarding, nowMs)
            // 進階訓練不建議降速／升坡。只改輸出、保留原建議，切回守護時目標仍在。
            val shown = if (coachingMode == CoachingMode.TRAIN)
                active?.copy(targetSpeedKmh = null, targetInclinePct = null) else active
            return CoachingOutput(phase, shown, sayForm, drift, baseline, recalibrating,
                runningS, mode, sayRail, rail.playing,
                steadyCadence = if (phase == SessionPhase.WARMUP || phase == SessionPhase.BASELINE) feedback.steadyCadence() else null,
                recovered = feedback.display(nowMs), recoverySpeech = praise, activeRecovery = feedback.speaking,
                confirmedWalk = confirmedWalk, onboardingSpeech = sayOnboarding, activeOnboardingSpeech = onboarding.playing)
        }
        if (mode == GaitMode.SLOW_JOG || mode == GaitMode.RUNNING) {
            if (baselineMode != null && mode != baselineMode) {
                clearBaseline()
                clearAdvice()
                recalibrating = phase == SessionPhase.GUARDING
            }
            baselineMode = mode
        }
        if (sample != null) {
            val camera = sample.camera
            val old = reference
            if (old != null && (camera.changedFrom(old) || camera.conflicted != old.conflicted)) {
                clearBaseline()
                clearAdvice()
                recalibrating = phase != SessionPhase.WARMUP
                reference = null
            }
            if (reference?.yawDeg == null) reference = camera
        }
        if (scoringPaused || t.status != WorkoutStatus.RUNNING || lastSampleMs?.let { nowMs - it > 600 } == true) {
            clearAdvice()
            lastGuardedTickMs = null
            if (recalibrating) clearBaseline()
            lastSampleMs = null
            if (scoringPaused || t.status != WorkoutStatus.RUNNING) return output()
        }
        val m = measured ?: return output()
        lastSampleMs = nowMs
        if (m.camera.conflicted || m.confidence !in config.minConfidence..1.0 ||
            (m.cadenceSpm == null && m.pelvicDropMaxDeg == null && m.trunkLeanDeg == null &&
                m.verticalOscillationCm == null && m.balanceLeftPct == null && m.overstrideCm == null)) {
            clearAdvice()
            if (recalibrating) clearBaseline()
            return output()
        }
        if (rail.holding) feedback.clear() else feedback.observe(nowMs, m)
        if (phase == SessionPhase.GUARDING && baseline == null && baselineSamples.isEmpty()) recalibrating = true
        if (phase == SessionPhase.BASELINE || recalibrating) {
            if (recalibrating && rebuildSince == null) rebuildSince = nowMs
            baselineSamples += m
            baselineSpeeds += t.speedKmh
            if (recalibrating && nowMs - (rebuildSince ?: nowMs) >= config.recalibrationMs &&
                baselineSamples.size >= config.minRecalibrationSamples) {
                recalibrating = false
                if (phase == SessionPhase.GUARDING) baseline = buildBaseline()
            }
            return output()
        }
        if (phase == SessionPhase.GUARDING) {
            if (baseline == null) baseline = buildBaseline()
            evaluate(m, t, nowMs, coachingMode)
            recordGuardedStats(nowMs, (t.elapsedS - excludedSeconds).coerceAtLeast(0))
        }
        val speak = active != null && clearSinceMs == null && !spoken
        return output(speak)
    }

    private fun phaseOf(t: TreadmillState): SessionPhase {
        if (t.status == WorkoutStatus.IDLE || t.status == WorkoutStatus.FINISHED) return SessionPhase.IDLE
        val runningS = (t.elapsedS - excludedSeconds).coerceAtLeast(0)
        return when {
            runningS < config.warmupEndS -> SessionPhase.WARMUP
            runningS < config.baselineEndS -> SessionPhase.BASELINE
            else -> SessionPhase.GUARDING
        }
    }

    private fun evaluate(m: GaitMetrics, t: TreadmillState, nowMs: Long, coachingMode: CoachingMode) {
        val worse = degraded(m, t)
        val priority = m.camera.priority
        if (rail.holding && active != null && active?.issue != Issue.BELT_DRIFT) clearAdvice()
        val issues = detect(m, worse)
        val oblique = m.camera.position?.oblique == true
        // 單一斜角無法分離側移和前傾，不能用它湊足疲勞訊號。
        drift = if (oblique) worse - Issue.TRUNK_LEAN else worse
        for (issue in Issue.entries) {
            if (issue !in issues) {
                onsetMs.remove(issue)
                directions.remove(issue)
                continue
            }
            val cue = adviceFor(issue, m, t, nowMs, coachingMode)
            val key = Evidence(cue.direction, cue.side, cue.usesContactTime,
                if (issue == Issue.FORM_FATIGUE) drift else emptySet())
            val previous = directions.put(issue, key)
            if (previous != key) onsetMs[issue] = nowMs
            if (active?.issue == issue && (active?.direction != cue.direction || active?.side != cue.side ||
                    active?.usesContactTime != cue.usesContactTime || (previous != null && previous.signals != key.signals))) {
                active = null
                clearSinceMs = null
            }
        }
        // 缺少判斷所需的資料時，立即撤回舊提示，不能沿用正常恢復的三秒緩衝。
        if (active?.issue?.let { !observable(it, m) } == true) {
            active = null
            clearSinceMs = null
        }
        active?.let { a ->
            if (a.issue in issues) {
                clearSinceMs = null
            } else {
                val since = clearSinceMs ?: nowMs.also { clearSinceMs = it }
                if (nowMs - since >= config.sustainMs) {
                    active = null
                    clearSinceMs = null
                }
            }
        }

        // 優先序更高的問題（例如單項前傾惡化成整體疲勞）直接取代目前的建議。
        val due = priority.firstOrNull { issue ->
            onsetMs[issue]?.let { nowMs - it >= config.sustainMs } == true
        }
        if (due != null && (active == null || priority.indexOf(due) < priority.indexOf(active!!.issue))) {
            active = adviceFor(due, m, t, nowMs, coachingMode)
            clearSinceMs = null
            spoken = false
            issueCounts[due] = (issueCounts[due] ?: 0) + 1
        }
        feedback.check(nowMs, m, issues, active)
    }

    /** 相對個人基準惡化的項目（依目前配速相對基準配速做線性生理補償）。 */
    private fun degraded(m: GaitMetrics, t: TreadmillState): Set<Issue> = buildSet {
        val b = baseline ?: return@buildSet
        val dv = baselineSpeedKmh?.let { t.speedKmh - it } ?: 0.0
        val drop = m.pelvicDropMaxDeg?.let { max(it.left, it.right) }
        if (drop != null && b.pelvicDropDeg != null && drop > b.pelvicDropDeg + config.pelvicDropBaselineDeltaDeg) add(Issue.PELVIC_DROP)
        if (m.verticalOscillationCm != null && b.voCm != null && m.verticalOscillationCm > b.voCm * config.voBaselineFactor) add(Issue.VERTICAL_OSCILLATION_HIGH)
        val expectedCadence = b.cadenceSpm?.let { it + dv * config.cadenceSpeedSlopeSpmPerKmh }
        if (m.cadenceSpm != null && expectedCadence != null && m.cadenceSpm < expectedCadence - config.cadenceBaselineDropSpm) add(Issue.CADENCE_LOW)
        val expectedLean = b.leanDeg?.let { it + dv * config.leanSpeedSlopeDegPerKmh }
        if (m.trunkLeanDeg != null && expectedLean != null && abs(m.trunkLeanDeg - expectedLean) > config.leanBaselineDeltaDeg) add(Issue.TRUNK_LEAN)
    }

    private fun observable(issue: Issue, m: GaitMetrics): Boolean = when (issue) {
        Issue.PELVIC_DROP -> m.pelvicDropMaxDeg != null
        Issue.TRUNK_LEAN, Issue.CHECK_SIDE_VIEW -> m.trunkLeanDeg != null
        Issue.OVERSTRIDE -> m.overstrideCm != null && m.kneeFlexionDeg != null
        Issue.BELT_DRIFT -> m.beltPositionCm != null
        Issue.ASYMMETRY -> m.hasReliableTimingView && m.balanceLeftPct != null
        Issue.CADENCE_LOW -> m.cadenceSpm != null
        Issue.VERTICAL_OSCILLATION_HIGH -> m.verticalOscillationCm != null
        Issue.FORM_FATIGUE -> listOfNotNull(m.cadenceSpm, m.pelvicDropMaxDeg, m.verticalOscillationCm,
            m.trunkLeanDeg.takeUnless { m.camera.position?.oblique == true }).size >= config.fatigueMinSignals
    }

    private fun detect(m: GaitMetrics, worse: Set<Issue>): Set<Issue> = buildSet {
        val oblique = m.camera.position?.oblique == true
        beltDriftCm(m)?.let { if (abs(it) > config.beltMaxDriftCm) add(Issue.BELT_DRIFT) }
        if (rail.holding) return@buildSet
        if (worse.count { !oblique || it != Issue.TRUNK_LEAN } >= config.fatigueMinSignals) add(Issue.FORM_FATIGUE)
        m.pelvicDropMaxDeg?.let { d ->
            if (max(d.left, d.right) > config.pelvicDropMaxDeg || Issue.PELVIC_DROP in worse) add(Issue.PELVIC_DROP)
        }
        m.overstrideCm?.let { over ->
            val stiffKnee = m.kneeFlexionDeg?.let { it < config.overstrideMaxKneeFlexionDeg } == true
            if (over > config.overstrideMaxCm && stiffKnee) add(Issue.OVERSTRIDE)
        }
        // Compare both jogging and running with the runner's speed-adjusted baseline.
        if (Issue.CADENCE_LOW in worse) add(Issue.CADENCE_LOW)
        m.verticalOscillationCm?.let { vo ->
            if (vo > config.voMaxCm || Issue.VERTICAL_OSCILLATION_HIGH in worse) add(Issue.VERTICAL_OSCILLATION_HIGH)
        }
        m.trunkLeanDeg?.let {
            if (it > config.leanMaxDeg || it < config.leanMinDeg || Issue.TRUNK_LEAN in worse) {
                add(if (oblique) Issue.CHECK_SIDE_VIEW else Issue.TRUNK_LEAN)
            }
        }
        // Do not assign a side when framing or camera geometry needs correction.
        if (m.hasReliableTimingView) {
            m.balanceLeftPct?.let { if (abs(it - 50) > config.balanceMaxDevPct) add(Issue.ASYMMETRY) }
        }
    }

    private fun beltDriftCm(m: GaitMetrics) = m.beltPositionCm?.let { p -> baseline?.beltCm?.let { p - it } }

    private fun adviceFor(
        issue: Issue,
        m: GaitMetrics,
        t: TreadmillState,
        nowMs: Long,
        coachingMode: CoachingMode,
    ): CoachingAdvice {
        fun advice(speed: Double? = null, incline: Double? = null, direction: Int = 0, side: Side? = null) =
            CoachingAdvice(issue, nowMs, t.speedKmh, t.inclinePct, speed, incline, direction, side,
                issue == Issue.ASYMMETRY && m.groundContactMs != null, slowJog = mode == GaitMode.SLOW_JOG)
        val slower = if (coachingMode == CoachingMode.GUARD) (t.speedKmh - config.speedStepKmh).coerceAtLeast(0.0) else null
        val steeper = if (coachingMode == CoachingMode.GUARD) t.inclinePct + config.inclineStepPct else null
        return when (issue) {
            Issue.FORM_FATIGUE -> advice(speed = slower)
            Issue.PELVIC_DROP -> {
                val drop = requireNotNull(m.pelvicDropMaxDeg)
                val support = when {
                    // 膝踝可支援下沉量測，足部時序不足時只給整體提示。
                    !m.hasReliableTimingView || (m.stepTimeMs == null && m.groundContactMs == null) -> null
                    abs(drop.left - drop.right) < 1.0 -> null
                    drop.left > drop.right -> Side.LEFT
                    else -> Side.RIGHT
                }
                advice(speed = slower, side = support)
            }
            Issue.ASYMMETRY -> advice(side = if (requireNotNull(m.balanceLeftPct) > 50) Side.LEFT else Side.RIGHT)
            Issue.VERTICAL_OSCILLATION_HIGH -> advice(incline = steeper)
            Issue.TRUNK_LEAN -> {
                val lean = requireNotNull(m.trunkLeanDeg)
                val expected = (baseline?.leanDeg ?: 0.0) +
                    (t.speedKmh - (baselineSpeedKmh ?: t.speedKmh)) * config.leanSpeedSlopeDegPerKmh
                advice(direction = when {
                    lean > config.leanMaxDeg -> 1
                    lean < config.leanMinDeg -> -1
                    lean < expected -> -1
                    else -> 1
                })
            }
            Issue.BELT_DRIFT -> advice(direction = if ((beltDriftCm(m) ?: 0.0) < 0) -1 else 1)
            Issue.OVERSTRIDE, Issue.CADENCE_LOW, Issue.CHECK_SIDE_VIEW -> advice()
        }
    }

    private fun buildBaseline(): Baseline {
        fun List<Double>.median() = if (isEmpty()) null else sorted()[size / 2]
        baselineSpeedKmh = baselineSpeeds.median()
        baselineSpeeds.clear()
        return Baseline(
            voCm = baselineSamples.mapNotNull { it.verticalOscillationCm }.median(),
            pelvicDropDeg = baselineSamples.mapNotNull { it.pelvicDropMaxDeg?.let { d -> max(d.left, d.right) } }.median(),
            cadenceSpm = baselineSamples.mapNotNull { it.cadenceSpm }.median(),
            leanDeg = baselineSamples.mapNotNull { it.trunkLeanDeg }.median(),
            beltCm = baselineSamples.mapNotNull { it.beltPositionCm }.median(),
        ).also { baselineSamples.clear() }
    }

    private fun clearBaseline() {
        baselineSamples.clear()
        baselineSpeeds.clear()
        baseline = null
        baselineSpeedKmh = null
        rebuildSince = null
    }

    private fun clearAdvice() {
        feedback.clear()
        pendingAdvice = null
        onsetMs.clear()
        directions.clear()
        clearSinceMs = null
        active = null
        spoken = false
        drift = emptySet()
    }

    private fun recordGuardedStats(nowMs: Long, runningS: Int) {
        lastGuardedTickMs?.let { prev ->
            if (nowMs > prev) {
                val dt = (nowMs - prev).coerceAtMost(1_000L)
                guardedMs += dt
                if (active == null && drift.isEmpty()) goodFormMs += dt
            }
        }
        lastGuardedTickMs = nowMs
        if (firstFatigueAtS == null && active?.issue == Issue.FORM_FATIGUE) {
            firstFatigueAtS = runningS
        }
    }

    private fun buildSummary(t: TreadmillState): RunSummary {
        val totalElapsedS = max(lastElapsedS, t.elapsedS)
        val guardedS = (guardedMs / 1_000L).toInt()
        val goodPct = if (guardedS >= 5 && guardedMs > 0) {
            ((goodFormMs * 100.0) / guardedMs).toInt().coerceIn(0, 100)
        } else null
        val topIssues = issueCounts.entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key to it.value }
        return RunSummary(
            totalElapsedS = totalElapsedS,
            runningS = (totalElapsedS - excludedSeconds).coerceAtLeast(0),
            guardedS = guardedS,
            goodFormPct = goodPct,
            firstFatigueAtS = firstFatigueAtS,
            topIssues = topIssues,
            railHoldCount = rail.holdCount,
            railHoldS = (rail.totalHoldMs / 1_000L).toInt(),
            baseline = baseline,
            distanceM = t.distanceM ?: lastDistanceM,
            mode = lastCoachingMode,
        )
    }

    private fun reset(keepSummary: Boolean = false) {
        clearBaseline()
        clearAdvice()
        reference = null
        recalibrating = false
        lastSampleMs = null
        lastElapsedS = 0
        excludedSeconds = 0
        wasScoringPaused = false
        mode = null
        modeAt = -1L
        walkingSince = null
        confirmedWalk = false
        baselineMode = null
        pendingSince = null
        lastSpokeMs = null
        rail.resetSession()
        onboarding.reset()
        guardedMs = 0L
        goodFormMs = 0L
        lastGuardedTickMs = null
        firstFatigueAtS = null
        issueCounts.clear()
        lastDistanceM = null
        if (!keepSummary) lastSummary = null
    }
}
