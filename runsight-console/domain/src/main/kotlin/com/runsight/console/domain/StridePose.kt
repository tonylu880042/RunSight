package com.runsight.console.domain

import kotlin.math.*

/** One reusable foot pose in avatar units. Phase 0 is contact, 0.5 is opposite contact. */
class StridePose {
    var x = 0f
        private set
    var clearance = 0f
        private set
    var angle = 0f
        private set
    var sole = 15f
        private set
    var pressure = 0f
        private set

    private fun ease(value: Float): Float {
        val u = value.coerceIn(0f, 1f)
        return u*u*(3f-2f*u)
    }

    private fun mix(a: Float, b: Float, k: Float) = a + (b-a)*k

    // The two endpoints meet the belt with its tangential velocity.
    private fun arc(u: Float, a: Float, b: Float, startSlope: Float, endSlope: Float): Float =
        mix(a,b,ease(u)) + u*(1-u)*((1-u)*startSlope - u*endSlope)

    fun solve(t: Float, walk: Float, travel: Float, duty: Float, swingBias: Float, liftBias: Float, running: Boolean = false) {
        val belt = travel.coerceIn(116f, if (running) 226f else 206f)
        val stance = duty.coerceIn(if (running) .235f else .30f, .65f)
        val heel = if (running) -4f else mix(-7f, -18f, walk)
        val push = if (running) 51f else mix(48f, 41f, walk)
        val start = belt * mix(.14f, .255f, walk)
        val heelEnd = mix(.18f, .21f, walk)
        val toeStart = mix(.53f, .64f, walk)
        val u = (t/stance).coerceAtMost(1f)
        val s = ((t-stance)/(1f-stance)).coerceIn(0f,1f)
        // Roll about heel, then forefoot. During swing the shoe folds back before dorsiflexion.
        angle = when {
            u < heelEnd -> heel*(1-ease(u/heelEnd))
            u < toeStart -> 0f
            s == 0f -> push*ease((u-toeStart)/(1-toeStart))
            s < .20f -> mix(push, mix(68f, 52f, walk), ease(s/.20f))
            else -> mix(mix(68f,52f,walk),heel,ease((s-.20f)/.65f))
        }
        val rad = angle * .017453293f
        val sn = sin(rad)
        val cs = cos(rad)
        // Lower envelope of the heel, metatarsal and rounded toe of the shoe sprite.
        sole = max(-10f*sn+14f*cs, max(17f*sn+15f*cs, 31f*sn+12f*cs))
        pressure = if (angle < 0f) -10f else 8f + 22f*ease(angle/25f)
        if (t <= stance) {
            val pivot = if (angle < 0f) -10f else 27f
            x = start - belt*t + pivot*(1f-cs) + 14f*sn
            clearance = 0f
            return
        }

        val endRad = push * .017453293f
        val heelRad = heel * .017453293f
        val release = start - belt*stance + 27*(1-cos(endRad)) + 14*sin(endRad)
        val land = start - 10*(1-cos(heelRad)) + 14*sin(heelRad)
        val slope = -belt*(1-stance)
        val fold = mix(.27f,.15f,walk)
        val rear = if (running) min(release-17f, -belt*.32f) else release - mix(22f,6f,walk)
        val peak = land + mix(9f,5f,walk)
        val extension = .87f
        x = when {
            s < fold -> arc(s/fold,release,rear,slope*fold,0f)
            s < extension -> mix(rear,peak,ease((s-fold)/(extension-fold)))
            else -> arc((s-extension)/(1-extension),peak,land,0f,slope*(1-extension))
        }
        val envelope = 4*s*(1-s)
        x += swingBias.coerceIn(-1f,1f)*envelope*6f
        val lift = if (s < .32f) ease(s/.32f) else 1-ease((s-.32f)/.68f)
        val jogLift = if (running) 45f*lift+12f*envelope else 34f*lift + 11f*envelope
        val walkLift = 6f*lift + 2f*envelope
        clearance = mix(jogLift,walkLift,walk)*(1f+.12f*liftBias.coerceIn(-1f,1f))
    }
}
