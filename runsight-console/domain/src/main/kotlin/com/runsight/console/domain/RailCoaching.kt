package com.runsight.console.domain

enum class RailCue(val clipId: String) {
    SINGLE("coach_rail_single"), BOTH("coach_rail_both"),
    SUSTAINED("coach_rail_sustained"), RECOVERY("coach_rail_recovery")
}

/** Runs only on fresh measurements. A treadmill or UI tick cannot extend a hold. */
internal class RailCoaching {
    private var last = -1L
    private var received = -1L
    private var since = -1L
    private var released = -1L
    private var reminded = false
    private var sustained = false
    private var heard = false
    private var camera: CameraContext? = null
    private var lastHoldSampleMs = -1L
    var playing: RailCue? = null
        private set
    val holding get() = since >= 0 && released < 0
    var holdCount: Int = 0
        private set
    var totalHoldMs: Long = 0L
        private set

    fun reset() {
        last = -1
        received = -1
        since = -1
        released = -1
        lastHoldSampleMs = -1
        reminded = false
        sustained = false
        heard = false
        camera = null
        playing = null
    }

    fun resetSession() {
        reset()
        holdCount = 0
        totalHoldMs = 0L
    }

    fun clearPlayback() { playing = null }

    fun started(cue: RailCue) {
        if (playing == cue && holding) heard = true
    }

    fun select(cue: RailCue) {
        playing = cue
        if (cue == RailCue.SUSTAINED) sustained = true
        reminded = true
    }

    fun update(m: GaitMetrics?, t: TreadmillState, now: Long): RailCue? {
        if (t.status != WorkoutStatus.RUNNING || t.speedKmh <= 0) {
            reset()
            return null
        }
        if (received >= 0 && now - received > 350) reset()
        if (m == null) return null
        val sample = m.motion
        val view = m.camera
        if (sample == null || !sample.railFiltered || !view.runnerLocked || view.conflicted ||
            view.position == null || !view.sagittal || m.gaitMode == null || m.gaitMode == GaitMode.UNKNOWN) {
            reset()
            return null
        }
        if (camera?.let { view.changedFrom(it) } == true) reset()
        val time = sample.sampleMs
        if (time <= last) return null
        if (last >= 0 && time - last > 250) reset()
        camera = view
        last = time
        received = now
        if (!sample.holding) {
            // Loss of visibility is never positive evidence of a return to normal swing.
            if (sample.leftRail != false || sample.rightRail != false) {
                reset()
                return null
            }
            if (since < 0) return null
            if (released < 0) {
                playing = null
                released = time
            }
            if (time - released < 5_000) return null
            val praise = heard
            reset()
            return if (praise) RailCue.RECOVERY else null
        }
        if (released >= 0 || since < 0) {
            since = time
            released = -1
            lastHoldSampleMs = time
            playing = null
            reminded = false
            sustained = false
            heard = false
            holdCount += 1
        } else if (lastHoldSampleMs >= 0 && time > lastHoldSampleMs) {
            totalHoldMs += (time - lastHoldSampleMs).coerceAtMost(250L)
            lastHoldSampleMs = time
        }
        val both = sample.rail == true || (sample.leftRail == true && sample.rightRail == true)
        if (playing == RailCue.BOTH && !both) playing = null
        val elapsed = time - since
        return when {
            sustained -> null
            elapsed >= 30_000 -> RailCue.SUSTAINED
            reminded || elapsed < 8_000 || m.gaitMode == GaitMode.WALKING -> null
            both -> RailCue.BOTH
            else -> RailCue.SINGLE
        }
    }
}
