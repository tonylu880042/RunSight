package com.runsight.console.domain

import kotlin.math.*

/** Shared sagittal solve for both projections. These are display coordinates, not measurements. */
class RunningPose {
    class Leg {
        val shoe = StridePose()
        var hipX = 0f
        var hipY = 0f
        var kneeX = 0f
        var kneeY = 0f
        var ankleY = 0f

        internal fun solve(ground: Float, yaw: Float, roll: Float, rail: Boolean) {
            hipX = yaw * 4.4f
            hipY = roll
            ankleY = ground - shoe.sole - shoe.clearance * if (rail) .74f else 1f
            val x = shoe.x - hipX
            val y = ankleY - hipY
            val length2 = (x*x + y*y).coerceAtLeast(1f)
            val bend = sqrt(max(0f, 68f*68f/length2 - .25f))
            kneeX = hipX + x*.5f + y*bend
            kneeY = hipY + y*.5f - x*bend
        }
    }

    val right = Leg()
    val left = Leg()
    var yaw = 0f
        private set
    var shift = 0f
        private set
    var ground = 145f
        private set
    var shoulder = 0f
        private set
    var elbow = 0f
        private set
    var wrist = 0f
        private set

    fun update(phase: Float, duty: Float, travel: Float, bounce: Float, flex: Float,
               hip: Float, arm: Float, hand: Float, knee: Float, ankle: Float, height: Float, rail: Boolean) {
        val theta = phase * 6.2831853f
        val c = cos(theta)
        val s = sin(theta)
        // Phase continuity bounds jitter when a far-side landmark disappears.
        yaw = (.64f * (c*.94f-s*.34f) + .36f*hip).coerceIn(-1f,1f)
        shoulder = if (rail) 0f else -.68f*yaw - .32f*arm
        elbow = .54f*c + .46f*arm
        wrist = .46f*(c*.96f+s*.28f) + .54f*hand
        val stance = duty.coerceIn(.235f,.435f)
        val t = phase % .5f
        val loaded = sin(PI.toFloat()*(t/stance).coerceAtMost(1f))
        val flight = sin(PI.toFloat()*((t-stance)/(.5f-stance)).coerceAtLeast(0f))
        val range = (bounce*1.45f).coerceIn(5f,14f)
        val reach = travel.coerceIn(145f,226f)
        val bias = .65f*ankle + .35f*knee - (c*.86f-s*.51f)
        right.shoe.solve(phase,0f,reach,stance,bias,-height,true)
        left.shoe.solve((phase+.5f)%1f,0f,reach,stance,-bias,height,true)
        // Compress through support, then extend. Bound the pelvis to the reachable leg length.
        val landingLength = 136f*cos(flex.coerceIn(14f,40f)*.008726646f)
        val forward = reach*.14f - 5f
        ground = sqrt(landingLength*landingLength-forward*forward) + 15.6f -
            range*.70f*loaded + range*.30f*flight
        shift = (c*.55f + s*.835f) * if (rail) 1.7f else 3.3f
        val roll = shift*.32f
        ground = minOf(ground, limit(right.shoe,yaw,roll,rail), limit(left.shoe,-yaw,-roll,rail))
        right.solve(ground,yaw,roll,rail)
        left.solve(ground,-yaw,-roll,rail)
    }

    private fun limit(foot: StridePose, turn: Float, roll: Float, rail: Boolean): Float {
        val dx = foot.x - 4.4f*turn
        return sqrt(max(0f,135.5f*135.5f-dx*dx)) + roll + foot.sole +
            foot.clearance*(if (rail) .74f else 1f)
    }
}
