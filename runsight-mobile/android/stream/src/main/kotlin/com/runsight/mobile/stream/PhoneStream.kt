package com.runsight.mobile.stream

import com.runsight.mobile.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min

data class PhoneHealth(val thermal: String, val inferenceMs: Double, val batteryPct: Int? = null) {
    init {
        require(thermal in listOf("nominal", "fair", "serious", "critical"))
        require(inferenceMs.isFinite() && inferenceMs >= 0)
        require(batteryPct == null || batteryPct in 0..100)
    }
}

/** One session per lens/view. Call run from a lifecycle scope; cancellation closes the socket. */
class PhoneStream(
    private val client: OkHttpClient,
    private val phoneUrl: String,
    private val token: String,
    private val deviceId: String,
    private val deviceModel: String,
    private val appVersion: String,
    private val cameraFps: Int,
    private val width: Int,
    private val height: Int,
    private val lens: String,
    private val health: () -> PhoneHealth,
    private val config: GaitConfig = GaitConfig(),
) {
    init {
        require(phoneUrl.startsWith("wss://") || phoneUrl.startsWith("ws://127.0.0.1:"))
        require(width > 0 && height > 0 && cameraFps > 0 && lens in listOf("1x", "0.5x"))
    }

    /** Feed unmirrored, leveled Halpe-26 observations. The caller owns the camera and OkHttpClient. */
    suspend fun run(source: PoseSource) = withContext(Dispatchers.Default) {
        val sockets = client.newBuilder().pingInterval(5, TimeUnit.SECONDS).build()
        var backoff = 500L
        while (isActive) {
            val ready = CompletableDeferred<GaitConfig>()
            val ended = CompletableDeferred<Unit>()
            val request = Request.Builder().url(phoneUrl).build()
            val socket = sockets.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(envelope("hello", 0L, mapOf(
                        "token" to token, "device_id" to deviceId, "device_model" to deviceModel,
                        "platform" to "android", "app_version" to appVersion, "mock" to false,
                        "camera_position" to config.cameraPosition.wire, "camera_lens" to lens, "camera_fps" to cameraFps,
                    )))
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val packet = runCatching { JSONObject(text) }.getOrNull() ?: return
                    when (packet.optString("type")) {
                        "hello.ack" -> {
                            val heightCm = packet.optJSONObject("payload")?.optJSONObject("runner")?.optDouble("height_cm")
                            ready.complete(config.copy(heightCm = heightCm?.takeIf { it in 80.0..250.0 } ?: config.heightCm))
                        }
                        "error" -> ended.complete(Unit)
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { ended.complete(Unit) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { ended.complete(Unit) }
            })
            var closing = false
            try {
                val session = withTimeoutOrNull(5000) { ready.await() }
                if (session != null && !ended.isCompleted) {
                    backoff = 500L
                    var finished = false
                    val sender = launch {
                        val engine = AnalyzeGaitUseCase(session)
                        var seq = 1L
                        var last = -1L
                        var report = -1L
                        var status = -1L
                        var prior: RunnerLock? = null
                        fun send(type: String, payload: Map<String, Any?>) {
                            // Reconnect rather than replay a long backlog of stale strides.
                            if (socket.queueSize() > 8192L || !socket.send(envelope(type, seq++, payload))) ended.complete(Unit)
                        }
                        var processed = 0
                        var since = -1L
                        source.frames.collect { f ->
                            if (f.tsMs <= last || f.keypoints.size != Halpe26.COUNT || ended.isCompleted) return@collect
                            last = f.tsMs
                            if (since < 0) since = last
                            processed++
                            val obs = RunnerObservation.from(f, width, height, lens == "0.5x")
                            val events = engine.process(f, obs)
                            val changed = prior != engine.runnerLock
                            prior = engine.runnerLock
                            if (changed || last - report >= 100 || last - status >= 1000) {
                                val sample = engine.snapshot(last)
                                report = last
                                send("gait.metrics", sample.toPayload(lens))
                                if (changed || last - status >= 1000) {
                                    status = last
                                    val tracking = when (prior) {
                                        RunnerLock.LOCKED -> "ok"
                                        RunnerLock.SEARCHING -> "searching"
                                        else -> "lost"
                                    }
                                    val device = health()
                                    send("pose.status", mapOf(
                                        "thermal" to device.thermal, "inference_ms" to device.inferenceMs,
                                        "battery_pct" to device.batteryPct, "tracking" to tracking,
                                        "fps" to if (last == since) 0.0 else (processed-1)*1000.0/(last-since),
                                        "runner_lock" to sample.runnerLock.name.lowercase(),
                                        "camera_position" to sample.cameraPosition.wire, "camera_lens" to lens,
                                        "camera_yaw_deg" to sample.cameraYawDeg, "camera_epoch" to sample.cameraEpoch,
                                        "camera_mismatch" to sample.cameraMismatch))
                                    since = last
                                    processed = 1
                                }
                            }
                            if (prior == RunnerLock.LOCKED && engine.suggestedPosition == null) for (e in events) {
                                when (e) {
                                    is GaitStep -> send("gait.step", mapOf("foot" to e.foot.name.lowercase(),
                                        "strike_ts" to e.strikeTs, "strike_pattern" to e.strikePattern?.wire,
                                        "lateral_offset_cm" to e.lateralOffsetCm))
                                    is GestureEvent -> send("gesture", mapOf("gesture" to "hand_raise",
                                        "hand" to e.hand.name.lowercase(), "hold_ms" to e.holdMs))
                                }
                            }
                        }
                        finished = true
                        ended.complete(Unit)
                    }
                    ended.await()
                    sender.cancelAndJoin()
                    if (finished) {
                        closing = socket.close(1000, null)
                        return@withContext
                    }
                }
            } finally {
                if (!closing) socket.cancel()
            }
            delay(backoff)
            backoff = min(8000L, backoff * 2)
        }
    }

    private fun envelope(type: String, seq: Long, payload: Map<String, Any?>) =
        JSONObject().put("type", type).put("seq", seq).put("ts", System.currentTimeMillis())
            .put("payload", JSONObject(payload)).toString()
}
