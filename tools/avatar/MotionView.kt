package com.runsight.console.presentation

import android.content.Context
import android.graphics.*
import android.view.*
import android.util.Log
import androidx.core.graphics.PathParser
import com.runsight.console.data.relay.*
import com.runsight.console.domain.reliable
import org.json.JSONArray
import kotlin.math.*

internal data class Reading(val left:String="—",val right:String="—",val source:String="—",val elapsed:String="0:00")
internal val replayStats=androidx.compose.runtime.mutableStateOf(Reading())

/** Isolated recording harness. The avatar illustrates metrics, not a recovered 3D pose. */
internal class MotionView(context: Context) : AvatarRig(context), Choreographer.FrameCallback {
    private val ends=intArrayOf(0,60,100,160,220,300)
    private val samples = JSONArray(context.assets.open("motion.json").bufferedReader().use { it.readText() })
    private val data = List(samples.length()) { i ->
        val p=samples.getJSONObject(i).getJSONObject("p")
        p.gaitMetrics(p.cameraContext(com.runsight.console.domain.CameraContext())).reliable()
    }
    private val readings=List(data.size){i ->
        val times=data[i].stepTimeMs
        Reading(times?.left?.roundToInt()?.toString()?:"—",times?.right?.roundToInt()?.toString()?:"—",
            "%.1f".format(samples.getJSONObject(i).getInt("ms")/1000.0),"0:%02d".format(i/10))
    }
    private val clock=Choreographer.getInstance()
    var running=false
    private var previousIndex=-1
    private var epoch=0L
    private var tick=-1L
    private var last=0L
    // Eight channels per replay frame, baked off-device. No pose model or per-frame IO.
    private val track=java.io.DataInputStream(context.assets.open("joint-track.bin").buffered()).use { input ->
        FloatArray(900*8){input.readFloat()}
    }
    private var offset=0
    override val armSwing get()=track[offset+1]
    override val handSwing get()=track[offset+2]
    override val hipTurn get()=track[offset+3]
    override val kneeTravel get()=track[offset+4]
    override val ankleTravel get()=track[offset+5]
    override val ankleHeight get()=track[offset+6]
    override val rail get()=track[offset+7]>.5f
    private val drawUs=ArrayList<Long>(1000)
    private val intervals=ArrayList<Long>(1000)
    private var prevDraw=0L
    private var loop=-1
    init {
        Log.i("RunMotion","textureBytes="+textureBytes+" valid="+data.count{it.cadenceSpm!=null})
    }
    override fun onAttachedToWindow(){ super.onAttachedToWindow(); clock.postFrameCallback(this) }
    override fun onDetachedFromWindow(){ clock.removeFrameCallback(this); super.onDetachedFromWindow() }
    override fun doFrame(n:Long) {
        clock.postFrameCallback(this)
        if(!running) {
            if(epoch!=0L) epoch+=n-last
            last=n
            return
        }
        if(epoch==0L) epoch=n
        val frame=(n-epoch+4000000L)*30/1000000000L
        if(frame==tick)return
        tick=frame
        val cycle=((n-epoch)/30000000000L).toInt()
        if(cycle!=loop){
            if(intervals.isNotEmpty() && loop>=0){
                fun stats(a:List<Long>):String {
                    val s=a.sorted()
                    return listOf(50,95,99,100).map { s[(s.size-1)*it/100] }.toString()
                }
                Log.i("RunMotion","pass=$loop draws=${drawUs.size} drawUs=${stats(drawUs)} intervalUs=${stats(intervals)} slow=${intervals.count{it>50000}}")
            }
            intervals.clear();drawUs.clear();prevDraw=0;loop=cycle
            Log.i("RunMotion","START $cycle")
        }
        val replayFrame=(frame%900L).toInt()
        offset=replayFrame*8
        seconds=replayFrame/30f
        val m=data[index()]
        if(previousIndex != index()){
            previousIndex=index()
            replayStats.value=readings[previousIndex]
        }
        val dt=if(last==0L)0f else (n-last)/1e9f
        last=n
        phase=track[offset]
        val k=if(replayFrame%3==0 && index() in ends)1f else 1f-exp(-dt*11f)
        tilt+=k*((m.pelvicTiltDeg?.toFloat()?:0f)-tilt)
        bounce+=k*((m.verticalOscillationCm?.toFloat()?:0f)-bounce)
        lean+=k*((if(m.camera.position?.oblique==false)m.trunkLeanDeg?.toFloat()?:0f else 0f)-lean)
        invalidate()
    }
    private fun index()=offset/24
    private class Captions(val title:String,val drop:String,val lean:String,val bounce:String,val cadence:String,val clip:String)
    private val labels=List(data.size){ i ->
        val m=data[i]
        val r=samples.getJSONObject(i)
        val camera=r.getJSONObject("p").getString("camera_position").replace('_',' ').uppercase()
        Captions("IMG_${r.getString("clip")}    /    $camera",
            angleLabel(m.pelvicDropMaxDeg?.let{ max(it.left,it.right) }),
            angleLabel(m.trunkLeanDeg?.takeIf{m.camera.position?.oblique==false}),
            m.verticalOscillationCm?.let{"%.1f cm".format(it)}?:"—",
            m.cadenceSpm?.let{"${it.roundToInt()} spm"}?:"—","CLIP  0${ends.count{it<=i}}  /  05")
    }
    override fun onDraw(c:Canvas) {
        val start=System.nanoTime()
        if(prevDraw>0)intervals.add((start-prevDraw)/1000)
        prevDraw=start
        val i=index();val m=data[i];val row=samples.getJSONObject(i)
        val p=row.getJSONObject("p")
        val label=labels[i]
        val drop=m.pelvicDropMaxDeg?.let{max(it.left,it.right)}
        hipAlert=(drop ?: 0.0)>com.runsight.console.domain.CoachingConfig().pelvicDropMaxDeg
        focus=when(p.getJSONObject("camera_setup").getString("hint")){
            "feet"->Focus.FEET
            "toward_back"->Focus.ANGLE
            "hips"->Focus.FRAMING
            else->when {
                m.trunkLeanDeg!=null && m.camera.position?.oblique==false -> Focus.LEAN
                drop!=null && m.pelvicTiltDeg!=null -> Focus.HIPS
                else -> Focus.RHYTHM
            }
        }
        val hint=when(focus){
            Focus.FEET->"Keep both shoes in view."
            Focus.ANGLE->"When stopped, move the camera toward the rear."
            Focus.FRAMING->"Keep both hips and feet visible."
            Focus.HIPS->"Keep your hips level through each step."
            Focus.LEAN->"Stay tall with a slight forward lean."
            Focus.RHYTHM->"Keep a steady rhythm."
        }
        val setup=focus==Focus.FEET || focus==Focus.ANGLE || focus==Focus.FRAMING

        with(c){
            save();scale(width/900f,height/540f)
            txt("STEP TIMING",17f,378f,13f,dim,true)
            for(j in 0..1){
                val hit=(phase+if(j==0).5f else 0f)%1f<.20f
                ink.color=if(hit)teal else line
                drawRoundRect(17f+j*50f,390f,59f+j*50f,425f,8f,8f,ink)
                txt(if(j==0)"L" else "R",33f+j*50f,414f,17f,if(hit)Color.BLACK else dim,true)
            }
            txt(if(rail)"RAIL HOLD" else "ESTIMATED",17f,446f,12f,dim,true)
            txt("FORM ANALYSIS",10f,24f,15f,teal,true)
            txt(label.title,340f,24f,15f,white,true)
            txt("V3  /  MOTION STUDY",713f,24f,14f,dim,true)
            rule(10f,43f,890f,43f,line)
            txt("BACK VIEW",12f,72f,14f,dim,true);txt("SIDE VIEW",470f,72f,14f,dim,true)
            rule(450f,62f,450f,466f,line)
            shadow(226f);shadow(679f)
            runner(226f,true);runner(679f,false)

            metric("PELVIC DROP",17f,239f,label.drop,if(focus==Focus.HIPS)cyan else dim)
            metric("TRUNK LEAN",769f,147f,label.lean)
            metric("BOUNCE",469f,220f,label.bounce)
            metric("CADENCE",777f,372f,label.cadence,teal)
            if(focus==Focus.HIPS)rule(117f,245f,188f,289f,cyan)
            if(m.verticalOscillationCm!=null){
                val h=bounce*1.4f
                rule(565f,236f-h,565f,236f+h,blue,2f)
                rule(559f,236f-h,571f,236f-h,blue,2f)
                rule(559f,236f+h,571f,236f+h,blue,2f)
            }

            for(j in 0..4){
                val l=10+ends[j]*2.94f;val r=ends[j+1]*2.94f+6
                rule(l,483f,r,483f,line,4f)
                if(i>=ends[j])rule(l,483f,min(r,10+seconds*29.4f),483f,teal,4f)
            }
            txt(if(setup)"CAMERA" else "FORM CUE",10f,519f,14f,dim,true)
            txt(hint,105f,519f,17f,if(setup)gold else cyan)
            txt(label.clip,776f,519f,15f,white,true)
            restore()
        }
        drawUs.add((System.nanoTime()-start)/1000)
    }
    private fun angleLabel(v:Double?)=v?.let{"%.1f°".format(it)}?:"—"
}
