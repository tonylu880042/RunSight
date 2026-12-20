package com.runsight.mobile.domain

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 跑帶平面軌跡自標定 ＋ 3D 矢狀下肢運動學重建，與 iOS `BeltContactTracker.swift` 逐行對應。
 */
internal class BeltContactTracker {
    data class StanceMetrics(
        val endTs: Long,
        val gctMs: Double,
        val overstrideCm: Double?,
        val kneeFlexionDeg: Double?,
    )

    data class Snapshot(
        val gct: Sided<Double>?,
        val overstrideCm: Double?,
        val kneeFlexionDeg: Double?,
    )

    private val leftFoot = FootAnalyzer(Side.LEFT)
    private val rightFoot = FootAnalyzer(Side.RIGHT)

    fun observe(
        f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double?,
        heightCm: Double,
        minScore: Float,
        windowMs: Long,
    ) {
        val sy = sinYaw ?: return
        leftFoot.observe(f, cmPerPx, sy, heightCm, minScore, windowMs)
        rightFoot.observe(f, cmPerPx, sy, heightCm, minScore, windowMs)
    }

    // Longer walking stances never enter the running GCT or overstride aggregates.
    fun modeSupport(now: Long): Double? {
        val l = leftFoot.modeStance ?: return null
        val r = rightFoot.modeStance ?: return null
        if (now - l.first !in 0..1800 || now - r.first !in 0..1800 ||
            max(l.second, r.second) > min(l.second, r.second) * 1.5) return null
        return (l.second + r.second) / 2
    }

    fun latestContact(): LiveMotion.Contact? = listOfNotNull(leftFoot.hit, rightFoot.hit).maxByOrNull { it.time }

    fun latestStrikePattern(foot: Side): StrikePattern? =
        if (foot == Side.LEFT) leftFoot.lastStrike else rightFoot.lastStrike

    fun snapshot(nowMs: Long, windowMs: Long): Snapshot {
        val from = nowMs - windowMs
        val l = leftFoot.stances.filter { it.endTs >= from }
        val r = rightFoot.stances.filter { it.endTs >= from }
        val gct = if (l.isNotEmpty() && r.isNotEmpty()) {
            Sided(l.map { it.gctMs }.average(), r.map { it.gctMs }.average())
        } else null
        val all = l + r
        return Snapshot(
            gct = gct,
            overstrideCm = all.mapNotNull { it.overstrideCm }.takeIf { it.isNotEmpty() }?.average(),
            kneeFlexionDeg = all.mapNotNull { it.kneeFlexionDeg }.takeIf { it.isNotEmpty() }?.average(),
        )
    }
}

private class FootAnalyzer(private val side: Side) {
    private class FootPoint(val ts: Long, val fx: Double, val fy: Double, val heightCm: Double?)

    val stances = ArrayDeque<BeltContactTracker.StanceMetrics>()
    var lastStrike: StrikePattern? = null
        private set

    private val history = ArrayDeque<FootPoint>()
    private var beltLine: Pair<Double, Double>? = null
    private var framesSinceFit = 0

    private var previousFrame: PoseFrame? = null
    private var inStance = false
    var hit: LiveMotion.Contact? = null
        private set
    var modeStance: Pair<Long, Double>? = null
        private set
    private var continuous = false
    private var touchdownMs = 0.0
    private var icOverstrideCm: Double? = null
    private var icKneeFlexionDeg: Double? = null

    fun observe(
        f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double,
        heightCm: Double,
        minScore: Float,
        windowMs: Long,
    ) {
        val heel = f[if (side == Side.LEFT) Halpe26.L_HEEL else Halpe26.R_HEEL]
        val toe = f[if (side == Side.LEFT) Halpe26.L_BIG_TOE else Halpe26.R_BIG_TOE]
        if (heel.score < minScore || toe.score < minScore) return

        val prior = previousFrame
        previousFrame = f
        val adjacent = prior != null && f.tsMs - prior.tsMs in 1..150
        if (!adjacent) { continuous = false; modeStance = null }
        val fx = (heel.x + toe.x) / 2.0
        val fy = max(heel.y, toe.y).toDouble()

        framesSinceFit++
        if (framesSinceFit >= 10) {
            framesSinceFit = 0
            fitBeltLine(cmPerPx, abs(sinYaw))?.let { beltLine = it }
        }

        val heightAboveBeltCm = beltLine?.let { (slope, intercept) -> ((slope * fx + intercept) - fy) * cmPerPx }
        history.addLast(FootPoint(f.tsMs, fx, fy, heightAboveBeltCm))
        while (history.first().ts < f.tsMs - max(windowMs, 6_000L)) history.removeFirst()
        while (stances.isNotEmpty() && stances.first().endTs < f.tsMs - windowMs) stances.removeFirst()

        val (slope, intercept) = beltLine ?: return
        val hNow = heightAboveBeltCm ?: return
        if (history.size < 2) return
        val prev = history.toList().dropLast(1).let { list -> list.lastOrNull { f.tsMs - it.ts >= 25 } ?: list.lastOrNull() } ?: return
        val dt = (f.tsMs - prev.ts) / 1000.0
        if (dt <= 1e-3 || dt >= 0.25) return
        val vFwdCmPerS = ((fx - prev.fx) / dt) * cmPerPx / sinYaw

        val immediatePrev = history.elementAt(history.size - 2)
        val onGround = hNow <= CONTACT_THRESHOLD_CM && vFwdCmPerS < -20.0

        if (!inStance && onGround) {
            inStance = true
            continuous = adjacent
            touchdownMs = interpolateCrossing(
                immediatePrev.ts.toDouble(), immediatePrev.heightCm ?: (hNow + 2.0),
                f.tsMs.toDouble(), hNow, CONTACT_THRESHOLD_CM,
            )
            if (touchdownMs.isFinite()) hit = LiveMotion.Contact(side, touchdownMs.toLong(), true)
            val heelH = ((slope * heel.x + intercept) - heel.y) * cmPerPx
            val toeH = ((slope * toe.x + intercept) - toe.y) * cmPerPx
            val diff = toeH - heelH
            lastStrike = when {
                diff > 1.5 -> StrikePattern.HEEL
                diff < -1.5 -> StrikePattern.FOREFOOT
                else -> StrikePattern.MIDFOOT
            }
            // 速度反向需等下一幀才確定。只回看相鄰且已貼近跑帶的幀。
            val contactFrame = prior?.takeIf {
                f.tsMs - it.tsMs <= 50 && abs(immediatePrev.heightCm ?: Double.POSITIVE_INFINITY) <= CONTACT_THRESHOLD_CM &&
                    (fx - immediatePrev.fx) / sinYaw < 0
            } ?: f
            val (over, knee) = lift3DSagittalAtIC(contactFrame, cmPerPx, sinYaw, heightCm, minScore)
            icOverstrideCm = over
            icKneeFlexionDeg = knee
        } else if (inStance && !onGround) {
            inStance = false
            val toeOffMs = interpolateCrossing(
                immediatePrev.ts.toDouble(), immediatePrev.heightCm ?: hNow,
                f.tsMs.toDouble(), max(hNow, CONTACT_THRESHOLD_CM + 0.5), CONTACT_THRESHOLD_CM,
            )
            val gct = toeOffMs - touchdownMs
            modeStance = if (continuous && gct in 110.0..950.0) f.tsMs to gct else null
            if (gct in 110.0..420.0) {
                stances.addLast(BeltContactTracker.StanceMetrics(f.tsMs, gct, icOverstrideCm, icKneeFlexionDeg))
            }
            icOverstrideCm = null
            icKneeFlexionDeg = null
        }
    }

    private fun lift3DSagittalAtIC(
        f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double,
        heightCm: Double,
        minScore: Float,
    ): Pair<Double?, Double?> {
        val hip = f[if (side == Side.LEFT) Halpe26.L_HIP else Halpe26.R_HIP]
        val knee = f[if (side == Side.LEFT) Halpe26.L_KNEE else Halpe26.R_KNEE]
        val ankle = f[if (side == Side.LEFT) Halpe26.L_ANKLE else Halpe26.R_ANKLE]
        if (hip.score < minScore || knee.score < minScore || ankle.score < minScore) return null to null

        val kneeZ = (knee.x - hip.x) * cmPerPx / sinYaw
        val kneeY = (knee.y - hip.y) * cmPerPx
        val ankZ = (ankle.x - hip.x) * cmPerPx / sinYaw
        val ankY = (ankle.y - hip.y) * cmPerPx

        val thighLen = hypot(kneeZ, kneeY)
        val shankLen = hypot(ankZ - kneeZ, ankY - kneeY)
        val minSeg = 0.12 * heightCm
        val maxOverstride = 0.45 * heightCm
        if (thighLen < minSeg || shankLen < minSeg || abs(ankZ) > maxOverstride) return null to null

        val dot = kneeZ * (ankZ - kneeZ) + kneeY * (ankY - kneeY)
        val cosAngle = (dot / (thighLen * shankLen)).coerceIn(-1.0, 1.0)
        return ankZ to Math.toDegrees(acos(cosAngle))
    }

    private fun fitBeltLine(cmPerPx: Double, absSinYaw: Double): Pair<Double, Double>? {
        if (history.size < 40) return null
        val xs = history.map { it.fx }.sorted()
        val x10 = xs[xs.size / 10]
        val x90 = xs[xs.size * 9 / 10]
        if ((x90 - x10) * cmPerPx / max(absSinYaw, 0.3) < 15.0) return null

        val bins = 6
        val step = (x90 - x10) / bins
        if (step <= 0.5) return null
        val bx = mutableListOf<Double>()
        val by = mutableListOf<Double>()
        for (b in 0 until bins) {
            val lo = x10 + b * step
            val hi = if (b == bins - 1) x90 + 0.01 else lo + step
            val pts = history.filter { it.fx in lo..hi }
            if (pts.size >= 4) {
                val px = pts.map { it.fx }.sorted()
                val py = pts.map { it.fy }.sorted()
                bx += px[px.size / 2]
                by += py[min(py.size - 1, ((py.size - 1) * 0.92).toInt())]
            }
        }
        if (bx.size < 3) return null
        val mx = bx.average()
        val my = by.average()
        var num = 0.0
        var den = 0.0
        for (i in bx.indices) {
            num += (bx[i] - mx) * (by[i] - my)
            den += (bx[i] - mx) * (bx[i] - mx)
        }
        if (den <= 1e-3) return null
        val slope = (num / den).coerceIn(-0.8, 0.8)
        return slope to (my - slope * mx)
    }

    companion object {
        private const val CONTACT_THRESHOLD_CM = 3.5

        private fun interpolateCrossing(t0: Double, h0: Double, t1: Double, h1: Double, threshold: Double): Double {
            val dh = h1 - h0
            if (abs(dh) <= 1e-6) return (t0 + t1) / 2
            val frac = ((threshold - h0) / dh).coerceIn(0.0, 1.0)
            return t0 + frac * (t1 - t0)
        }
    }
}
