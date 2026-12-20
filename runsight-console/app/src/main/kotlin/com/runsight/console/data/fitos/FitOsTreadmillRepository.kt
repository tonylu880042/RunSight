package com.runsight.console.data.fitos

import android.content.Context
import android.util.Log
import com.runsight.console.domain.TreadmillFeed
import com.runsight.console.domain.TreadmillLink
import com.runsight.console.domain.TreadmillRepository
import com.runsight.console.domain.TreadmillState
import com.runsight.console.domain.WorkoutStatus
import com.ucare.fitosequipmentsdk.EquipmentLimits
import com.ucare.fitosequipmentsdk.EquipmentSdkContract
import com.ucare.fitosequipmentsdk.EquipmentServiceClient
import com.ucare.fitosequipmentsdk.EquipmentSnapshot
import com.ucare.fitosequipmentsdk.EquipmentState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlin.math.roundToInt

/**
 * 透過 FitOS Equipment SDK（API 5）讀取跑步機狀態，並轉送跑者在畫面上按的控制。
 * API 5：我們開動的跑帶在 App 離開／解綁時由主機停下；startWorkout() 只在使用者按開始時呼叫。
 *
 * 綁定、主機重啟後重連（等同 DeathRecipient）、回呼轉主執行緒都由 SDK 的
 * EquipmentServiceClient 處理。[feed] 有人收集時 connect()，最後一個收集者離開 5 秒後
 * disconnect()，多個收集者共用同一條綁定；搭配 collectAsStateWithLifecycle
 * 剛好符合官方建議的 onStart / onStop 綁定時機。
 *
 * 注意：FitOS 只接受「由主機開啟、且在前景」的 App 送的控制指令，否則靜默忽略。
 */
class FitOsTreadmillRepository(context: Context) : TreadmillRepository {

    // 所有回呼都在主執行緒，以下狀態不需要同步。
    private var serviceUp = false
    private var unavailable: TreadmillLink? = null
    private var equipment: EquipmentState? = null
    private var snapshot: EquipmentSnapshot? = null
    private var limits: EquipmentLimits? = null
    private var control = EquipmentSdkContract.CONTROL_STATE_INIT
    private var status = WorkoutStatus.IDLE
    private val state = MutableStateFlow(TreadmillFeed(TreadmillLink.CONNECTING, null))

    private val client: EquipmentServiceClient = EquipmentServiceClient(context.applicationContext, object : EquipmentServiceClient.Callback() {
        override fun onServiceConnected() {
            serviceUp = true
            unavailable = null
            limits = client.limits // 控制範圍很少變，取一次快取
            publish()
        }
        override fun onServiceDisconnected() { serviceUp = false; publish() }
        override fun onServiceUnavailable(reason: Int) {
            // SDK 已解綁並停止重試；下次重新收集（畫面回到前景）會再 connect()。
            unavailable = if (reason == EquipmentSdkContract.UNAVAILABLE_NOT_ALLOWED) {
                TreadmillLink.NOT_ALLOWED
            } else TreadmillLink.SERVICE_DISABLED
            publish()
        }
        override fun onConnectionStateChanged(s: EquipmentState) {
            // 服務連上時機台可能還沒連（範圍是空的），機台連上或換機才重抓一次。
            if (s.connectionStatus != equipment?.connectionStatus || s.modelId != equipment?.modelId) limits = client.limits
            equipment = s
            control = s.controlState
            publish()
        }
        override fun onEquipmentDataChanged(s: EquipmentSnapshot) { snapshot = s; publish() }
        override fun onControlStateChanged(controlState: Int) { control = controlState; publish() }
    })

    override val feed: Flow<TreadmillFeed> = state
        .onStart { client.connect() }
        // 解綁後不會收到 onServiceDisconnected；先標成重連中，免得回前景時先閃出舊的「跑步中」。
        .onCompletion { client.disconnect(); serviceUp = false; publish() }
        .shareIn(MainScope(), SharingStarted.WhileSubscribed(5_000), replay = 1)

    override fun start() {
        if (control != EquipmentSdkContract.CONTROL_STATE_START) client.startWorkout()
    }

    override fun stop() = client.stopWorkout()

    /** 範圍一律 km/h，送出時要換回主機單位。跑帶沒在跑就不送：停止後的 setSpeed 會讓跑帶算我們的。 */
    override fun setSpeedKmh(kmh: Double): Double? {
        if (control != EquipmentSdkContract.CONTROL_STATE_START) return null
        val eq = equipment ?: return null
        val l = limits
        val out = speedCommand(kmh, eq.isMetric, l?.runSpeedMinKmh, l?.runSpeedMaxKmh)
        // ponytail: 實機單位問題靠這行對 log；確認後可刪。
        Log.i("RunSight", "setSpeed($out) kmh=$kmh isMetric=${eq.isMetric}")
        client.setSpeed(out)
        return if (eq.isMetric) out else out * MPH_TO_KMH
    }

    /** FitOS 坡度是整數等級。 */
    override fun setInclinePct(pct: Double): Double? {
        if (control != EquipmentSdkContract.CONTROL_STATE_START) return null
        val l = limits
        val level = inclineCommand(pct, l?.runInclineMin, l?.runInclineMax)
        client.setIncline(level)
        return level.toDouble()
    }

    private fun publish() {
        status = workoutStatusOf(control, status)
        val link = linkOf(serviceUp, unavailable, equipment?.connectionStatus, equipment?.equipmentType)
        val s = snapshot
        val eq = equipment
        state.value = TreadmillFeed(
            link,
            if (link == TreadmillLink.CONNECTED && s != null && eq != null) {
                treadmillState(status, eq.isMetric, s.timeElapsed, s.speed, s.incline, s.hr, s.distance)
            } else null,
        )
    }
}

// ---- 以下為純函式，方便在 JVM 單元測試驗證 ----

private const val MPH_TO_KMH = 1.60934

internal fun linkOf(
    serviceUp: Boolean,
    unavailable: TreadmillLink?,
    connectionStatus: String?,
    equipmentType: String?,
): TreadmillLink = when {
    unavailable != null -> unavailable
    !serviceUp || connectionStatus == null -> TreadmillLink.CONNECTING
    connectionStatus != EquipmentSdkContract.STATUS_CONNECTED -> TreadmillLink.NO_EQUIPMENT
    equipmentType != EquipmentSdkContract.TYPE_RUN -> TreadmillLink.NOT_TREADMILL
    else -> TreadmillLink.CONNECTED
}

/**
 * km/h → 主機單位，取到 0.1（英制時 8 km/h 不要送 4.97096…）。
 * 範圍一律 km/h；範圍無效（機台未連上時可能是 0..0）就不夾，交給主機箝制，也避免 coerceIn 丟例外。
 */
internal fun speedCommand(kmh: Double, isMetric: Boolean, minKmh: Double?, maxKmh: Double?): Double {
    val clamped = if (minKmh != null && maxKmh != null && maxKmh > minKmh) kmh.coerceIn(minKmh, maxKmh) else kmh
    return ((if (isMetric) clamped else clamped / MPH_TO_KMH) * 10).roundToInt() / 10.0
}

/** FitOS 坡度是整數等級；範圍無效時不夾。 */
internal fun inclineCommand(pct: Double, min: Int?, max: Int?): Int {
    val level = pct.roundToInt()
    return if (min != null && max != null && max > min) level.coerceIn(min, max) else level
}

/** STOP 只有在跑過之後才算 FINISHED，開機時的 STOP 是 IDLE。 */
internal fun workoutStatusOf(control: Int, previous: WorkoutStatus): WorkoutStatus = when (control) {
    EquipmentSdkContract.CONTROL_STATE_START -> WorkoutStatus.RUNNING
    EquipmentSdkContract.CONTROL_STATE_PAUSE -> WorkoutStatus.PAUSED
    EquipmentSdkContract.CONTROL_STATE_STOP ->
        if (previous == WorkoutStatus.IDLE) WorkoutStatus.IDLE else WorkoutStatus.FINISHED
    else -> WorkoutStatus.IDLE
}

/** Snapshot 欄位是顯示字串：可能是 ""，速度單位跟隨主機 isMetric。 */
internal fun treadmillState(
    status: WorkoutStatus,
    isMetric: Boolean,
    timeElapsed: String,
    speed: String,
    incline: String,
    hr: String,
    distance: String = "",
) = TreadmillState(
    status = status,
    speedKmh = (speed.toDoubleOrNull() ?: 0.0).let { if (isMetric) it else it * MPH_TO_KMH },
    // ponytail: 假設 incline 顯示字串即坡度 %；實機若是「等級」需再換算。
    inclinePct = incline.toDoubleOrNull() ?: 0.0,
    heartRateBpm = hr.toIntOrNull()?.takeIf { it > 0 },
    elapsedS = parseHms(timeElapsed),
    // API 5 文件：Run 的 distance 是 km 或 mi（依 isMetric）；"" → 不送。
    distanceM = distance.toDoubleOrNull()?.let { (if (isMetric) it else it * MPH_TO_KMH) * 1000 },
)

/** "hh:mm:ss" 或 "mm:ss" → 秒；格式不對回 0。 */
internal fun parseHms(s: String): Int =
    s.split(':').fold(0) { acc, part -> acc * 60 + (part.trim().toIntOrNull() ?: return 0) }
