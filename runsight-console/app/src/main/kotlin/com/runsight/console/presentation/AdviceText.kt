package com.runsight.console.presentation

import android.content.Context
import com.runsight.console.R
import com.runsight.console.domain.CoachingAdvice
import com.runsight.console.domain.Issue
import com.runsight.console.domain.Side

/** 建議的畫面／語音文字，依 App 語系（values = 英文、values-zh-rTW = 繁中）。 */
fun Context.adviceText(a: CoachingAdvice): String {
    val slower = a.targetSpeedKmh?.let { "%.1f".format(a.fromSpeedKmh - it) } ?: ""
    val steeper = a.targetInclinePct?.let { "%.0f".format(it - a.fromInclinePct) } ?: ""
    return when (a.issue) {
        Issue.FORM_FATIGUE -> getString(R.string.advice_fatigue, slower)
        Issue.PELVIC_DROP -> getString(when (a.side) {
            Side.LEFT -> R.string.advice_drop_left_support
            Side.RIGHT -> R.string.advice_drop_right_support
            null -> R.string.advice_pelvic_drop
        }, slower)
        Issue.CHECK_SIDE_VIEW -> getString(R.string.advice_check_side)
        Issue.OVERSTRIDE -> getString(R.string.advice_overstride)
        Issue.CADENCE_LOW -> getString(if (a.slowJog) R.string.jog_rhythm else R.string.advice_cadence_low)
        Issue.VERTICAL_OSCILLATION_HIGH -> getString(R.string.advice_bounce, steeper)
        Issue.TRUNK_LEAN -> getString(if (a.direction < 0) R.string.advice_lean_back else R.string.advice_lean_forward)
        Issue.BELT_DRIFT -> getString(if (a.direction < 0) R.string.advice_belt_back else R.string.advice_belt_forward)
        Issue.ASYMMETRY -> when (a.side) {
            null -> getString(R.string.advice_asymmetry)
            else -> getString(
                if (a.usesContactTime) R.string.advice_long_contact else R.string.advice_long_step,
                getString(if (a.side == Side.LEFT) R.string.left_foot else R.string.right_foot),
            )
        }
    }
}
