"""Build an isolated preview from a clean Console copy. No equipment or relay access."""
from pathlib import Path
import sys,shutil,subprocess,tempfile
src=Path(__file__).resolve().parent
dest=Path(tempfile.mkdtemp(prefix='rs-motion-'))
print(dest,flush=True)
shutil.copytree(src.parents[1]/'runsight-console',dest,dirs_exist_ok=True,ignore=shutil.ignore_patterns('build','.gradle','.kotlin','.idea'))
app=dest/'app'
b=app/'build.gradle.kts'
s=b.read_text()
b.write_text(s[:s.index('    val storeFile')] .replace('applicationId = "com.ucaremedi.runsight"','applicationId = "com.runsight.preview.motion"')+s[s.index('    buildFeatures'):])
assert 'applicationId = "com.runsight.preview.motion"' in b.read_text()
assets=app/'src/main/assets'
assets.mkdir(exist_ok=True)
subprocess.run([sys.executable,str(src/'clips.py'),sys.argv[1],str(assets/'motion.json')],check=True)
subprocess.run([sys.executable,str(src/"track.py"),str(Path(sys.argv[1]).parent),str(assets)],check=True)
a=next(app.rglob('MainActivity.kt'))
m=a.read_text()
a.write_text(m[:m.index('        tts = TextToSpeech')] + """
        val config = android.content.res.Configuration(resources.configuration)
        config.setLocale(Locale.US)
        Locale.setDefault(Locale.US)
        val localized = createConfigurationContext(config)
        setContent {
            val vm = viewModel { CoachViewModel(MockTreadmillRepository(), MockGaitRepository(kotlinx.coroutines.flow.emptyFlow())) }
            val ui by vm.ui.collectAsStateWithLifecycle()
            LaunchedEffect(vm) { vm.start() }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides localized,
                androidx.compose.ui.platform.LocalConfiguration provides config) {
                RunSightTheme { CoachScreen(ui, vm, onClose = ::finish) }
            }
        }
    }
}
""".replace("Locale.","java.util.Locale."))
f=a.with_name('CoachScreen.kt')
s=f.read_text()
s=s[:s.index('    if (ui.peer == null && pairUri')] + """
    androidx.compose.ui.viewinterop.AndroidView(factory = { MotionView(it) }, update = { it.running = ui.treadmill?.status == WorkoutStatus.RUNNING }, modifier = Modifier.fillMaxSize())
}
""" + s[s.index('\n@Composable\nprivate fun headerStatus'):]
s=s.replace('TopBar(status, statusColor, chip,','TopBar("RUNSIGHT   /   MOTION REPLAY", RsColors.Good, "SIMULATED TREADMILL",')
s=s[:s.index('                    val e = ui.economy')] + """
                    val reading = replayStats.value
                    StatTile("Left step", reading.left, "ms", Modifier.weight(1f))
                    StatTile("Right step", reading.right, "ms", Modifier.weight(1f))
                    StatTile("Source time", reading.source, "s", Modifier.weight(1f))
                    StatTile("Replay", reading.elapsed, "/ 0:30", Modifier.weight(1f))
""" + s[s.index('                }',s.index('StatTile("Time"')):]
f.write_text(s)
shutil.copy(src/'MotionView.kt',a.parent)
