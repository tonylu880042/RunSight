package com.runsight.console.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.runsight.console.R
import com.runsight.console.domain.CoachingMode
import com.runsight.console.domain.Issue
import com.runsight.console.domain.RunSummary
import com.runsight.designsystem.AdviceCapsule
import com.runsight.designsystem.RsChip
import com.runsight.designsystem.RsLabel
import com.runsight.designsystem.StatTile
import com.runsight.designsystem.Tone
import java.util.Locale

@Composable
internal fun RunSummaryPanel(summary: RunSummary, modifier: Modifier = Modifier) {
    Column(modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RsLabel(stringResource(R.string.summary_title), Modifier.weight(1f), size = 18.sp)
            RsChip(
                stringResource(if (summary.mode == CoachingMode.GUARD) R.string.mode_guard else R.string.mode_train),
                if (summary.mode == CoachingMode.GUARD) Tone.GOOD else Tone.NEUTRAL,
            )
            val dist = summary.distanceM?.takeIf { it >= 10.0 }?.let { String.format(Locale.US, "%.2f km", it / 1000.0) }
            val dur = "%d:%02d".format(summary.totalElapsedS / 60, summary.totalElapsedS % 60)
            RsLabel(
                if (dist != null) "$dur · $dist" else dur,
                Modifier.weight(1f),
                size = 13.sp,
                align = TextAlign.End,
            )
        }

        Row(Modifier.fillMaxWidth().height(84.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                stringResource(R.string.summary_good_form),
                summary.goodFormPct?.toString() ?: "--",
                if (summary.goodFormPct != null) "%" else "",
                Modifier.weight(1f),
            )
            StatTile(
                stringResource(R.string.summary_first_fatigue),
                summary.firstFatigueAtS?.let { "%d:%02d".format(it / 60, it % 60) } ?: stringResource(R.string.summary_none),
                "",
                Modifier.weight(1f),
            )
            StatTile(
                stringResource(R.string.summary_rail_holds),
                if (summary.railHoldCount == 0) "0" else "${summary.railHoldCount}",
                if (summary.railHoldCount > 0) "${summary.railHoldS}s" else "",
                Modifier.weight(1f),
            )
        }

        summary.baseline?.let { b ->
            val parts = buildList {
                b.cadenceSpm?.let { add("%.0f spm".format(it)) }
                b.voCm?.let { add("%.1f cm".format(it)) }
                b.pelvicDropDeg?.let { add("%.1f°".format(it)) }
            }
            if (parts.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    RsLabel(stringResource(R.string.summary_baseline), size = 13.sp)
                    RsLabel(parts.joinToString("  ·  "), size = 14.sp)
                }
            }
        }

        if (summary.topIssues.isEmpty()) {
            AdviceCapsule(stringResource(R.string.summary_solid_form), "✓", Tone.GOOD)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RsLabel(stringResource(R.string.summary_top_cues), size = 13.sp)
                summary.topIssues.forEach { (issue, count) ->
                    RsChip("${issueLabel(issue)} ×$count", Tone.WARN)
                }
            }
        }

        Spacer(Modifier.weight(1f))
        AdviceCapsule(stringResource(R.string.summary_footer), null, Tone.NEUTRAL)
    }
}

@Composable
private fun issueLabel(issue: Issue): String = stringResource(
    when (issue) {
        Issue.FORM_FATIGUE -> R.string.setup_fatigue
        Issue.PELVIC_DROP -> R.string.setup_pelvis
        Issue.OVERSTRIDE -> R.string.setup_stride
        Issue.CADENCE_LOW -> R.string.setup_cadence
        Issue.VERTICAL_OSCILLATION_HIGH -> R.string.setup_bounce
        Issue.TRUNK_LEAN, Issue.CHECK_SIDE_VIEW -> R.string.setup_lean
        Issue.BELT_DRIFT -> R.string.setup_belt
        Issue.ASYMMETRY -> R.string.setup_balance
    },
)
