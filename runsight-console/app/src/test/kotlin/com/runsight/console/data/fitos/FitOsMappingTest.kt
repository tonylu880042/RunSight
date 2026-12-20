package com.runsight.console.data.fitos

import com.runsight.console.domain.TreadmillLink
import com.runsight.console.domain.WorkoutStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FitOsMappingTest {
    @Test
    fun snapshotStrings() {
        val metric = treadmillState(WorkoutStatus.RUNNING, isMetric = true, "00:05:12", "10.5", "2.0", "148")
        assertEquals(10.5, metric.speedKmh)
        assertEquals(2.0, metric.inclinePct)
        assertEquals(148, metric.heartRateBpm)
        assertEquals(312, metric.elapsedS)
        assertNull(metric.distanceM)                    // 沒給 distance
        assertEquals(1500.0, treadmillState(WorkoutStatus.RUNNING, true, "", "", "", "", "1.5").distanceM!!, 0.001)
        assertEquals(1609.34, treadmillState(WorkoutStatus.RUNNING, false, "", "", "", "", "1.0").distanceM!!, 0.01)

        val imperial = treadmillState(WorkoutStatus.RUNNING, isMetric = false, "", "6.0", "", "0")
        assertEquals(9.656, imperial.speedKmh, 0.001) // mph → km/h
        assertEquals(0.0, imperial.inclinePct)          // "" = 不適用
        assertNull(imperial.heartRateBpm)               // 0 = 沒戴心率帶
        assertEquals(0, imperial.elapsedS)
        assertEquals(0, parseHms("1:xx:00"))
    }

    @Test
    fun controlState() {
        assertEquals(WorkoutStatus.IDLE, workoutStatusOf(0, WorkoutStatus.IDLE)) // 開機時的 STOP
        assertEquals(WorkoutStatus.RUNNING, workoutStatusOf(1, WorkoutStatus.IDLE))
        assertEquals(WorkoutStatus.PAUSED, workoutStatusOf(2, WorkoutStatus.RUNNING))
        assertEquals(WorkoutStatus.FINISHED, workoutStatusOf(0, WorkoutStatus.PAUSED))
        assertEquals(WorkoutStatus.IDLE, workoutStatusOf(-1, WorkoutStatus.RUNNING))
    }

    @Test
    fun commands() {
        assertEquals(10.5, speedCommand(10.5, true, 0.8, 20.0))
        assertEquals(20.0, speedCommand(25.0, true, 0.8, 20.0))      // 夾上限
        assertEquals(5.0, speedCommand(8.0, false, 0.8, 20.0))       // km/h → mph，取 0.1
        assertEquals(12.4, speedCommand(30.0, false, 0.8, 20.0))     // 英制：先用 km/h 夾再換算
        assertEquals(12.0, speedCommand(12.0, true, 0.0, 0.0))       // 機台未連上的空範圍：不夾、不丟例外
        assertEquals(3, inclineCommand(2.6, 0, 15))
        assertEquals(0, inclineCommand(-1.0, 0, 15))
        assertEquals(-3, inclineCommand(-5.0, -3, 15))
        assertEquals(8, inclineCommand(8.0, 0, 0))
    }

    @Test
    fun nudgeBase() {
        val base = com.runsight.console.presentation.CoachViewModel.Companion::nudgeBase
        assertEquals(8.0, base(8.0, null, 10_000))              // 沒送過 → 遙測值
        assertEquals(9.0, base(8.0, 9.0 to 9_000L, 10_000))    // 剛送過 → 目標，連按才會累加
        assertEquals(8.0, base(8.0, 9.0 to 6_000L, 10_000))    // 過期 → 遙測值（面板可能改過）
    }

    @Test
    fun link() {
        assertEquals(TreadmillLink.CONNECTING, linkOf(false, null, null, null))
        assertEquals(TreadmillLink.NOT_ALLOWED, linkOf(true, TreadmillLink.NOT_ALLOWED, "connected", "Run"))
        assertEquals(TreadmillLink.NO_EQUIPMENT, linkOf(true, null, "searching", ""))
        assertEquals(TreadmillLink.NOT_TREADMILL, linkOf(true, null, "connected", "Bike"))
        assertEquals(TreadmillLink.CONNECTED, linkOf(true, null, "connected", "Run"))
    }
}
