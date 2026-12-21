package com.runsight.mobile.domain

/** Capture-time hysteresis. Unknown observations never accumulate dwell time. */
internal class RailFilter {
    private var last = -1L
    private var known = -1L
    private var since = -1L
    private var stable: Boolean? = null

    fun reset() {
        last = -1L
        known = -1L
        since = -1L
        stable = null
    }

    fun update(t: Long, evidence: Boolean?): Boolean? {
        if (t <= last) return stable
        if (last >= 0 && t - last > 250 || known >= 0 && t - known > 350) reset()
        last = t
        if (evidence == null) {
            since = -1
            return stable
        }
        known = t
        if (!evidence && stable == null) stable = false
        if (stable == evidence) since = -1
        else {
            if (since < 0) since = t
            if (t - since >= (if (evidence) 1200 else 600)) {
                stable = evidence
                since = -1
            }
        }
        return stable
    }
}
