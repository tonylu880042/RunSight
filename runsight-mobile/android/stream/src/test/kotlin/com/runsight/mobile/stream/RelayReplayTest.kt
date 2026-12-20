package com.runsight.mobile.stream

import com.runsight.mobile.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import okhttp3.*
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.test.*

/** Optional local integration test. See the stream README for replay format and relay setup. */
class RelayReplayTest {
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "RUNSIGHT_REPLAY_DIR", matches = ".+")
    @Test fun replayThroughRelay() {
        val root = System.getenv("RUNSIGHT_REPLAY_DIR")?.let { File(it) } ?: return
        val client = OkHttpClient()
        try {
            val segments = root.resolve("segments").readLines().filter { it.substringAfterLast(" ") in setOf("A", "B", "C") }
            assertTrue(segments.isNotEmpty())
            segments.forEach { line ->
                val (clip, view, from, until, segment) = line.split(" ")
                val key = if (segment == "A") clip else clip + segment
                val room = UUID.randomUUID().toString().replace("-", "").take(22)
                val base = "ws://127.0.0.1:18787/runsight/v1/rooms/$room"
                val ready = CompletableDeferred<Unit>()
                val done = CompletableDeferred<Unit>()
                val messages = mutableListOf<String>()
                val console = client.newWebSocket(Request.Builder().url("$base/console").build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val packet = JSONObject(text)
                            when (packet.getString("type")) {
                                "hello" -> {
                                    assertEquals("test", packet.getJSONObject("payload").getString("token"))
                                    webSocket.send("""{"type":"hello.ack","seq":0,"ts":1,"payload":{}}""")
                                }
                                "gait.metrics", "pose.status", "gait.step" -> messages.add(text)
                                else -> if (packet.optJSONObject("payload")?.opt("connected") == false) done.complete(Unit)
                            }
                        }
                    })
                try {
                    val source = object : PoseSource {
                        override val frames = flow {
                            root.resolve("$clip.frames").forEachLineSuspending { row ->
                                val data = row.split(" ")
                                val ts = data.first().toLong()
                                if (ts in from.toLong() until until.toLong()) {
                                    emit(PoseFrame(ts, data.drop(1).chunked(3).map {
                                        Keypoint(it[0].toFloat(), it[1].toFloat(), it[2].toFloat())
                                    }))
                                    delay(3)
                                }
                            }
                        }
                    }
                    runBlocking {
                        withTimeout(20000) {
                            ready.await()
                            PhoneStream(client, "$base/phone", "test", "dev", "Replay", "1",
                                30, 720, 1280, "1x", { PhoneHealth("nominal", 0.0) },
                                GaitConfig(cameraPosition = CameraPosition.valueOf(view.uppercase()))).run(source)
                            done.await()
                        }
                    }
                    val packets = messages.map { JSONObject(it) }
                    assertTrue(packets.zipWithNext().all { (a,b) -> a.getLong("seq") < b.getLong("seq") })
                    val samples = packets.filter { it.getString("type") == "gait.metrics" }.map { it.getJSONObject("payload") }
                    assertTrue(samples.any { !it.isNull("motion") && !it.isNull("cadence_spm") }, clip)
                    assertTrue(samples.filter { it.getString("runner_lock") != "locked" }.all { it.isNull("motion") })
                    assertTrue(packets.any { it.getString("type") == "pose.status" && it.getJSONObject("payload").has("thermal") })
                    assertTrue(samples.all { it.getString("gait_mode") in setOf("walking", "slow_jog", "running", "unknown") })
                    assertTrue(samples.filter { it.getString("runner_lock") != "locked" }.all { it.getString("gait_mode") == "unknown" })
                    File("build/replay").mkdirs()
                    File("build/replay/$key.jsonl").writeText(messages.joinToString("\n"))
                } finally { console.cancel() }
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private suspend fun File.forEachLineSuspending(block: suspend (String) -> Unit) {
        bufferedReader().use { reader ->
            while (true) block(reader.readLine() ?: break)
        }
    }
}
