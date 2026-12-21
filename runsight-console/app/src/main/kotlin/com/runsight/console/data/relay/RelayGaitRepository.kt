package com.runsight.console.data.relay

import android.util.Log
import com.runsight.console.BuildConfig
import com.runsight.console.domain.CameraContext
import com.runsight.console.domain.CoachingConfig
import com.runsight.console.domain.GaitMetrics
import com.runsight.console.domain.GaitMode
import com.runsight.console.domain.GaitRepository
import com.runsight.console.domain.GaitStep
import com.runsight.console.domain.GestureEvent
import com.runsight.console.domain.Peer
import com.runsight.console.domain.RailFilter
import com.runsight.console.domain.PoseStatus
import com.runsight.console.domain.SessionPhase
import com.runsight.console.domain.Side
import com.runsight.console.domain.StrikePattern
import com.runsight.console.domain.ThermalState
import com.runsight.console.domain.TrackingState
import com.runsight.console.domain.TreadmillState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 經雲端中繼與手機通訊（docs/websocket_protocol_v1.md §2）。
 * Console 啟動時產生房間碼與 token，連上中繼後顯示 [pairUri] 的 QR；手機掃碼後連進同一房間。
 * Console 自己驗證 token，中繼只轉送。
 */
class RelayGaitRepository(private val relayUrl: String, consoleName: String) : GaitRepository, AutoCloseable {

    private val room = randomId()
    private val token = randomId()
    override val pairUri = "runsight://pair?relay=${enc(relayUrl)}&room=$room&token=$token&name=${enc(consoleName)}"
    private val consoleName = consoleName

    private val _peer = MutableStateFlow<Peer?>(null)
    override val peer: StateFlow<Peer?> = _peer.asStateFlow()
    private val _online = MutableStateFlow(false)
    override val online: StateFlow<Boolean> = _online.asStateFlow()
    override val metrics = latest<GaitMetrics>()
    override val steps = latest<GaitStep>()
    override val gestures = latest<GestureEvent>()
    override val poseStatus = latest<PoseStatus>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().pingInterval(5, TimeUnit.SECONDS).build()
    @Volatile private var ws: WebSocket? = null
    @Volatile private var authed = false
    @Volatile private var phase = SessionPhase.IDLE
    private var helloTimeout: Job? = null
    private val seq = AtomicLong(0)
    private val legacyRail = RailFilter()
    private var camera = CameraContext()
    private var lastMeasurement = -1L
    private var trackingLost = false
    private var modeCapable = false

    init {
        // Debug 版印出配對 URI，供 runsight-relay 的 fake_phone 範例在沒有手機時做端對端測試。
        if (BuildConfig.DEBUG) Log.i("RunSight", "pair $pairUri")
        scope.launch { runLink() }
    }

    /** 斷線後以 0.5 → 8 s 指數退避重連，房間碼與 token 不變，手機會自己回來。 */
    private suspend fun runLink() {
        var backoff = 500L
        while (scope.isActive) {
            val done = CompletableDeferred<Unit>()
            var opened = false
            ws = client.newWebSocket(
                Request.Builder().url("$relayUrl/rooms/$room/console").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { opened = true; _online.value = true }
                    override fun onMessage(webSocket: WebSocket, text: String) = onText(text)
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(Unit) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.complete(Unit) }
                },
            )
            done.await()
            ws = null
            _online.value = false
            dropPeer()
            if (opened) backoff = 500
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(8_000)
        }
    }

    private fun onText(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        val p = o.optJSONObject("payload") ?: JSONObject()
        when (o.optString("type")) {
            "relay.peer" -> {
                dropPeer()
                if (p.optBoolean("connected")) {
                    helloTimeout = scope.launch { delay(5_000); if (!authed) kick("hello timeout") }
                }
            }
            "hello" -> if (MessageDigest.isEqual(p.optString("token").toByteArray(), token.toByteArray())) {
                helloTimeout?.cancel()
                legacyRail.reset()
                camera = p.cameraContext(CameraContext())
                lastMeasurement = -1L
                modeCapable = false
                trackingLost = false
                authed = true
                _peer.value = Peer(p.optString("device_model", "Phone"), p.optBoolean("mock"))
                send(
                    "hello.ack",
                    JSONObject()
                        .put("console_name", consoleName)
                        .put("runner", JSONObject().put("height_cm", JSONObject.NULL))
                        .put("targets", JSONObject().put("cadence_spm", JSONArray(listOf(CoachingConfig().cadenceMinSpm, 180.0)))),
                )
                sendPhase()
            } else {
                kick("token mismatch")
            }
            // 驗證前忽略其他訊息（§4.1）。格式不對的單筆訊息直接丟掉，不斷線。
            else -> if (authed) runCatching {
                val type = o.optString("type")
                if (type == "gait.metrics" || type == "pose.status") {
                    val incoming = o.optLong("seq", -1L)
                    if (incoming >= 0 && incoming <= lastMeasurement) return
                    if (incoming >= 0) lastMeasurement = incoming
                    val next = p.cameraContext(camera)
                    if (next.changedFrom(camera) || !next.runnerLocked || next.conflicted) legacyRail.reset()
                    camera = next
                }
                dispatch(type, p)
            }.onFailure { Log.w("RunSight", "Ignored invalid gait message") }
        }
    }

    private fun dispatch(type: String, p: JSONObject) {
        if ((type == "gesture" || type == "gait.step") && (trackingLost || !camera.runnerLocked || camera.conflicted)) return
        when (type) {
            "gait.metrics" -> {
                val raw = p.gaitMetrics(camera)
                val motion = raw.motion
                val decoded = if (motion == null || motion.railFiltered || trackingLost || raw.confidence < .5) {
                    legacyRail.reset()
                    raw
                } else raw.copy(motion = motion.copy(
                    rail = legacyRail.update(motion.sampleMs, motion.rail), railFiltered = true))
                if (decoded.gaitMode != null) modeCapable = true
                val sample = if (modeCapable && decoded.gaitMode == null)
                    decoded.copy(gaitMode = GaitMode.UNKNOWN) else decoded
                metrics.tryEmit(if (trackingLost) sample.copy(confidence = 0.0) else sample)
            }
            "gait.step" -> steps.tryEmit(
                GaitStep(
                    foot = p.side("foot"),
                    strikeTs = p.getLong("strike_ts"),
                    lateralOffsetCm = p.num("lateral_offset_cm"),
                    strikePattern = p.optString("strike_pattern").takeIf { it.isNotEmpty() && !p.isNull("strike_pattern") }
                        ?.let { s -> StrikePattern.entries.firstOrNull { it.name.equals(s, ignoreCase = true) } },
                ),
            )
            "gesture" -> gestures.tryEmit(GestureEvent(p.side("hand"), p.optLong("hold_ms")))
            "pose.status" -> {
                val tracking = TrackingState.valueOf(p.getString("tracking").uppercase())
                trackingLost = tracking != TrackingState.OK
                if (trackingLost || !camera.runnerLocked || camera.conflicted) {
                    legacyRail.reset()
                    // 使舊手機僅從 status 回報的追蹤中斷也能立刻撤回提示。
                    metrics.tryEmit(GaitMetrics(null, null, null, null, null, 0.0, 0, camera = camera,
                        gaitMode = if (modeCapable) GaitMode.UNKNOWN else null))
                }
                poseStatus.tryEmit(
                    PoseStatus(
                        tracking = tracking,
                        fps = p.optDouble("fps", 0.0),
                        inferenceMs = p.optDouble("inference_ms", 0.0),
                        thermal = ThermalState.valueOf(p.getString("thermal").uppercase()),
                        batteryPct = p.num("battery_pct")?.toInt(),
                        camera = camera,
                    ),
                )
            }
        }
    }

    override suspend fun send(state: TreadmillState) {
        if (!authed) return
        send(
            "treadmill.state",
            JSONObject()
                .put("status", state.status.name.lowercase())
                .put("speed_kmh", state.speedKmh)
                .put("incline_pct", state.inclinePct)
                .put("heart_rate_bpm", state.heartRateBpm ?: JSONObject.NULL)
                .put("elapsed_s", state.elapsedS)
                .put("distance_m", state.distanceM ?: JSONObject.NULL)
                .put("mock", false),
        )
    }

    override suspend fun send(phase: SessionPhase) {
        this.phase = phase
        if (authed) sendPhase()
    }

    private fun sendPhase() = send(
        "session.phase",
        JSONObject().put("phase", phase.name.lowercase()).put("phase_started_ts", System.currentTimeMillis()),
    )

    private fun send(type: String, payload: JSONObject) {
        val now = System.currentTimeMillis()
        ws?.send(JSONObject().put("type", type).put("seq", seq.getAndIncrement()).put("ts", now).put("payload", payload).toString())
    }

    private fun kick(reason: String) {
        send("error", JSONObject().put("code", "AUTH_FAILED").put("message", reason))
        send("relay.kick", JSONObject().put("code", 4001).put("reason", reason))
        dropPeer()
    }

    private fun dropPeer() {
        helloTimeout?.cancel()
        authed = false
        _peer.value = null
        metrics.tryEmit(GaitMetrics(null, null, null, null, null, 0.0, 0))
    }

    override fun close() {
        scope.cancel()
        ws?.close(1000, null)
        client.dispatcher.executorService.shutdown()
    }

    private companion object {
        fun <T> latest() = MutableSharedFlow<T>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** 128-bit，base64url 無 padding = 22 字元。 */
        fun randomId(): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun JSONObject.side(k: String) = Side.valueOf(getString(k).uppercase())
    }
}
