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
    override val armSwing get() = motion.axes[0]
    override val handSwing get() = motion.axes[1]
    override val hipTurn get() = motion.axes[2]
    override val kneeTravel get() = motion.axes[3]
    override val ankleTravel get() = motion.axes[4]
    override val ankleHeight get() = motion.axes[5]
    override fun grip(left: Boolean) = motion.grip(left)
    override val rail get() = motion.rail
    private val choreographer = Choreographer.getInstance()
    private var due = 0L
    private var previous = 0L
    private var posted = false
    private var active = false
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
    private var drop = ""
    private var cadence = ""
    private var vo = ""
    private var angle = ""
    private val hipLabel = context.getString(R.string.setup_pelvis)
    private val leanLabel = context.getString(R.string.setup_lean)
    private val bounceLabel = context.getString(R.string.setup_bounce)
    private val cadenceLabel = context.getString(R.string.setup_cadence)
    private val holdLabel = context.getString(R.string.rail_hold)
    private val tracking = context.getString(R.string.tracking_needed)

    fun bind(m: GaitMetrics, ui: CoachUi, slow: Boolean) {
        val input = m.motion ?: return
        val spm = m.cadenceSpm ?: return
        motion.accept(input, spm, System.nanoTime()/1_000_000)
        sample = m
        val mode = ui.coaching.gaitMode
        val walking = mode == GaitMode.WALKING || (mode == null && slow)
        if (mode != GaitMode.UNKNOWN) {
            runningPose = mode == GaitMode.RUNNING
            useStridePose = walking || mode == GaitMode.SLOW_JOG || runningPose
            targetFlex = m.kneeFlexionDeg?.toFloat()?.coerceIn(14f,40f) ?: 24f
            targetWalk = if (walking) 1f else 0f
            val gct = m.groundContactMs
            // A support fraction spans one full same-foot cycle. Walking GCT is not on the wire.
            targetDuty = when {
                walking -> (.61f - (spm.toFloat()-95f)*.0012f).coerceIn(.54f,.63f)
                runningPose && gct != null -> ((gct.left+gct.right)*spm/240000).toFloat().coerceIn(.235f,.435f)
                runningPose -> .31f
                gct != null -> ((gct.left+gct.right)*spm/240000).toFloat().coerceIn(.31f,.46f)
                else -> .38f
            }
            if (!active) { walkMix = targetWalk; supportFraction = targetDuty; landingFlex = targetFlex }
        }
        val length = ui.economy?.stepLengthM
        targetTravel = if (length != null && length.isFinite()) (length*292).toFloat().coerceIn(116f,if (runningPose) 226f else 206f) else 175f
        if (!active) beltTravel = targetTravel
        targetStride = when {
            walking -> .32f
            mode == GaitMode.SLOW_JOG -> ((spm-70)/140).toFloat().coerceIn(.40f, .69f)
            mode == GaitMode.UNKNOWN -> .45f
            else -> ((spm-70)/100).toFloat().coerceIn(.42f, 1f)
        }
        if (!active) strideScale = targetStride
        val issue = ui.coaching.advice?.issue
        hipAlert = issue == Issue.PELVIC_DROP
        focus = when {
            m.setup?.hint == "feet" -> Focus.FEET
            m.pelvicTiltDeg != null && m.pelvicDropMaxDeg != null -> Focus.HIPS
            m.camera.position?.sideOn == true && m.trunkLeanDeg != null -> Focus.LEAN
            else -> Focus.RHYTHM
        }
        fun value(v: Double?, suffix: String) = v?.let { "%.1f".format(it) + suffix } ?: "—"
        drop = value(m.pelvicDropMaxDeg?.let { max(it.left,it.right) }, "°")
        cadence = "${spm.roundToInt()} spm"
        vo = value(m.verticalOscillationCm, " cm")
        angle = value(m.trunkLeanDeg?.takeIf { m.camera.position?.sideOn == true }, "°")
        label = context.getString(R.string.motion_estimated)
        foot = ui.steps.lastOrNull()?.first?.lateralOffsetCm?.let {
            context.getString(R.string.live_foot, value(it, " cm"))
        }.orEmpty()
        belt = m.beltPositionCm?.let { pos -> ui.coaching.baseline?.beltCm?.let {
            context.getString(R.string.live_belt, value(pos-it, " cm"))
        }}.orEmpty()
        schedule()
    }

    private fun schedule() {
        if (!posted && isAttachedToWindow && sample != null) {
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
            val m = sample ?: return
            val dt = if (previous == 0L) 0L else n - previous
            previous = n
            // Back off only the illustration under sustained missed updates.
            budget = (budget + if (dt > 46_000_000) 3 else -1).coerceIn(0, 30)
            if (budget >= 24) period = 50_000_000L
            due = if (n > due + period) n + period else due + period
            active = motion.advance(n / 1_000_000)
            invalidate()
            if (!active) return
            seconds = (n % 60_000_000_000L) / 1e9f
            showContact = motion.anchored
            phase = motion.phase
            val k = if (dt == 0L) 1f else 1f - exp(-dt / 85_000_000f)
            landingFlex += k * (targetFlex - landingFlex)
            walkMix += k * (targetWalk - walkMix)
            supportFraction += k * (targetDuty - supportFraction)
            beltTravel += k * (targetTravel - beltTravel)
            strideScale += k * (targetStride - strideScale)
            tilt += k * ((m.pelvicTiltDeg?.toFloat() ?: 0f) - tilt)
            bounce += k * ((m.verticalOscillationCm?.toFloat() ?: 0f) - bounce)
            lean += k * ((m.trunkLeanDeg?.takeIf { m.camera.position?.sideOn == true }?.toFloat() ?: 4f) - lean)
        }
        schedule()
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        if (!active) {
            txt(tracking, 10f, height*.5f, 16f, dim)
            return@with
        }
        save()
        val scale = min(width / 900f, height / 410f)
        translate((width - scale*900f)/2, (height - scale*410f)/2 - 78f*scale)
        scale(scale,scale)
        rule(450f,92f,450f,468f,line)
        shadow(226f); shadow(679f)
        prepareStride()
        runner(226f,true); runner(679f,false)
        metric(hipLabel,12f,239f,drop,if(hipAlert)gold else cyan)
        metric(leanLabel,778f,146f,angle)
        metric(bounceLabel,465f,225f,vo)
        metric(cadenceLabel,780f,365f,cadence,teal)
        txt(if (rail) holdLabel else label, 12f,110f,14f,dim,true)
        txt(foot,12f,426f,14f,dim)
        txt(belt,466f,456f,14f,dim)
        restore()
    }
}
