"""Build a local, isolated English Console demo with synthetic motion and real coaching timers."""
import shutil, tempfile
from pathlib import Path
src=Path(__file__).resolve().parent
root=src.parents[1]
dest=Path(tempfile.mkdtemp(prefix='rs-gait-'))
print(dest)
shutil.copytree(root/'runsight-console',dest,dirs_exist_ok=True,ignore=shutil.ignore_patterns('build','.gradle','.kotlin','.idea'))
app=dest/'app'
b=app/'build.gradle.kts'
s=b.read_text()
b.write_text(s[:s.index('    val storeFile')].replace('applicationId = "com.ucaremedi.runsight"','applicationId = "com.runsight.preview.gait"')+s[s.index('    buildFeatures'):])
assert 'applicationId = "com.runsight.preview.gait"' in b.read_text()
a=next(app.rglob('MainActivity.kt'))
shutil.copy(src/'GaitSession.kt',a.parent)
shutil.copy(next((root/'runsight-mobile/android/domain/src/main').rglob('GaitMode.kt')),a.parent)
m=a.read_text()
a.write_text(m[:m.index('        tts = TextToSpeech')] + """
        java.util.Locale.setDefault(java.util.Locale.US)
        val config = android.content.res.Configuration(resources.configuration)
        config.setLocale(java.util.Locale.US)
        val localized = createConfigurationContext(config)
        val start = intent.getIntExtra("offset", 0) * 1000L
        val input = GaitSession()
        for (ms in -5000L until start step 100) input.frame(ms)
        val state = androidx.compose.runtime.mutableStateOf(input.frame(start))
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = java.util.Locale.US }
        setContent {
            val vm = viewModel { CoachViewModel(MockTreadmillRepository(), MockGaitRepository(kotlinx.coroutines.flow.emptyFlow())) }
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(1500)
                val base = android.os.SystemClock.elapsedRealtime()
                var prev = state.value.coaching.gaitMode
                android.util.Log.i("GaitDemo", "START " + base)
                for (ms in start+100..172000L step 100) {
                    kotlinx.coroutines.delay((ms-start) - (android.os.SystemClock.elapsedRealtime()-base))
                    val ui = input.frame(ms)
                    state.value = ui
                    if (ui.coaching.gaitMode != prev) {
                        prev = ui.coaching.gaitMode
                        android.util.Log.i("GaitDemo", "MODE " + ms + " " + prev)
                    }
                    if (ui.coaching.speak) {
                        val words = localized.adviceText(ui.coaching.advice!!)
                        android.util.Log.i("GaitDemo", "SPEAK " + ms + " " + words)
                        tts?.synthesizeToFile(words, Bundle(), java.io.File(filesDir, "cue"+ms+".wav"), "cue"+ms)
                    }
                }
                android.util.Log.i("GaitDemo", "END")
            }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides localized,
                androidx.compose.ui.platform.LocalConfiguration provides config) {
                RunSightTheme { CoachScreen(state.value, vm, onClose = ::finish) }
            }
        }
    }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}
""")
p=a.with_name('CoachScreen.kt')
s=p.read_text()
s=s[:s.index('        val chip = ui.peer')] + '''
        val seconds = t?.elapsedS ?: 0
        val stage = when {
            seconds < 7 -> "01 / 05    Easy walk"
            seconds < 16 -> "02 / 05    Brisk walk"
            seconds < 119 -> "03 / 05    Slow jog"
            seconds < 163 -> "04 / 05    Run"
            else -> "05 / 05    Recovery walk"
        }
        TopBar(status, statusColor, stage, RsColors.Good, "SIMULATED GAIT", onClose)
''' + s[s.index('        Row(Modifier.weight(1f)'):]
s=s.replace('StatTile("Heart rate", t?.heartRateBpm?.toString() ?: "--", "bpm"', 'StatTile("Cadence", ui.metrics?.cadenceSpm?.toInt()?.toString() ?: "--", "spm"')
s=s.replace('StatTile("Vertical ratio", e?.verticalRatioPct?.let { "%.1f".format(it) } ?: "--", "%"', 'StatTile("Support time", simulationSupport?.toInt()?.toString() ?: "--", "ms"')
s=s.replace('private val config =','internal var simulationSupport: Double? = null\nprivate val config =')
p.write_text(s)
p=a.with_name('GaitSession.kt')
p.write_text(p.read_text().replace('        val bounce =','        simulationSupport = support\n        val bounce ='))
p=app/'src/main/res/values/strings.xml'
p.write_text(p.read_text().replace('Rebuilding your baseline for this view…','Updating your running baseline…'))
