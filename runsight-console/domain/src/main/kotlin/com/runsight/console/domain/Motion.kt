package com.runsight.console.domain

import kotlin.math.*

data class MotionSample(
    val sampleMs: Long,
    val axes: List<Float?>,
    val rail: Boolean?,
    val contact: Contact?,
) {
    data class Contact(val foot: Side, val ms: Long, val belt: Boolean)
}

/** Single-render-thread state. Never compare the phone clock to the console clock. */
class MotionClock {
    private var at = -1L
    private var drawn = -1L
    private var lastSample = -1L
    private var lastContact = -1L
    private var cadence = 0f
    private var error = 0f
    private val target = arrayOfNulls<Float>(6)
    val axes = FloatArray(6)
    var phase = 0f
        private set
    var rail = false
        private set
    var anchored = false
        private set
    private var anchorAt = -1L

    fun accept(m: MotionSample, spm: Double, now: Long) {
        if (m.sampleMs <= lastSample || spm !in 30.0..300.0) return
        lastSample = m.sampleMs
        at = now
        cadence = spm.toFloat()
        rail = m.rail == true
        for (i in target.indices) target[i] = m.axes[i]
        val hit = m.contact ?: return
        if (hit.ms <= lastContact) return
        lastContact = hit.ms
        // The legacy pelvis minimum is near midstance, not initial contact.
        val offset = (if (hit.foot == Side.LEFT) .5f else 0f) + if (hit.belt) 0f else .135f
        val expected = (offset + (m.sampleMs - hit.ms) * cadence / 120000f) % 1f
        if (!anchored) {
            phase = expected
            drawn = now
            error = 0f
        } else {
            error = (expected - phase + 1.5f) % 1f - .5f
        }
        anchored = true
        anchorAt = now
    }

    fun advance(now: Long): Boolean {
        if (at < 0 || now - at > 350) {
            anchored = false
            rail = false
            error = 0f
            drawn = -1
            return false
        }
        if (now - anchorAt > 900) anchored = false
        val dt = if (drawn < 0) 0f else (now - drawn).coerceIn(0, 200) / 1000f
        drawn = now
        val step = dt * cadence / 120f
        val correction = error.coerceIn(-step * .65f, step * .65f)
        error -= correction
        phase = (phase + step + correction) % 1f
        val k = 1f - exp(-dt * 22f)
        val t = phase * 6.2831853f
        for (i in axes.indices) {
            val prior = cos(t + when(i) { 0,1 -> .43f; 5 -> -.45f; else -> .55f })
            val value = target[i]?.let { it * .7f + prior * .3f } ?: prior
            axes[i] += k * (value - axes[i])
        }
        return true
    }
}
