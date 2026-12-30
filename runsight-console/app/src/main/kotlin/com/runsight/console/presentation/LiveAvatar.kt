package com.runsight.console.presentation

import android.content.Context
import android.graphics.Canvas
import android.view.Choreographer
import com.runsight.console.R
import com.runsight.console.domain.*
import kotlin.math.*

/** View-local animation: a display tick never mutates the Compose screen or treadmill state. */
internal class LiveAvatar(context: Context) : AvatarRig(context), Choreographer.FrameCallback {
    private val motion = MotionClock()
    private val fallbackAxes = FloatArray(6)
    private var usingFallback = false
    override val armSwing get() = if (usingFallback) fallbackAxes[0] else motion.axes[0]
    override val handSwing get() = if (usingFallback) fallbackAxes[1] else motion.axes[1]
    override val hipTurn get() = if (usingFallback) fallbackAxes[2] else motion.axes[2]
    override val kneeTravel get() = if (usingFallback) fallbackAxes[3] else motion.axes[3]
    override val ankleTravel get() = if (usingFallback) fallbackAxes[4] else motion.axes[4]
    override val ankleHeight get() = if (usingFallback) fallbackAxes[5] else motion.axes[5]
    override fun grip(left: Boolean) = if (usingFallback) 0f else motion.grip(left)
    override val rail get() = !usingFallback && motion.rail
    private val choreographer = Choreographer.getInstance()
    private var due = 0L
    private var previous = 0L
    private var posted = false
    private var active = false
    private var isRunning = false
    private var hasLiveMotion = false
    private var fallbackCadence = 0f

    init { standing = true }
    private var targetFlex = 24f
    private var targetStride = 1f
    private var targetWalk = 0f
    private var targetDuty = .38f
    private var targetTravel = 180f
    private var budget = 0
    private var period = 33_333_333L
    private var sample: GaitMetrics? = null
    private var label = ""
    private var foot = ""
    private var belt = ""
    private var drop = "—"
    private var cadence = "—"
    private var vo = "—"
    private var angle = "—"
    private val hipLabel = context.getString(R.string.setup_pelvis)
    private val leanLabel = context.getString(R.string.setup_lean)
    private val bounceLabel = context.getString(R.string.setup_bounce)
    private val cadenceLabel = context.getString(R.string.setup_cadence)
    private val holdLabel = context.getString(R.string.rail_hold)
    private val tracking = context.getString(R.string.tracking_needed)

    fun bind(m: GaitMetrics?, ui: CoachUi, running: Boolean, slow: Boolean) {
        isRunning = running
        sample = m
        val spm = m?.cadenceSpm?.takeIf { it in 30.0..300.0 }
        val input = m?.motion
        if (running && input != null && spm != null) {
            motion.accept(input, spm, System.nanoTime() / 1_000_000)
            hasLiveMotion = true
            fallbackCadence = 0f
        } else if (running && spm != null) {
            hasLiveMotion = false
            fallbackCadence = spm.toFloat()
        } else {
            hasLiveMotion = false
            fallbackCadence = 0f
        }
        val mode = ui.coaching.gaitMode
        val walking = mode == GaitMode.WALKING || (mode == null && slow)
        if (running && spm != null) {
            if (mode != GaitMode.UNKNOWN) {
                runningPose = mode == GaitMode.RUNNING
                useStridePose = walking || mode == GaitMode.SLOW_JOG || runningPose
                targetFlex = m.kneeFlexionDeg?.toFloat()?.coerceIn(14f, 40f) ?: 24f
                targetWalk = if (walking) 1f else 0f
                val gct = m.groundContactMs
                // A support fraction spans one full same-foot cycle. Walking GCT is not on the wire.
                targetDuty = when {
                    walking -> (.61f - (spm.toFloat() - 95f) * .0012f).coerceIn(.54f, .63f)
                    runningPose && gct != null -> ((gct.left + gct.right) * spm / 240000).toFloat().coerceIn(.235f, .435f)
                    runningPose -> .31f
                    gct != null -> ((gct.left + gct.right) * spm / 240000).toFloat().coerceIn(.31f, .46f)
                    else -> .38f
                }
                if (!active) { walkMix = targetWalk; supportFraction = targetDuty; landingFlex = targetFlex }
            }
            val length = ui.economy?.stepLengthM
            targetTravel = if (length != null && length.isFinite()) (length * 292).toFloat().coerceIn(116f, if (runningPose) 226f else 206f) else 175f
            if (!active) beltTravel = targetTravel
            targetStride = when {
                walking -> .32f
                mode == GaitMode.SLOW_JOG -> ((spm - 70) / 140).toFloat().coerceIn(.40f, .69f)
                mode == GaitMode.UNKNOWN -> .45f
                else -> ((spm - 70) / 100).toFloat().coerceIn(.42f, 1f)
            }
            if (!active) strideScale = targetStride
        }
        val issue = ui.coaching.advice?.issue
        hipAlert = running && issue == Issue.PELVIC_DROP
        focus = if (!running || m == null) Focus.FRAMING else when {
            m.setup?.hint == "feet" -> Focus.FEET
            m.pelvicTiltDeg != null && m.pelvicDropMaxDeg != null -> Focus.HIPS
            (m.camera.position?.sideOn == true || ui.peer?.mock == true) && m.trunkLeanDeg != null -> Focus.LEAN
            else -> Focus.RHYTHM
        }
        fun value(v: Double?, suffix: String) = v?.let { "%.1f".format(it) + suffix } ?: "—"
        drop = value(m?.pelvicDropMaxDeg?.let { max(it.left, it.right) }, "°")
        cadence = spm?.takeIf { running }?.let { "${it.roundToInt()} spm" } ?: "—"
        vo = value(m?.verticalOscillationCm, " cm")
        angle = value(m?.trunkLeanDeg?.takeIf { m.camera.position?.sideOn == true || ui.peer?.mock == true }, "°")
        label = when {
            !running -> ""
            spm != null -> context.getString(R.string.motion_estimated)
            else -> tracking
        }
        foot = ui.steps.lastOrNull()?.first?.lateralOffsetCm?.let {
            context.getString(R.string.live_foot, value(it, " cm"))
        }.orEmpty()
        belt = m?.beltPositionCm?.let { pos -> ui.coaching.baseline?.beltCm?.let {
            context.getString(R.string.live_belt, value(pos - it, " cm"))
        }}.orEmpty()
        schedule()
    }

    private fun schedule() {
        if (!posted && isAttachedToWindow) {
            posted = true
            choreographer.postFrameCallback(this)
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); schedule() }
    override fun onDetachedFromWindow() {
        choreographer.removeFrameCallback(this)
        posted = false
        super.onDetachedFromWindow()
    }
    override fun doFrame(n: Long) {
        posted = false
        if (n + 2_000_000 >= due) {
            val dt = if (previous == 0L) 0L else n - previous
            previous = n
            // Back off only the illustration under sustained missed updates.
            budget = (budget + if (dt > 46_000_000) 3 else -1).coerceIn(0, 30)
            if (budget >= 24) period = 50_000_000L
            due = if (n > due + period) n + period else due + period
            seconds = (n % 60_000_000_000L) / 1e9f
            val m = sample
            val motionActive = isRunning && hasLiveMotion && motion.advance(n / 1_000_000)
            if (motionActive && m != null) {
                usingFallback = false
                standing = false
                active = true
                showContact = motion.anchored
                phase = motion.phase
                interpolate(m, dt)
            } else if (isRunning && fallbackCadence > 0f && m != null) {
                usingFallback = true
                standing = false
                active = true
                showContact = false
                val dtSec = (dt.coerceIn(0, 200_000_000L)) / 1e9f
                phase = (phase + dtSec * fallbackCadence / 120f) % 1f
                val t = phase * 6.2831853f
                for (i in fallbackAxes.indices) {
                    fallbackAxes[i] = cos(t + when (i) { 0, 1 -> .43f; 5 -> -.45f; else -> .55f })
                }
                interpolate(m, dt)
            } else {
                usingFallback = false
                standing = true
                active = false
                showContact = false
                runningPose = false
                useStridePose = false
            }
            invalidate()
        }
        schedule()
    }

    private fun interpolate(m: GaitMetrics, dt: Long) {
        val k = if (dt == 0L) 1f else 1f - exp(-dt / 85_000_000f)
        landingFlex += k * (targetFlex - landingFlex)
        walkMix += k * (targetWalk - walkMix)
        supportFraction += k * (targetDuty - supportFraction)
        beltTravel += k * (targetTravel - beltTravel)
        strideScale += k * (targetStride - strideScale)
        tilt += k * ((m.pelvicTiltDeg?.toFloat() ?: 0f) - tilt)
        bounce += k * ((m.verticalOscillationCm?.toFloat() ?: 0f) - bounce)
        lean += k * ((m.trunkLeanDeg?.takeIf { m.camera.position?.sideOn == true || m.camera.position == null }?.toFloat() ?: 4f) - lean)
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        save()
        val scale = min(width / 900f, height / 410f)
        translate((width - scale * 900f) / 2, (height - scale * 410f) / 2 - 78f * scale)
        scale(scale, scale)
        rule(450f, 92f, 450f, 468f, line)
        shadow(226f); shadow(679f)
        prepareStride()
        runner(226f, true); runner(679f, false)
        metric(hipLabel, 12f, 239f, drop, if (hipAlert) gold else blue)
        metric(leanLabel, 778f, 146f, angle)
        metric(bounceLabel, 465f, 225f, vo)
        metric(cadenceLabel, 780f, 365f, cadence, teal)
        val caption = when {
            rail -> holdLabel
            isRunning && !active -> tracking
            else -> label
        }
        if (caption.isNotEmpty()) txt(caption, 12f, 110f, 16f, dim, true)
        txt(foot, 12f, 426f, 16f, dim)
        txt(belt, 466f, 456f, 16f, dim)
        restore()
    }
}
