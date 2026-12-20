# Android phone streaming

This JVM module connects a camera host's `PoseSource` to the Console through the RunSight relay. The repository does not include an Android camera app. The host must supply camera frames, pose inference, thermal state and inference timing. Use the paired phone URL from the Console QR code, including the room and final `/phone` path. Only loopback tests can use unencrypted WebSockets.

```kotlin
val stream = PhoneStream(
    client, phoneUrl, token, deviceId, deviceModel, appVersion,
    cameraFps = 30, width = 720, height = 1280, lens = "1x",
    health = { PhoneHealth(thermalName(), lastInferenceMs(), batteryPercent()) },
    config = GaitConfig(cameraPosition = CameraPosition.BACK_LEFT),
)
val job = lifecycleScope.launch { stream.run(poseSource) }
```

Pass upright, leveled, filtered, unmirrored Halpe-26 pixel coordinates with monotonic capture milliseconds. Keep the source live and bounded so reconnects collect fresh frames. Report missing detections as low-confidence frames. Use a host with Internet permission. The host owns the OkHttp client and the camera. Cancel and join the job before switching cameras, dimensions, lens, position, or runner. The stream waits for hello.ack and creates a fresh engine per session. A finite source ends the session. Use the thermal names defined in [the protocol](../../../docs/websocket_protocol_v1.md).

## Local replay

Start the repository relay on a local test machine with `PORT=18787 cargo run --offline` from runsight-relay. Supply an external directory with a segments file containing one space-separated row per clip, e.g. `2598 back_left 0 20140 A`. The test reads A, B and C segments and skips alternate view hypotheses, with inclusive start and exclusive end in milliseconds. Each corresponding `2598.frames` row contains the timestamp followed by 26 space-separated x y score triples at 720 × 1280. The test uses accelerated playback, simulated device health and a test peer. It writes received measurements under the ignored stream/build/replay directory.

From the repository root, run the following commands.

```sh
(cd runsight-mobile/android && RUNSIGHT_REPLAY_DIR=/absolute/path/to/data ./gradlew :stream:test --rerun)
(cd runsight-console && RUNSIGHT_PACKETS="$PWD/../runsight-mobile/android/stream/build/replay" ./gradlew :app:testDebugUnitTest --rerun)
```

Without these environment variables the two integration tests are skipped. Neither test measures display frame rate or end-to-end camera latency.
