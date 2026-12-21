package com.runsight.console.domain

import kotlin.math.*
import kotlin.test.*

class RunningPoseTest {
    @Test fun supportAndSwingPreserveLegLengthsAndContact() {
        val pose = RunningPose()
        for (duty in listOf(.235f,.31f,.4f,.435f)) for (travel in listOf(145f,175f,226f)) {
            var oldX = 0f
            var oldY = 0f
            for (i in 0..1000) {
                val t = (i%1000)/1000f
                val axis = cos(2*PI.toFloat()*t)
                pose.update(t,duty,travel,7f,25f,axis,axis,axis,axis,axis,-axis,false)
                assertTrue(pose.ground in 124f..158f)
                for (leg in listOf(pose.right, pose.left)) {
                    assertEquals(68f, hypot(leg.kneeX-leg.hipX,leg.kneeY-leg.hipY), .001f)
                    assertEquals(68f, hypot(leg.shoe.x-leg.kneeX,leg.ankleY-leg.kneeY), .001f)
                    assertTrue(leg.ankleY+leg.shoe.sole <= pose.ground+.001f)
                }
                val shoe = pose.right.shoe
                if (t <= duty) assertEquals(0f,shoe.clearance) else assertTrue(shoe.clearance > 0f)
                if (i > 0) {
                    assertTrue(abs(shoe.x-oldX) < 1.5f)
                    assertTrue(abs(pose.right.ankleY-oldY) < 1.5f)
                }
                oldX = shoe.x
                oldY = pose.right.ankleY
            }
        }
    }

    @Test fun higherFlexLowersLandingHipAndShouldersOpposeHips() {
        val pose = RunningPose()
        fun at(degrees: Float, rail: Boolean = false): Float {
            pose.update(0f,.31f,175f,6f,degrees,1f,1f,1f,1f,1f,1f,rail)
            return pose.ground
        }
        assertTrue(at(15f) > at(38f))
        assertTrue(pose.shoulder*pose.yaw < 0)
        at(25f,true)
        assertEquals(0f,pose.shoulder)
    }
}
