package com.runsight.console.domain

import kotlin.math.*
import kotlin.test.*

class RearArmTest {
    @Test fun projectionPreservesLengthAndRetractsOnBackswing() {
        val arm = RearArm()
        var lastX = Float.POSITIVE_INFINITY
        var lastY = Float.POSITIVE_INFINITY
        for (i in -100..100) {
            val t = i / 100f
            arm.solve(t,t,t)
            val z = 10f + t*33f
            assertEquals(54f, sqrt(arm.dx*arm.dx + arm.dy*arm.dy + z*z), .001f)
            assertTrue(arm.x < lastX && arm.y < lastY)
            assertTrue(arm.dy > 27f && arm.foreX < 0f)
            lastX = arm.x
            lastY = arm.y
        }
    }

    @Test fun oppositeArmsStayBalancedAndOutliersAreBounded() {
        val left = RearArm()
        val right = RearArm()
        for (i in 0..360) {
            val t = i * PI.toFloat()/180f
            val elbow = 1.2f*cos(t)
            val hand = 1.2f*cos(t-.3f)
            val turn = cos(t+.2f)
            left.solve(-elbow,-hand,-turn)
            right.solve(elbow,hand,turn)
            assertEquals(62f, left.x+right.x, .001f)
            assertEquals(-38f, left.y+right.y, .001f)
            assertTrue(abs(right.blade)<=1 && right.dy.isFinite())
        }
    }
}
