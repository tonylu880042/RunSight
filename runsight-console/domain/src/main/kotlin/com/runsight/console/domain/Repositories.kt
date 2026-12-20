package com.runsight.console.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class TreadmillLink {
    /** 綁定中，或 FitOS 主機重啟後重連中。 */
    CONNECTING,
    CONNECTED,
    /** FitOS 在線，但機台未連上（BLE / USB / UART）。 */
    NO_EQUIPMENT,
    /** 連上的不是跑步機。 */
    NOT_TREADMILL,
    /** 這台機台未啟用設備服務。 */
    SERVICE_DISABLED,
    /** 本 App 的 packageName / 簽章未向 FitOS 團隊開通。 */
    NOT_ALLOWED,
}

/** state 只在 link == CONNECTED 時有值。 */
data class TreadmillFeed(val link: TreadmillLink, val state: TreadmillState?)

/**
 * 實作：FitOS AIDL，以及給一般模擬器用的 Mock。收集時連線、取消收集時斷線。
 * 控制方法只在「跑者自己按畫面」時呼叫；系統不會自動依建議改速度／坡度。
 */
interface TreadmillRepository {
    val feed: Flow<TreadmillFeed>

    fun start()
    fun stop()
    /** 回傳實際送出的值（夾過範圍，km/h 或 %）；沒送出回 null。 */
    fun setSpeedKmh(kmh: Double): Double?
    fun setInclinePct(pct: Double): Double?
}

/** 實作：雲端中繼（真手機），以及給 HUD 開發用的 Mock。 */
private val ALWAYS_ONLINE: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true)

interface GaitRepository {
    /** 手機掃描用的配對 URI；null = 不需配對（Mock）。 */
    val pairUri: String? get() = null
    /** 是否連上雲端中繼；false 時手機掃了也連不進來。Mock 永遠 true。 */
    val online: StateFlow<Boolean> get() = ALWAYS_ONLINE
    val peer: StateFlow<Peer?> // null = 未連線
    val metrics: Flow<GaitMetrics>
    val steps: Flow<GaitStep>
    val gestures: Flow<GestureEvent>
    val poseStatus: Flow<PoseStatus>

    suspend fun send(state: TreadmillState)
    suspend fun send(phase: SessionPhase)
}
