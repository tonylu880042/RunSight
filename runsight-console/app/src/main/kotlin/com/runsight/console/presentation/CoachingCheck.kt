package com.runsight.console.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.runsight.console.R
import com.runsight.console.domain.CameraPosition
import com.runsight.console.domain.CameraSetup
import com.runsight.console.domain.GaitMode
import com.runsight.console.domain.CoachingConfig
import com.runsight.console.domain.CoachingMetric
import com.runsight.console.domain.SessionPhase
import com.runsight.console.domain.WorkoutStatus
import com.runsight.console.domain.canMonitorFatigue
import com.runsight.console.domain.liveSetup
import com.runsight.designsystem.RsColors
import com.runsight.designsystem.RsShapes
import com.runsight.designsystem.rsBox

internal data class ConsoleGuide(
    val expanded: Boolean,
    val position: CameraPosition?,
    val setup: CameraSetup,
    val fatigue: Boolean,
) {
    fun supports(metric: CoachingMetric) = when (metric) {
        CoachingMetric.PELVIS -> position?.sideOn != true
        CoachingMetric.STRIDE, CoachingMetric.BELT -> position?.straight != true
        CoachingMetric.LEAN -> position?.sideOn == true
        else -> true
    }

    val supportedCount get() = CoachingMetric.entries.count(::supports)
    val warning get() = setup.hint !in setOf("clear", "checking", "waiting", "searching")
}

// The treadmill state controls the layout. No tap, phone request or workout command is needed.
internal fun CoachUi.consoleGuide(config: CoachingConfig): ConsoleGuide? {
    if (peer == null || peer.mock) return null
    val status = treadmill?.status
    val report = metrics?.liveSetup() ?: when {
        metrics == null -> CameraSetup("waiting", "unknown", null, emptySet())
        metrics.camera.conflicted -> CameraSetup("position", "unknown", null, emptySet())
        !metrics.camera.runnerLocked -> CameraSetup("relock", "unknown", null, emptySet())
        metrics.confidence < config.minConfidence -> CameraSetup("waiting", "unknown", null, emptySet())
        else -> return null // legacy phone with no setup field
    }
    val scoring = when (coaching.gaitMode) {
        GaitMode.WALKING, GaitMode.UNKNOWN -> false
        GaitMode.SLOW_JOG, GaitMode.RUNNING -> true
        null -> (treadmill?.speedKmh ?: 0.0) >= config.minRunningSpeedKmh
    }
    val fatigue = status == WorkoutStatus.RUNNING && coaching.phase == SessionPhase.GUARDING &&
        !coaching.recalibrating && scoring &&
        report.canMonitorFatigue(coaching.baseline, config.fatigueMinSignals)
    return ConsoleGuide(status == WorkoutStatus.IDLE || status == WorkoutStatus.PAUSED || status == null,
        metrics?.camera?.position, report, fatigue)
}

private fun hintLabel(code: String) = when (code) {
        "waiting" -> R.string.setup_wait
        "searching" -> R.string.setup_searching
        "relock" -> R.string.setup_relock
        "position" -> R.string.setup_position
        "center" -> R.string.setup_center
        "closer" -> R.string.setup_closer
        "wider" -> R.string.setup_wider
        "head" -> R.string.setup_head
        "feet" -> R.string.setup_feet
        "toward_back" -> R.string.setup_toward_back
        "toward_front" -> R.string.setup_toward_front
        "toward_side" -> R.string.setup_toward_side
        "hips" -> R.string.setup_hips
        "unstable" -> R.string.setup_unstable
        "checking" -> R.string.setup_checking
        "clear" -> R.string.setup_clear
        else -> R.string.setup_checking
    }

private fun metricLabel(metric: CoachingMetric) = when (metric) {
            CoachingMetric.CADENCE -> R.string.setup_cadence
            CoachingMetric.BOUNCE -> R.string.setup_bounce
            CoachingMetric.PELVIS -> R.string.setup_pelvis
            CoachingMetric.BALANCE -> R.string.setup_balance
            CoachingMetric.STRIDE -> R.string.setup_stride
            CoachingMetric.LEAN -> R.string.setup_lean
            CoachingMetric.BELT -> R.string.setup_belt
        }

@Composable
private fun viewLabel(guide: ConsoleGuide): String {
    val label = stringResource(when (guide.position) {
        CameraPosition.FRONT -> R.string.setup_front
        CameraPosition.BACK -> R.string.setup_back
        CameraPosition.LEFT -> R.string.setup_left
        CameraPosition.RIGHT -> R.string.setup_right
        CameraPosition.FRONT_LEFT -> R.string.setup_front_left
        CameraPosition.FRONT_RIGHT -> R.string.setup_front_right
        CameraPosition.BACK_LEFT -> R.string.setup_back_left
        CameraPosition.BACK_RIGHT -> R.string.setup_back_right
        null -> R.string.setup_camera
    })
    return label + (guide.setup.obliqueDeg?.let { "  ≈$it°" } ?: "")
}

@Composable
internal fun CoachingCheck(guide: ConsoleGuide, paused: Boolean) {
    val setup = guide.setup
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.setup_title), Modifier.weight(1f), color = RsColors.Text,
                fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(viewLabel(guide), color = RsColors.AccentText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(stringResource(hintLabel(setup.hint)),
            Modifier.fillMaxWidth().rsBox(if (guide.warning) RsColors.WarnBg else RsColors.PanelHi,
                if (guide.warning) RsColors.WarnBorder else RsColors.TileBorder, RsShapes.Tile)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            color = if (guide.warning) RsColors.Warn else RsColors.Text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Text(if (guide.position == null) stringResource(R.string.setup_wait)
            else stringResource(R.string.setup_count, setup.available.size, guide.supportedCount),
            color = RsColors.Body, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        // Fixed slots keep labels still when visibility changes during a stride.
        for (group in (CoachingMetric.entries + listOf(null)).chunked(4)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (metric in group) {
                    val available = metric in setup.available
                    val state = when {
                        metric == null -> R.string.setup_later
                        available -> R.string.setup_ready
                        guide.position == null || guide.supports(metric) -> R.string.setup_pending
                        metric == CoachingMetric.LEAN -> R.string.setup_side
                        else -> R.string.setup_other
                    }
                    Column(Modifier.weight(1f).rsBox(if (available) RsColors.GoodBg else RsColors.PanelHi,
                        if (available) RsColors.GoodBorder else RsColors.TileBorder, RsShapes.Tile)
                        .padding(horizontal = 13.dp, vertical = 12.dp)) {
                        Text(stringResource(metric?.let(::metricLabel) ?: R.string.setup_fatigue),
                            color = RsColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1)
                        Text(stringResource(state), color = if (available) RsColors.Good else RsColors.TextDim, fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
        }
        Text(stringResource(if (paused) R.string.setup_pause else R.string.setup_note),
            color = RsColors.TextDim, fontSize = 14.sp)
    }
}

@Composable
internal fun CoachingStrip(guide: ConsoleGuide) {
    val setup = guide.setup
    val labels = setup.available.map { stringResource(metricLabel(it)) }.toMutableList()
    if (guide.fatigue) labels += stringResource(R.string.setup_fatigue)
    val summary = if (labels.isEmpty()) stringResource(R.string.setup_nodata)
        else stringResource(R.string.setup_now, labels.joinToString(" · "))
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(summary, color = if (labels.isEmpty()) RsColors.TextDim else RsColors.Good,
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
        val stop = if (setup.hint in setOf("center", "closer", "wider", "toward_side", "unstable"))
            stringResource(R.string.setup_stop_first) + " " else ""
        Text(viewLabel(guide) + "   " + stop + stringResource(hintLabel(setup.hint)),
            color = if (guide.warning) RsColors.Warn else RsColors.TextDim, fontSize = 14.sp, lineHeight = 19.sp)
    }
}
