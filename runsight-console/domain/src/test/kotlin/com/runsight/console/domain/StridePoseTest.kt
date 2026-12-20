package com.runsight.console.domain

import kotlin.math.*
import kotlin.test.*

class StridePoseTest {
    private fun StridePose.at(t: Float, walk: Boolean) {
        solve(t, if (walk) 1f else 0f, if (walk) 203f else 181f,
            if (walk) .5656f else 310f * 148 / 120000, 0f, 0f)
    }

    @Test fun briskWalkRollsOnHeelAndToeWithoutAFlightPhase() {
        val foot = StridePose()
        val other = StridePose()
        foot.at(0f, true)
        assertEquals(-18f, foot.angle)
        assertTrue(foot.pressure < 0f)
        foot.at(.15f, true)
        assertEquals(0f, foot.angle)
        val planted = foot.x
        foot.at(.35f, true)
        assertEquals(planted - 203f*.2f, foot.x, .001f)
        foot.at(.55f, true)
        assertTrue(foot.angle > 35 && foot.pressure > 20)
        var doubleSupport = 0
        repeat(1000) { i ->
            foot.at(i / 1000f, true)
            other.at(((i + 500) % 1000) / 1000f, true)
            assertEquals(0f, min(foot.clearance, other.clearance))
            if (max(foot.clearance,other.clearance) == 0f) doubleSupport++
        }
        assertTrue(doubleSupport in 130..134)
    }

    @Test fun slowJogKeepsMeasuredContactAndHasFlightAtEachStep() {
        val foot = StridePose()
        val other = StridePose()
        var flight = 0
        var stance = 0
        repeat(1000) { i ->
            foot.at(i / 1000f, false)
            other.at(((i + 500) % 1000) / 1000f, false)
            if (foot.clearance == 0f) stance++
            if (min(foot.clearance,other.clearance) > 0f) flight++
            assertTrue(max(foot.clearance,other.clearance) > 0)
        }
        assertEquals(310f, stance*120f/148, 1f)
        assertEquals(60000f/148-310, flight*60f/148, 1f)
    }

    @Test fun transitionsStayContinuousAndSoleDoesNotCrossBelt() {
        val foot = StridePose()
        for (j in 0..10) {
            val k = j/10f
            var prevX = 0f
            var prevY = 0f
            for (i in 0..1000) {
                foot.solve((i%1000)/1000f,k,190f,.38f+.19f*k,.8f,-.6f)
                val rad = foot.angle * PI.toFloat()/180
                val y = foot.sole + foot.clearance
                assertTrue(y >= -10*sin(rad)+14*cos(rad)-.001f)
                assertTrue(y >= 17*sin(rad)+15*cos(rad)-.001f)
                assertTrue(y >= 31*sin(rad)+12*cos(rad)-.001f)
                if (i > 0) {
                    assertTrue(abs(foot.x-prevX) < 1.5f)
                    assertTrue(abs(y-prevY) < 1.5f)
                }
                prevX = foot.x
                prevY = y
            }
        }
    }
}
