"""Create an isolated Console replay build. Input files stay outside version control."""
import json, shutil, subprocess, sys, tempfile
from pathlib import Path
src=Path(__file__).resolve().parent
root=src.parents[1]
reference='0b82608'
packets=Path(sys.argv[1])
dest=Path(tempfile.mkdtemp(prefix='rs-running-'))
def original(path):
    return subprocess.check_output(['git','show',reference+':runsight-console/'+path.as_posix()],cwd=root,text=True)
# Reuse only the reference Console shell, plus current pose and display code.
def tracked(path):
    return subprocess.check_output(['git','ls-tree','-r','--name-only',reference,path],cwd=root,text=True).splitlines()
for name in tracked('runsight-console'):
    path=Path(name).relative_to('runsight-console')
    target=dest/path
    target.parent.mkdir(exist_ok=True,parents=True)
    target.write_bytes(subprocess.check_output(['git','show',reference+':'+name],cwd=root))
    if name.endswith('/gradlew'): target.chmod(0o755)
if (root/'runsight-console/local.properties').exists():
    shutil.copy(root/'runsight-console/local.properties',dest)
app=dest/'app'
b=app/'build.gradle.kts'
s=b.read_text()
b.write_text(s[:s.index('    val storeFile')].replace('applicationId = "com.ucaremedi.runsight"','applicationId = "com.runsight.preview.running"')+s[s.index('    buildFeatures'):])
assert 'applicationId = "com.runsight.preview.running"' in b.read_text()
assets=app/'src/main/assets'
assets.mkdir(exist_ok=True)
rows=[]
segments=[('2594',34,60),('2592',38,17),('2592',63,17),('2598',85,64),('2599',41,50),('2595',20,44),('2595C',25,48)]
for n,(key,start,count) in enumerate(segments):
    data=[e['payload'] for e in map(json.loads,(packets/(key+'.jsonl')).read_text().splitlines()) if e['type']=='gait.metrics']
    for p in data[start:start+count]:
        assert p['runner_lock']=='locked' and p['gait_mode']=='running' and p['motion'] and not p['camera_mismatch']
        rows.append(dict(clip=key[:4],segment=n,p=p))
assert len(rows)==300
(assets/'review.json').write_text(json.dumps(rows))
a=next(app.rglob('MainActivity.kt'))
folder=a.parent
shutil.copy(src/'RunningReview.kt',folder)
domain=next((dest/'domain').rglob('StridePose.kt')).parent
def current(f):
    return root/'runsight-console'/f.relative_to(dest)
for name in ['RunningPose.kt','StridePose.kt']:
    shutil.copy(current(domain/name),domain/name)
(domain/'ReferenceStride.kt').write_text(original((domain/'StridePose.kt').relative_to(dest)).replace('StridePose','ReferenceStride'))
for ref in [False,True]:
    for filename in ['AvatarRig.kt','LiveAvatar.kt']:
        file=folder/filename
        s=original(file.relative_to(dest)) if ref else current(file).read_text()
        if ref:
            for old,new in [('AvatarRig','ReferenceRig'),('LiveAvatar','ReferenceAvatar'),('StridePose','ReferenceStride')]:
                s=s.replace(old,new)
                file=file.with_name(file.name.replace(old,new))
        if filename=='LiveAvatar.kt':
            s=s.replace('private val motion =','private var motion =').replace('slow: Boolean) {','slow: Boolean, timestamp: Long) {').replace('System.nanoTime()/1_000_000','timestamp')
            s=s[:s.index('    override fun onDraw')]+"""
    fun resetReplay() {
        motion=MotionClock()
        active=false
        previous=0L
        due=0L
        bounce=0f
        tilt=0f
        lean=0f
    }
    fun project(c:Canvas, rear:Float, side:Float, scale:Float) {
        prepareStride()
        c.save()
        c.translate(0f,448f-461f*scale)
        c.scale(scale,scale)
        c.shadow(rear/scale);c.shadow(side/scale)
        c.runner(rear/scale,true);c.runner(side/scale,false)
        c.restore()
    }
}
"""
        file.write_text(s)
s=a.read_text()
a.write_text(s[:s.index('        tts = TextToSpeech')]+"""
        java.util.Locale.setDefault(java.util.Locale.US)
        val config = android.content.res.Configuration(resources.configuration)
        config.setLocale(java.util.Locale.US)
        val localized = createConfigurationContext(config)
        setContent {
            val vm = viewModel { CoachViewModel(MockTreadmillRepository(), MockGaitRepository(kotlinx.coroutines.flow.emptyFlow())) }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides localized,
                androidx.compose.ui.platform.LocalConfiguration provides config) {
                RunSightTheme { CoachScreen(CoachUi(), vm, onClose = ::finish) }
            }
        }
    }
}
""")
p=folder/'CoachScreen.kt'
s=p.read_text()
s=s[:s.index('        val (status, statusColor)')]+'''
        val row = displayed.value
        TopBar("RunSight    /    Running replay", RsColors.Good, "RECORDED GAIT", RsColors.TextDim, "5 CLIPS", onClose)
''' +s[s.index('        Row(Modifier.weight(1f)'):]
s=s[:s.index('                    val e = ui.economy')]+'''
                    StatTile("Cadence", row?.cadence ?: "—", "spm", Modifier.weight(1f))
                    StatTile("Bounce", row?.bounce ?: "—", "cm", Modifier.weight(1f))
                    StatTile("Knee at contact", row?.knee ?: "—", "", Modifier.weight(1f))
                    StatTile("Ground contact", row?.contact ?: "—", "ms", Modifier.weight(1f))
''' +s[s.index('                }',s.index('StatTile("Time"')):]
s=s[:s.index('    if (ui.peer == null && pairUri')] + '''
    androidx.compose.ui.viewinterop.AndroidView(factory = { RunningReview(it) }, modifier = Modifier.fillMaxSize())
}
'''
p.write_text(s)
print(dest)
