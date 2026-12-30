package com.runsight.console.presentation

import android.content.Context
import com.runsight.console.R
import com.runsight.console.domain.CoachingAdvice
import com.runsight.console.domain.Issue
import com.runsight.console.domain.Side
import java.util.Locale

/** 建議的畫面／語音文字，依 App 語系（values = 英文、values-zh-rTW = 繁中）。 */
fun Context.adviceText(a: CoachingAdvice): String {
    val slower = a.targetSpeedKmh?.let { String.format(Locale.US, "%.1f", a.fromSpeedKmh - it) }
    val steeper = a.targetInclinePct?.let { String.format(Locale.US, "%.0f", it - a.fromInclinePct) }
    return when (a.issue) {
        Issue.FORM_FATIGUE -> if (slower != null) getString(R.string.advice_fatigue, slower) else getString(R.string.advice_fatigue_train)
        Issue.PELVIC_DROP -> if (slower != null) {
            getString(when (a.side) {
                Side.LEFT -> R.string.advice_drop_left_support
                Side.RIGHT -> R.string.advice_drop_right_support
                null -> R.string.advice_pelvic_drop
            }, slower)
        } else {
            getString(when (a.side) {
                Side.LEFT -> R.string.advice_drop_left_support_train
                Side.RIGHT -> R.string.advice_drop_right_support_train
                null -> R.string.advice_pelvic_drop_train
            })
        }
        Issue.CHECK_SIDE_VIEW -> getString(R.string.advice_check_side)
        Issue.OVERSTRIDE -> getString(R.string.advice_overstride)
        Issue.CADENCE_LOW -> getString(if (a.slowJog) R.string.jog_rhythm else R.string.advice_cadence_low)
        Issue.VERTICAL_OSCILLATION_HIGH -> if (steeper != null) getString(R.string.advice_bounce, steeper) else getString(R.string.advice_bounce_train)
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

/**
 * 對應到 `assets/voice/<locale>/<clipId>.m4a` 的預錄語音檔名（不含副檔名）。
 * 若降速／升坡幅度和預設值（0.5 km/h、1%）不同，回傳 null 讓系統改走動態 TTS。
 */
fun adviceClipId(a: CoachingAdvice): String? {
    val slower = a.targetSpeedKmh?.let { String.format(Locale.US, "%.1f", a.fromSpeedKmh - it) }
    val steeper = a.targetInclinePct?.let { String.format(Locale.US, "%.0f", it - a.fromInclinePct) }
    return when (a.issue) {
        Issue.FORM_FATIGUE -> when (slower) {
            null -> "coach_fatigue_train"
            "0.5" -> "coach_fatigue"
            else -> null
        }
        Issue.PELVIC_DROP -> when (slower) {
            null -> when (a.side) {
                Side.LEFT -> "coach_drop_left_support_train"
                Side.RIGHT -> "coach_drop_right_support_train"
                null -> "coach_pelvic_drop_train"
            }
            "0.5" -> when (a.side) {
                Side.LEFT -> "coach_drop_left_support"
                Side.RIGHT -> "coach_drop_right_support"
                null -> "coach_pelvic_drop"
            }
            else -> null
        }
        Issue.CHECK_SIDE_VIEW -> "coach_check_side"
        Issue.OVERSTRIDE -> "coach_overstride"
        Issue.CADENCE_LOW -> if (a.slowJog) "coach_jog_rhythm" else "coach_cadence_low"
        Issue.VERTICAL_OSCILLATION_HIGH -> when (steeper) {
            null -> "coach_bounce_train"
            "1" -> "coach_bounce"
            else -> null
        }
        Issue.TRUNK_LEAN -> if (a.direction < 0) "coach_lean_back" else "coach_lean_forward"
        Issue.BELT_DRIFT -> if (a.direction < 0) "coach_belt_back" else "coach_belt_forward"
        Issue.ASYMMETRY -> when (a.side) {
            null -> "coach_asymmetry"
            Side.LEFT -> if (a.usesContactTime) "coach_long_contact_left" else "coach_long_step_left"
            Side.RIGHT -> if (a.usesContactTime) "coach_long_contact_right" else "coach_long_step_right"
        }
    }
}

internal fun recoveryText(issue: Issue): Int = when (issue) {
    Issue.CADENCE_LOW -> R.string.recovered_rhythm
    Issue.OVERSTRIDE -> R.string.recovered_stride
    Issue.VERTICAL_OSCILLATION_HIGH -> R.string.recovered_bounce
    Issue.PELVIC_DROP -> R.string.recovered_hips
    Issue.ASYMMETRY -> R.string.recovered_balance
    Issue.TRUNK_LEAN -> R.string.recovered_lean
    Issue.FORM_FATIGUE -> R.string.recovered_form
    Issue.BELT_DRIFT, Issue.CHECK_SIDE_VIEW -> error("No recovery for setup or position cues")
}
