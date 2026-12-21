package com.runsight.mobile.domain

import kotlin.math.abs
import kotlin.math.max

/** Image-derived drive signals, never interpreted as measured anatomical angles. */
data class LiveMotion(
    val sampleMs: Long,
    val channels: List<Int?>,
    val rail: Boolean?,
    val contact: Contact?,
    val leftRail: Boolean? = null,
    val rightRail: Boolean? = null,
) {
    data class Contact(val foot: Side, val time: Long, val belt: Boolean)

    fun payload(): Map<String, Any?> = mapOf(
        "v" to 1, "sample_ms" to sampleMs, "joints" to channels, "rail" to rail, "rail_filtered" to true,
        "rail_left" to leftRail, "rail_right" to rightRail,
        "contact" to contact?.let {
            mapOf("foot" to it.foot.name.lowercase(), "ts" to it.time,
                "source" to if (it.belt) "belt" else "midstance")
        },
    )
}

internal class MotionTracker {
    private class Row(val t: Long, val axes: List<Double?>, val wrists: List<Double?>, val torso: Double)
    private val left = RailFilter()
    private val right = RailFilter()
    private var yaw = 0.0
    private val rows = ArrayDeque<Row>()
    private var anchor: LiveMotion.Contact? = null

    fun observe(f: PoseFrame, torso: Double, sinYaw: Double?, step: GaitStep?, belt: LiveMotion.Contact?) {
        if (!torso.isFinite() || torso < 1) return
        val now = f.tsMs
        rows.lastOrNull()?.let {
            if (now <= it.t) return
            if (now - it.t > 250) { rows.clear(); anchor = null; left.reset(); right.reset() }
        }
        while (rows.isNotEmpty() && (now - rows.first().t > 1000 || rows.size >= 90)) rows.removeFirst()
        fun usable(i: Int) = f[i].score >= .43f && f[i].x.isFinite() && f[i].y.isFinite()
        fun axis(i: Int, vertical: Boolean = false): Double? {
            if (!usable(i) || !usable(i + 1)) return null
            if (vertical) return (f[i].y.toDouble() - f[i+1].y) / torso
            val yaw = sinYaw ?: return null
            return (f[i].x.toDouble() - f[i+1].x) / torso * (if (yaw < 0) 1 else -1)
        }
        yaw = abs(sinYaw ?: 0.0)
        fun visible(i: Int) = yaw >= .3 && usable(i) && f[i].score >= .55f && usable(i-4) &&
            f[i].y - f[i-4].y > .45 * torso
        val l = visible(9)
        val r = visible(10)
        val wrists = listOf(if (l) f[9].x.toDouble() else null, if (l) f[9].y.toDouble() else null,
            if (r) f[10].x.toDouble() else null, if (r) f[10].y.toDouble() else null)
        rows.addLast(Row(now, listOf(axis(7)?.let { -it }, axis(9)?.let { -it }, axis(11),
            axis(13), axis(15), axis(15, true)), wrists, torso))

        // Prefer the belt crossing. A later pelvis valley for that stride is not another contact.
        val hit = belt?.takeIf { now - it.time in 0..180 }
            ?: step?.let { LiveMotion.Contact(it.foot, it.strikeTs, false) } ?: return
        val old = anchor
        if (old == null || (hit.time - old.time >= 160 && (hit.foot != old.foot || hit.time - old.time >= 360))) anchor = hit
    }

    fun snapshot(now: Long): LiveMotion? {
        val last = rows.lastOrNull() ?: return null
        if (now - last.t !in 0..200) return null
        val axes = last.axes.mapIndexed { i, x ->
            if (x == null) return@mapIndexed null
            val values = rows.mapNotNull { if (last.t - it.t <= 650) it.axes[i] else null }
            if (values.size < 4) return@mapIndexed null
            val lo = values.min(); val hi = values.max()
            val floor = when (i) { 2 -> .08; 4 -> .35; else -> .16 }
            val scaled = (x - (lo + hi) / 2) / max(floor, (hi - lo) / 2)
            (100 * scaled.coerceIn(-1.0, 1.0)).toInt()
        }
        fun quiet(i: Int): Boolean? {
            if (anchor?.let { last.t - it.time in 0..900 } != true ||
                last.wrists[i] == null || last.t - rows.first().t < 850) return null
            val xs = rows.mapNotNull { it.wrists[i] }
            if (xs.size < 8 || xs.size * 5 < rows.size * 4) return null
            val ys = rows.mapNotNull { it.wrists[i+1] }
            return xs.max() - xs.min() < .22 * last.torso * yaw.coerceIn(.8, 1.0) &&
                ys.max() - ys.min() < .22 * last.torso
        }
        val l = left.update(last.t, quiet(0))
        val r = right.update(last.t, quiet(2))
        val rail = if (l == false || r == false) false else if (l == true && r == true) true else null
        return LiveMotion(last.t, axes, rail, anchor?.takeIf { last.t - it.time in 0..600 }, l, r)
    }
}
