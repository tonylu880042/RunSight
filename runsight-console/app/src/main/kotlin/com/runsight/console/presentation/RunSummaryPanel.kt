package com.runsight.console.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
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
import com.runsight.designsystem.R as DsR
import com.runsight.designsystem.RsColors
import com.runsight.designsystem.RsShapes
import com.runsight.designsystem.RsValue
import com.runsight.designsystem.rsBox
import com.runsight.designsystem.Tone
import java.util.Locale

@Composable
internal fun RunSummaryPanel(summary: RunSummary, modifier: Modifier = Modifier) {
    Column(modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.summary_title), Modifier.weight(1f), color = RsColors.Text, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            RsChip(
                stringResource(if (summary.mode == CoachingMode.GUARD) R.string.mode_guard else R.string.mode_train),
                if (summary.mode == CoachingMode.GUARD) Tone.GOOD else Tone.NEUTRAL,
                icon = if (summary.mode == CoachingMode.GUARD) DsR.drawable.rs_shield else DsR.drawable.rs_train,
            )
            val dist = summary.distanceM?.takeIf { it >= 10.0 }?.let { String.format(Locale.US, "%.2f km", it / 1000.0) }
            val dur = "%d:%02d".format(summary.totalElapsedS / 60, summary.totalElapsedS % 60)
            Text(
                if (dist != null) "$dur · $dist" else dur,
                Modifier.weight(1f),
                color = RsColors.Body,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
            )
        }

        Row(Modifier.fillMaxWidth().height(108.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ResultTile(
                stringResource(R.string.summary_good_form),
                summary.goodFormPct?.toString() ?: "--",
                if (summary.goodFormPct != null) "%" else "",
                Modifier.weight(1f),
            )
            ResultTile(
                stringResource(R.string.summary_first_fatigue),
                summary.firstFatigueAtS?.let { "%d:%02d".format(it / 60, it % 60) } ?: stringResource(R.string.summary_none),
                "",
                Modifier.weight(1f),
            )
            ResultTile(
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
                HorizontalDivider(color = RsColors.Border)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    RsLabel(stringResource(R.string.summary_baseline))
                    Text(parts.joinToString(" · ").uppercase(), color = RsColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (summary.topIssues.isEmpty()) {
            AdviceCapsule(stringResource(R.string.summary_solid_form), Tone.GOOD)
        } else {
            HorizontalDivider(color = RsColors.Border)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RsLabel(stringResource(R.string.summary_top_cues), Modifier.weight(1f))
                summary.topIssues.forEach { (issue, count) ->
                    RsChip("${issueLabel(issue)} ×$count", Tone.WARN)
                }
            }
        }

        Spacer(Modifier.weight(1f))
        AdviceCapsule(stringResource(R.string.summary_footer), Tone.NEUTRAL)
    }
}

@Composable
private fun ResultTile(label: String, value: String, unit: String, modifier: Modifier) =
    Column(modifier.fillMaxHeight().rsBox(RsColors.PanelHi, RsColors.TileBorder, RsShapes.Tile).padding(horizontal = 16.dp, vertical = 14.dp)) {
        RsLabel(label)
        Spacer(Modifier.weight(1f))
        RsValue(value, unit, 46.sp, weight = FontWeight.Bold)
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
