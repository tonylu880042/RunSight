package com.runsight.mobile.domain

import kotlin.test.*

class GaitModeTest {
    @Test fun requireTwoDistinctVotesAndHysteresisAcrossJogBoundary() {
        val tracker = GaitModeTracker()
        fun vote(n: Int, cadence: Double) = tracker.update(n * 360L,
            (n-3..n).map { it * 360L }, cadence, 6.0, 260.0)
        assertEquals(GaitMode.UNKNOWN, vote(3, 155.0))
        assertEquals(GaitMode.SLOW_JOG, vote(4, 155.0))
        assertEquals(GaitMode.SLOW_JOG, vote(5, 167.0))
        assertEquals(GaitMode.UNKNOWN, vote(6, 171.0))
        assertEquals(GaitMode.RUNNING, vote(7, 171.0))
        assertEquals(GaitMode.RUNNING, vote(8, 162.0))
        assertEquals(GaitMode.UNKNOWN, vote(9, 158.0))
        assertEquals(GaitMode.SLOW_JOG, vote(10, 158.0))
    }

    @Test fun distinctStepsAndSupportOverrideCadence() {
        fun classify(period: Long, support: Double?, vo: Double?): GaitMode {
            val tracker = GaitModeTracker()
            fun at(n: Long) = tracker.update(n * period, (0L..n).map { it * period }, 60000.0/period, vo, support)
            assertEquals(GaitMode.UNKNOWN, at(3))
            assertEquals(GaitMode.UNKNOWN, at(3))
            val mode = at(4)
            assertEquals(GaitMode.UNKNOWN, tracker.update(4*period + 1200, (0L..4).map { it*period }, 60000.0/period, vo, support))
            return mode
        }
        assertEquals(GaitMode.WALKING, classify(500, 620.0, 5.5))
        assertEquals(GaitMode.WALKING, classify(400, 460.0, 6.0))
        assertEquals(GaitMode.SLOW_JOG, classify(400, 310.0, 3.0))
        assertEquals(GaitMode.RUNNING, classify(330, null, 6.0))
        assertEquals(GaitMode.UNKNOWN, classify(400, null, 3.0))
    }
}
