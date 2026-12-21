# RunSight motion replay

This is an isolated Android visualization prototype. The build script copies the console to a new temporary directory, substitutes the central coach panel, uses a simulated treadmill and packages only selected gait packets. It leaves the installed production package and production source alone. The preview has no connection to treadmill hardware. Use it on an idle test display.

From the project root, run `python3 tools/avatar/prepare.py /path/to/packets` with the existing pose evaluation packet export (C clip/view/segment headers and M time/marker/JSON rows). Build from the printed directory with `./gradlew --offline :app:assembleDebug` when the Gradle dependencies are cached. The debug APK requires API 26 or later. No videos or private device traces belong in source control.

The Android view reads 300 samples in five clips at nominal 10 Hz. The Console payload parser and reliability checks gate the measurements. Cadence advances a shared stride clock. Smoothed pelvic tilt, vertical bounce and pure side-view trunk lean adjust the illustration. Limb trajectories are periodic keyframes. Left and right step times are shown for comparison only. The animation does not reconstruct actual foot strikes or a 3D skeleton. The highlighted instantaneous tilt and the displayed peak drop are different measurements.

For a device benchmark, install the debug APK on a test unit, launch com.runsight.preview.motion/com.runsight.console.presentation.MainActivity and wait for a full 30-second loop. Use adb logcat -s RunMotion:I for draw counts, onDraw CPU recording duration and frame intervals in microseconds (median, p95, p99, maximum). Use adb shell dumpsys gfxinfo com.runsight.preview.motion reset before the measured run, then collect gfxinfo without reset. Test with recording off. Check visible pacing, memory and temperature after at least two hours. The onDraw counter does not measure GPU presentation. Test integrated hardware controls separately before release.

## Revised motion study

The two projections share the same sagittal ankle path. A two-link inverse kinematics solve places the knee, and shoe pitch shifts the support point from heel to forefoot. During swing the rear view exposes the outsole and changes leg draw order. Torso counter-rotation, weight transfer and a small pelvic roll are illustrative. Only the cyan hip reference line represents filtered measured tilt. The numeric pelvic drop label shows a separate peak value.

This replay demonstrates cue placement, independent of the full workout's baseline, voice and sustain rules. Cyan is a coaching focus, not an alert. The camera setup hint takes priority over form cues. Amber shoe light indicates limited visibility. The preview does not diagnose foot strike type. Test using the same 300 packets and capture times as the original prototype.

## V3 offline timing study

Use Python with NumPy for prepare.py. Place the timestamped raw pose logs (2592.err, 2594.err, 2595.err, 2598.err, 2599.err) alongside the packet export. The source layout is timestamp, lock, seven tracker fields and 26 x/y/score triples. The same 300 metric packets remain available. track.py needs exactly the original five excerpts. Its contact anchors are human-reviewed frame estimates for those recordings only. They are not predictions for new runners.

A big-endian Float32 track adds 8 values per display frame. In order these are stride phase (right contact at 0, left at 0.5), arm swing, hand swing, hip turn proxy, knee travel, ankle travel, relative ankle height and a low-wrist-travel flag. The camera points left along all five recordings. Do not apply the signed axes to another view without recalibration. Non-causal smoothing and the rail flag use future frames. This prototype does not run a live contact detector.

Left and right lights display estimated contact onset, with a short fixed highlight. The duration of the highlight does not measure ground contact time. Numeric step times and cadence are historical aggregate metrics and may differ from the current foot sequence. Shoulder depth and hip yaw are illustrative. Compare the two versions at the same source time, not the same pose.

## Live Console

The recording harness shares AvatarRig with the live Console. LiveAvatar consumes the optional gait.metrics motion extension and does not load the replay files, manually reviewed contacts, or offline tracks. See [the WebSocket protocol](../../docs/websocket_protocol_v1.md) and [the Android replay instructions](../../runsight-mobile/android/stream/README.md).

## Five-stage simulated Console recording

From the repository root, run `python3 tools/avatar/session.py`. Build the printed temporary directory with `./gradlew --offline :app:assembleDebug`. The English test application ID is `com.runsight.preview.gait` and its activity is `com.runsight.console.presentation.MainActivity`. Use a dedicated 1280 × 800, 160 dpi emulator with US English offline TTS. The harness uses no equipment connection, camera or remote server. It copies the mobile Kotlin classifier into the preview and drives the actual Console coaching engine, stride clock, avatar and Compose screen. The data is synthetic, including the step intervals, normalized joint positions and support estimates. The top right stage name follows the simulation schedule. The top center mode follows the classifier.

Capture the screen from launch for 175 seconds. The first 5 seconds of simulated steps are preloaded before the visible clock starts. The session runs at real speed. A cadence drop starts at 108 seconds and an overstride at 152 seconds. Monitor `adb logcat -s GaitDemo:I` for mode transitions and actual speech requests. Each speech request renders a local WAV with Android TextToSpeech instead of playing through speakers. The demo preserves the default warm-up, baseline, sustain and voice cooldown durations.

For the video export, place the screen recording as raw.mp4 and the two device files from `run-as com.runsight.preview.gait` (files/cue111000.wav and files/cue156000.wav) in a working directory. Check the log timestamps before export. Capture compare.html at 1280 × 800 with device scale 1 as bg.png in the same directory. From that directory run `bash /path/to/tools/avatar/render-session.sh /absolute/output/directory SECONDS`, replacing SECONDS with the offset between the start of the screen recording and the beginning of the session clock. The short edit omits parts of warm-up and monitoring and inserts a seven-second side-by-side comparison taken from the same session. The full recording preserves all coaching timers.

## Walking and jogging comparison

Keep RunSight-Full.mp4 as the original reference. Record the revised five-stage session with the same inputs, time origin, resolution and camera settings. In the capture directory, run stride-review.py with the destination directory as its argument. Render the resulting walk.html and jog.html plus compare.html to walk.png, jog.png and bg.png at 1280 × 800. Run render-review.sh from that directory with the absolute output directory containing the original reference and the new recording clock offset in seconds. It creates separate V4 files and preserves the reference.

The comparison plays the same four seconds from each build at half speed for each gait. The final seven seconds use real time. Each inset enlarges the shoe region of its own recording. The harness drives the phone classifier with synthetic support times. Longer walking contacts are excluded from the production running GCT field, so the walking renderer estimates stance fraction from cadence. The jog renderer uses reliable bilateral GCT if available, otherwise it uses a nominal duty fraction. The image is an illustration of these signals and cannot verify an individual runner’s shoe contact.

## Rail hold replay against the previous shoulder renderer

Run `python3 tools/avatar/running_review.py runsight-mobile/android/stream/build/replay /path/to/previous` from the repository root with the local Android gait packet exports for 2592, 2594, 2595, 2595C, 2598 and 2599. Supply the prior packet exports and corresponding pre-filter AvatarRig.kt in the second directory. Only use trusted local source files. The script matches timestamps, joint channels and contacts before rendering. The script requires commit `9f2d9f5` in the local Git history. It selects seven locked running excerpts from five clips (300 packets at 10 Hz) and prints a temporary project directory. Keep its private replay assets and APK local.

In that directory run `./gradlew --offline :app:assembleDebug` and `adb install -r app/build/outputs/apk/debug/app-debug.apk`. On a landscape 1280 × 800 emulator run the following commands in succession.

```sh
adb shell am start -S -W -n com.runsight.preview.running/com.runsight.console.presentation.MainActivity
adb shell screenrecord --bit-rate 14000000 --time-limit 65 /sdcard/Download/running.mp4
adb pull /sdcard/Download/running.mp4 raw.mp4
```

Find the first frame showing only the updated back and side views. The preceding 30 seconds show the previous and updated back and side views on the same clock. The following 30 seconds show the updated renderer alone. The harness drives a fixed replay clock and uses a separate English panel with inactive treadmill controls. It does not measure production throughput. The avatar estimates missing motion from stride phase and uses a nominal support fraction when contact duration is unavailable. The animation cannot validate actual foot strikes.

### Profiling both projections

The first 30 seconds alternate draw order each frame and measure the time spent on the UI thread preparing and recording the back and side views. The harness ignores the first 60 ticks, skips undrawn ticks and reports paired sample counts, medians and p95 values in nanoseconds via `adb logcat -d -s RunningReview:I`. These timings exclude GPU completion, Compose updates and screen presentation.

For an RK3288 check, use the same packet exports and screen resolution for both revisions. Run the preview without screen recording, allow one warm-up pass, then collect three passes. Check rendering separately in the production Console using a paired phone, including the 30 Hz to 20 Hz fallback and rail hold. Record the Android version, refresh rate, thermal state and whether hardware acceleration is active. Use `adb shell dumpsys gfxinfo com.ucaremedi.runsight reset` before each production run and `adb shell dumpsys gfxinfo com.ucaremedi.runsight` after it (adjust the package for variants). Check missed frames and latency alongside the replay measurements. The comparison renders extra views and does not exercise the production frame scheduler.
