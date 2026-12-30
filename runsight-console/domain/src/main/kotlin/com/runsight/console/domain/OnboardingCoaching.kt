package com.runsight.console.domain

enum class OnboardingCue(val clipId: String) {
    WELCOME("coach_welcome"),
    CAMERA_CHECK("coach_onboarding_camera"),
    WALKING_WARMUP("coach_onboarding_walk"),
    BASELINE_START("coach_onboarding_baseline"),
    GUARDING_READY("coach_onboarding_guarding"),
    STEADY_FORM("coach_onboarding_steady"),
}

/**
 * 前幾分鐘的階段語音引導（歡迎、鏡頭確認、健走暖身、進入基準、開始守護、穩定肯定）。
 * 每項在單次跑步中最多播報一次，不佔用 45 秒跑姿異常冷卻，且優先權低於異常與扶握提示。
 */
internal class OnboardingCoaching(
    private val cameraCheckDelayMs: Long = 6_000L,
    private val walkingHintDelayMs: Long = 45_000L,
    private val steadyFormDelayMs: Long = 90_000L,
    private val minGapMs: Long = MIN_GAP_MS,
) {
    private val spoken = mutableSetOf<OnboardingCue>()
    private var runningStartedAtMs: Long? = null
    private var sawReliableFrame = false
    private var walkingWarmupSinceMs: Long? = null
    private var cleanGuardingMs = 0L
    private var lastCleanTickMs: Long? = null
    private var anyCoachingAlert = false
    private var lastOnboardingSpokeMs: Long? = null

    var playing: OnboardingCue? = null
        private set

    fun reset() {
        spoken.clear()
        runningStartedAtMs = null
        sawReliableFrame = false
        walkingWarmupSinceMs = null
        cleanGuardingMs = 0L
        lastCleanTickMs = null
        anyCoachingAlert = false
        lastOnboardingSpokeMs = null
        playing = null
    }

    fun clearPlayback() {
        playing = null
    }

    fun markCoachingAlert() {
        anyCoachingAlert = true
        lastCleanTickMs = null
    }

    fun select(cue: OnboardingCue, nowMs: Long) {
        spoken += cue
        playing = cue
        lastOnboardingSpokeMs = nowMs
    }

    fun update(
        nowMs: Long,
        t: TreadmillState,
        phase: SessionPhase,
        runningS: Int,
        measured: GaitMetrics?,
        baseline: Baseline?,
        recalibrating: Boolean,
        scoringPaused: Boolean,
        confirmedWalk: Boolean,
        hasActiveAlert: Boolean,
        railHolding: Boolean,
    ): OnboardingCue? {
        if (t.status != WorkoutStatus.RUNNING) {
            walkingWarmupSinceMs = null
            lastCleanTickMs = null
            playing = null
            return null
        }
        val started = runningStartedAtMs ?: nowMs.also { runningStartedAtMs = it }
        if (measured != null) sawReliableFrame = true

        if (phase == SessionPhase.WARMUP && runningS == 0 && measured != null && (confirmedWalk || scoringPaused)) {
            if (walkingWarmupSinceMs == null) walkingWarmupSinceMs = nowMs
        } else {
            walkingWarmupSinceMs = null
        }

        if (phase == SessionPhase.GUARDING && baseline != null && !recalibrating &&
            measured != null && !hasActiveAlert && !railHolding && !anyCoachingAlert
        ) {
            lastCleanTickMs?.let { prev ->
                if (nowMs > prev) cleanGuardingMs += (nowMs - prev).coerceAtMost(1_000L)
            }
            lastCleanTickMs = nowMs
        } else {
            lastCleanTickMs = null
        }

        if (lastOnboardingSpokeMs?.let { nowMs - it < minGapMs } == true) return null

        return when {
            OnboardingCue.WELCOME !in spoken && phase == SessionPhase.WARMUP && measured != null ->
                OnboardingCue.WELCOME

            OnboardingCue.CAMERA_CHECK !in spoken && !sawReliableFrame && nowMs - started >= cameraCheckDelayMs ->
                OnboardingCue.CAMERA_CHECK

            OnboardingCue.WALKING_WARMUP !in spoken && phase == SessionPhase.WARMUP && runningS == 0 &&
                walkingWarmupSinceMs?.let { nowMs - it >= walkingHintDelayMs } == true ->
                OnboardingCue.WALKING_WARMUP

            OnboardingCue.BASELINE_START !in spoken && phase == SessionPhase.BASELINE && !recalibrating && measured != null ->
                OnboardingCue.BASELINE_START

            OnboardingCue.GUARDING_READY !in spoken && phase == SessionPhase.GUARDING &&
                baseline != null && !recalibrating && measured != null ->
                OnboardingCue.GUARDING_READY

            OnboardingCue.STEADY_FORM !in spoken && OnboardingCue.GUARDING_READY in spoken &&
                phase == SessionPhase.GUARDING && !anyCoachingAlert && !hasActiveAlert &&
                !railHolding && measured != null && cleanGuardingMs >= steadyFormDelayMs ->
                OnboardingCue.STEADY_FORM

            else -> null
        }
    }

    companion object {
        const val MIN_GAP_MS = 8_000L
    }
}
