package com.runsight.console.domain

import kotlin.test.*

class RailTest {
    private fun raw(t:Long, rail:Boolean?) = MotionSample(t, List(6){null}, rail, null)

    @Test fun legacy2599BurstNeverMovesHands() {
        val c = MotionClock()
        for (t in 6435L..7035L step 100) {
            c.accept(raw(t, if (t in 6535..6635) true else null),195.0,t)
            assertTrue(c.advance(t))
            assertFalse(c.rail)
            assertEquals(0f,c.grip(true))
            assertEquals(0f,c.grip(false))
        }
    }

    @Test fun confirmedLeftOnlyEasesInAndOutWithNoSecondDwell() {
        val c = MotionClock()
        fun at(t:Long, active:Boolean) {
            c.accept(raw(t,null).copy(railFiltered=true,leftRail=active),195.0,t)
            assertTrue(c.advance(t))
            assertEquals(0f,c.grip(false))
        }
        for (t in 0L..500L step 50) {
            at(t,true)
            if (t==250L) assertEquals(.5f,c.grip(true),.001f)
        }
        assertEquals(1f,c.grip(true))
        for (t in 550L..1000L step 50) {
            at(t,false)
            if (t==750L) assertEquals(.5f,c.grip(true),.001f)
        }
        assertEquals(0f,c.grip(true),.001f)
        assertFalse(c.advance(1351))
    }

    @Test fun legacyDwellIgnoresReplaysAndExpiresOnOcclusion() {
        val f = RailFilter()
        for (t in 0L..1100L step 100) assertNull(f.update(t,true))
        assertNull(f.update(1100,false))
        assertTrue(f.update(1200,true)!!)
        assertTrue(f.update(1300,null)!!)
        for (t in 1400L..1900L step 100) assertTrue(f.update(t,false)!!)
        assertFalse(f.update(2000,false)!!)
        for (t in 2100L..2300L step 100) assertFalse(f.update(t,null)!!)
        assertNull(f.update(2400,null))
    }
}
