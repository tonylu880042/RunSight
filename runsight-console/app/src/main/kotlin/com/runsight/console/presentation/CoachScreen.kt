package com.runsight.console.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.runsight.console.R
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.runsight.console.domain.CoachingConfig
import com.runsight.console.domain.CoachingMode
import com.runsight.console.domain.GaitMode
import com.runsight.console.domain.Issue
import com.runsight.console.domain.SessionPhase
import com.runsight.console.domain.Side
import com.runsight.console.domain.TreadmillLink
import com.runsight.console.domain.WorkoutStatus
import com.runsight.designsystem.ActionButton
import com.runsight.designsystem.ActionStyle
import com.runsight.designsystem.AdviceCapsule
import com.runsight.designsystem.BackView
import com.runsight.designsystem.RsChip
import com.runsight.designsystem.RunnerSkeletons
import com.runsight.designsystem.SideView
import com.runsight.designsystem.Footprint
import com.runsight.designsystem.PhaseBar
import com.runsight.designsystem.Preset
import com.runsight.designsystem.PresetColumn
import com.runsight.designsystem.RsColors
import com.runsight.designsystem.RsLabel
import com.runsight.designsystem.RsPanel
import com.runsight.designsystem.StatTile
import com.runsight.designsystem.Tone
import com.runsight.designsystem.TopBar
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

private val config = CoachingConfig()
private val inclinePresets = listOf("Flat" to 0.0, "Roll" to 2.0, "Hill" to 4.0, "Climb" to 6.0, "Peak" to 8.0)
private val speedPresets = listOf("Recover" to 6.0, "Easy" to 8.0, "Steady" to 10.0, "Tempo" to 12.0, "Sprint" to 14.0)

/** 沿用 Studio HIIT 版型：左坡度、右速度、中央改為教練區、底部 Next Person / Start / Stop。 */
@Composable
fun CoachScreen(ui: CoachUi, vm: CoachViewModel, onClose: () -> Unit) {
    val t = ui.treadmill
    val running = t?.status == WorkoutStatus.RUNNING
    val controllable = ui.link == TreadmillLink.CONNECTED
    val advice = ui.coaching.advice
    val targetTone = if (ui.adviceMet == true) Tone.GOOD else Tone.WARN

    Column(Modifier.fillMaxSize().background(RsColors.Bg).padding(10.dp)) {
        val (status, statusColor) = headerStatus(ui)
        val chip = ui.peer?.let { if (it.mock) stringResource(R.string.phone_mock) else stringResource(R.string.phone_model, it.deviceModel) }
            ?: stringResource(if (ui.online) R.string.phone_none else R.string.server_offline)
        TopBar(status, statusColor, chip, if (ui.peer == null) RsColors.Warn else RsColors.TextDim, rememberClock(), onClose)

        Row(Modifier.weight(1f).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PresetColumn(
                title = "Incline",
                value = t?.inclinePct?.let { "%.0f".format(it) } ?: "--",
                unit = "%",
                presets = inclinePresets.map { Preset(it.first, "%.0f".format(it.second)) },
                selected = t?.let { s -> inclinePresets.indexOfFirst { abs(it.second - s.inclinePct) < 0.05 }.takeIf { it >= 0 } },
                target = advice?.targetInclinePct?.let { "%.0f%%".format(it) },
                targetTone = targetTone,
                enabled = controllable && running,
                onPreset = { vm.setIncline(inclinePresets[it].second) },
                onMinus = { t?.let { vm.nudgeIncline(it.inclinePct, -1.0) } },
                onPlus = { t?.let { vm.nudgeIncline(it.inclinePct, 1.0) } },
                modifier = Modifier.width(150.dp).fillMaxHeight(),
            )

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CoachPanel(ui, vm.pairUri, Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.height(80.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val e = ui.economy
                    StatTile("Heart rate", t?.heartRateBpm?.toString() ?: "--", "bpm", Modifier.weight(1f))
                    StatTile("Step length", e?.let { "%.2f".format(it.stepLengthM) } ?: "--", "m", Modifier.weight(1f))
                    StatTile("Vertical ratio", e?.verticalRatioPct?.let { "%.1f".format(it) } ?: "--", "%", Modifier.weight(1f))
                    StatTile("Time", t?.let { "%d:%02d".format(it.elapsedS / 60, it.elapsedS % 60) } ?: "--", "", Modifier.weight(1f))
                }
            }

            PresetColumn(
                title = "Speed",
                value = t?.speedKmh?.let { "%.1f".format(it) } ?: "--",
                unit = "km/h",
                presets = speedPresets.map { Preset(it.first, "%.0f".format(it.second)) },
                selected = t?.let { s -> speedPresets.indexOfFirst { abs(it.second - s.speedKmh) < 0.05 }.takeIf { it >= 0 } },
                target = advice?.targetSpeedKmh?.let { "%.1f".format(it) },
                targetTone = targetTone,
                enabled = controllable && running,
                onPreset = { vm.setSpeed(speedPresets[it].second) },
                onMinus = { t?.let { vm.nudgeSpeed(it.speedKmh, -0.5) } },
                onPlus = { t?.let { vm.nudgeSpeed(it.speedKmh, 0.5) } },
                modifier = Modifier.width(150.dp).fillMaxHeight(),
            )
        }

        Row(Modifier.height(64.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionButton(
                "↻ Next Person", ActionStyle.NEUTRAL, enabled = !running, onClick = {},
                // 只有 150dp 寬：19sp 約 141dp，再大會被截。
                modifier = Modifier.width(150.dp), sub = "Hold to clear stats", onLongClick = vm::nextPerson, textSize = 19.sp,
            )
            ActionButton(
                if (t?.status == WorkoutStatus.FINISHED || t?.status == WorkoutStatus.PAUSED) "▶  Start Again" else "▶  Start",
                ActionStyle.PRIMARY, enabled = controllable && !running, onClick = vm::start, modifier = Modifier.weight(1f),
            )
            ActionButton(
                "■  Stop", ActionStyle.DANGER,
                enabled = running || t?.status == WorkoutStatus.PAUSED, onClick = vm::stop, modifier = Modifier.weight(1f),
            )
            val trainMode = ui.coachingMode == CoachingMode.TRAIN
            ActionButton(
                stringResource(if (trainMode) R.string.mode_train else R.string.mode_guard),
                if (trainMode) ActionStyle.PRIMARY else ActionStyle.NEUTRAL,
                enabled = true,
                onClick = vm::toggleCoachingMode,
                modifier = Modifier.width(150.dp),
                sub = stringResource(if (trainMode) R.string.mode_train_sub else R.string.mode_guard_sub),
                textSize = 18.sp,
            )
        }
    }
}

/** 中央教練區：取代 HIIT 的大計時器。 */
@Composable
private fun CoachPanel(ui: CoachUi, pairUri: String?, modifier: Modifier) = RsPanel(modifier) {
    if (ui.peer == null && pairUri != null) return@RsPanel PairPanel(pairUri, ui.online, Modifier.fillMaxSize())
    val summary = ui.coaching.summary
    if (ui.treadmill?.status == WorkoutStatus.FINISHED && summary != null) {
        return@RsPanel RunSummaryPanel(summary, Modifier.fillMaxSize())
    }
    val m = ui.metrics
    val phase = ui.coaching.phase
    val advice = ui.coaching.advice
    val elapsed = ui.coaching.runningS

    val guide = ui.consoleGuide(config)
    if (guide?.expanded == true) {
        return@RsPanel CoachingCheck(guide, ui.treadmill?.status == WorkoutStatus.PAUSED)
    }
    val running = ui.treadmill?.status == WorkoutStatus.RUNNING
    val mode = ui.coaching.gaitMode
    val slow = running && when (mode) {
        null -> ui.treadmill.speedKmh < config.minRunningSpeedKmh
        GaitMode.WALKING, GaitMode.UNKNOWN -> true
        else -> false
    }
    val base = ui.coaching.baseline
    val issue = advice?.issue
    val drifted = ui.coaching.drifted
    val fatigued = issue == Issue.FORM_FATIGUE
    fun hot(i: Issue) = issue == i || (fatigued && i in drifted)

    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RsLabel(stringResource(R.string.back_view), Modifier.weight(1f), size = 12.sp)
        when {
            running && mode == GaitMode.UNKNOWN -> RsChip(stringResource(R.string.walk_chip), Tone.NEUTRAL)
            running && mode == GaitMode.WALKING -> RsChip(stringResource(R.string.walk_chip), Tone.NEUTRAL)
            slow -> RsChip(stringResource(R.string.chip_low_speed), Tone.NEUTRAL)
            ui.coaching.formDrift > 0 -> RsChip(
                stringResource(R.string.chip_form_drift, ui.coaching.formDrift),
                if (ui.coaching.formDrift >= config.fatigueMinSignals) Tone.WARN else Tone.NEUTRAL,
            )
            else -> RsChip(
                when (phase) {
                    SessionPhase.IDLE -> stringResource(R.string.chip_idle)
                    SessionPhase.WARMUP -> stringResource(R.string.chip_warmup)
                    SessionPhase.BASELINE -> stringResource(R.string.chip_baseline)
                    SessionPhase.GUARDING -> stringResource(R.string.chip_guarding)
                },
                if (phase == SessionPhase.GUARDING) Tone.GOOD else Tone.NEUTRAL,
            )
        }
        RsLabel(stringResource(R.string.side_view), Modifier.weight(1f), size = 12.sp, align = TextAlign.End)
    }

    if (guide != null) CoachingStrip(guide)
    val drop = m?.pelvicDropMaxDeg?.let { max(it.left, it.right) }
    if (running && m?.motion != null && m.cadenceSpm?.let { it in 30.0..300.0 } == true) {
        androidx.compose.runtime.key(m.camera.epoch, m.camera.position, m.camera.lens) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { LiveAvatar(it) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                update = { it.bind(m, ui, slow) },
            )
        }
    } else RunnerSkeletons(
        back = BackView(
            pelvicTiltDeg = m?.pelvicTiltDeg,
            pelvicDropDeg = drop,
            pelvisWarn = !slow && (hot(Issue.PELVIC_DROP) || (drop != null && drop > config.pelvicDropMaxDeg)),
            footprints = ui.steps.map { (s, at) -> Footprint(s.foot == Side.LEFT, s.lateralOffsetCm, at) },
        ),
        side = SideView(
            cadenceSpm = m?.cadenceSpm?.takeIf { running && !slow },
            cadenceWarn = !slow && hot(Issue.CADENCE_LOW),
            bounceCm = m?.verticalOscillationCm,
            bounceWarn = !slow && (hot(Issue.VERTICAL_OSCILLATION_HIGH) || (m?.verticalOscillationCm?.let { it > config.voMaxCm } == true)),
            leanDeg = m?.trunkLeanDeg?.takeUnless { m.camera.position?.oblique == true },
            baselineLeanDeg = base?.leanDeg?.takeUnless { m?.camera?.position?.oblique == true },
            leanWarn = !slow && hot(Issue.TRUNK_LEAN),
            beltDriftCm = m?.beltPositionCm?.let { p -> base?.beltCm?.let { p - it } },
            beltLimitCm = config.beltMaxDriftCm,
            beltWarn = !slow && hot(Issue.BELT_DRIFT),
        ),
        modifier = Modifier.weight(1f).fillMaxWidth(),
    )

    Spacer(Modifier.height(8.dp))
    when {
        m?.camera?.runnerLocked == false -> AdviceCapsule(stringResource(R.string.runner_unlocked), null, Tone.WARN)
        m?.camera?.conflicted == true -> AdviceCapsule(stringResource(R.string.check_camera), null, Tone.WARN)
        running && mode == GaitMode.WALKING -> AdviceCapsule(stringResource(
            if (m?.motion?.holding == true) R.string.walk_rail else R.string.walk_rhythm), null, Tone.NEUTRAL)
        running && mode == GaitMode.UNKNOWN -> AdviceCapsule(stringResource(
            if (m == null || m.confidence < config.minConfidence) R.string.tracking_needed else R.string.detect_hint), null, Tone.NEUTRAL)
        slow -> AdviceCapsule(stringResource(R.string.low_speed, config.minRunningSpeedKmh), null, Tone.NEUTRAL)
        ui.coaching.recalibrating && m != null && m.confidence >= config.minConfidence ->
            AdviceCapsule(stringResource(R.string.rebuilding), null, Tone.NEUTRAL)
        phase != SessionPhase.IDLE && (m == null || m.confidence !in config.minConfidence..1.0) ->
            AdviceCapsule(stringResource(R.string.tracking_needed), null, Tone.WARN)
        phase == SessionPhase.WARMUP ->
            PhaseBar(stringResource(R.string.bar_warmup, mmss(elapsed), mmss(config.warmupEndS)), elapsed / config.warmupEndS.toFloat())
        phase == SessionPhase.BASELINE -> {
            val total = config.baselineEndS - config.warmupEndS
            val done = elapsed - config.warmupEndS
            PhaseBar(stringResource(R.string.bar_baseline, mmss(done), mmss(total)), done / total.toFloat())
        }
        advice != null && ui.adviceMet == true -> AdviceCapsule(stringResource(R.string.msg_met), "✓", Tone.GOOD)
        advice != null -> AdviceCapsule(LocalContext.current.adviceText(advice), null, Tone.WARN)
        phase == SessionPhase.GUARDING && (m?.cadenceSpm == null || m.verticalOscillationCm == null ||
            (m.camera.lateral && m.pelvicDropMaxDeg == null) || (m.camera.sagittal && m.trunkLeanDeg == null)) ->
            AdviceCapsule(stringResource(R.string.partial_view), null, Tone.NEUTRAL)
        phase == SessionPhase.GUARDING -> AdviceCapsule(stringResource(when {
            m?.camera?.position?.straight == true -> R.string.view_straight
            m?.camera?.position?.sideOn == true -> R.string.view_side
            m?.camera?.position?.oblique == true -> R.string.view_oblique
            else -> R.string.msg_good
        }), null, Tone.GOOD)
        else -> AdviceCapsule(stringResource(R.string.msg_idle), null, Tone.NEUTRAL)
    }
}

@Composable
private fun headerStatus(ui: CoachUi): Pair<String, Color> {
    if (ui.link != TreadmillLink.CONNECTED) return ui.link.label() to RsColors.Warn
    return when (ui.treadmill?.status) {
        WorkoutStatus.RUNNING -> stringResource(when (ui.coaching.gaitMode) {
            GaitMode.UNKNOWN -> R.string.detecting
            GaitMode.WALKING -> R.string.walking
            GaitMode.SLOW_JOG -> R.string.slow_jog
            else -> R.string.status_running
        }) to RsColors.Good
        WorkoutStatus.PAUSED -> stringResource(R.string.status_paused) to RsColors.Warn
        WorkoutStatus.FINISHED -> stringResource(R.string.status_stopped) to RsColors.Danger
        else -> stringResource(R.string.status_ready) to RsColors.AccentBright
    }
}

@Composable
private fun TreadmillLink.label() = stringResource(
    when (this) {
        TreadmillLink.CONNECTING -> R.string.link_connecting
        TreadmillLink.CONNECTED -> R.string.link_connected
        TreadmillLink.NO_EQUIPMENT -> R.string.link_no_equipment
        TreadmillLink.NOT_TREADMILL -> R.string.link_not_treadmill
        TreadmillLink.SERVICE_DISABLED -> R.string.link_service_disabled
        TreadmillLink.NOT_ALLOWED -> R.string.link_not_allowed
    },
)

private fun mmss(s: Int) = "%d:%02d".format(s / 60, s % 60)

@Composable
private fun rememberClock(): String {
    val now by produceState(Date()) { while (true) { value = Date(); delay(10_000) } }
    return SimpleDateFormat("h:mm a", Locale.US).format(now)
}
