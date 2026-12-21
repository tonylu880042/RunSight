package com.runsight.console.presentation

import android.content.Context
import android.graphics.*
import android.view.Choreographer
import android.view.View
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.runsight.console.data.relay.*
import com.runsight.console.domain.*
import org.json.JSONArray
import kotlin.math.*

internal data class ReviewRow(val clip:String, val view:String, val source:String, val marker:Int,
                              val ui:CoachUi, val cadence:String, val bounce:String, val knee:String, val contact:String)
internal val displayed = mutableStateOf<ReviewRow?>(null)

/** Two detached copies follow a single playback clock. No network or treadmill connection. */
internal class RunningReview(context: Context): View(context), Choreographer.FrameCallback {
    private val before = ReferenceAvatar(context)
    private val after = LiveAvatar(context)
    private val clock = Choreographer.getInstance()
    private val rows = JSONArray(context.assets.open("review.json").bufferedReader().use { it.readText() }).let { a ->
        List(a.length()) { i ->
            val row = a.getJSONObject(i)
            val p = row.getJSONObject("p")
            val m = p.gaitMetrics(p.cameraContext(CameraContext())).reliable()
            require(m.motion != null && m.cadenceSpm != null && m.gaitMode == GaitMode.RUNNING)
            val ui = CoachUi(metrics=m,coaching=CoachingOutput(SessionPhase.GUARDING,null,false,gaitMode=m.gaitMode))
            ReviewRow("IMG_"+row.getString("clip"),p.getString("camera_position").replace('_',' ').uppercase(),
                "%.1f s".format(m.motion!!.sampleMs/1000.0),row.getInt("segment"),ui,
                m.cadenceSpm!!.roundToInt().toString(),m.verticalOscillationCm?.let { "%.1f".format(it) } ?: "—",
                m.kneeFlexionDeg?.let { "%.1f°".format(it) } ?: "—",
                m.groundContactMs?.let { ((it.left+it.right)/2).roundToInt().toString() } ?: "—")
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface=Typeface.create("sans-serif-medium",0) }
    private val muted=0xffaebccc.toInt()
    private val accent=0xff42e5c5.toInt()
    private val white=0xfff2f6ff.toInt()
    private val track=0xff384351.toInt()
    private val markers=rows.indices.filter { it==0 || rows[it].clip!=rows[it-1].clip } + rows.size
    private val captions=List(rows.size) { i -> rows[i].clip + "    /    " + rows[i].view + "    /    " + rows[i].source }
    private var start = 0L
    private var frame = -1
    private var solo = false
    private var lastSegment = -1
    private var lastTick = -1L
    private var elapsed = ""
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        clock.postFrameCallback(this)
    }
    override fun onDetachedFromWindow() {
        clock.removeFrameCallback(this)
        super.onDetachedFromWindow()
    }
    override fun doFrame(n:Long) {
        if (start==0L) start=n+2_500_000_000L
        val tick=max(0L, (n-start)*30/1_000_000_000)
        if (tick != lastTick) {
            if (tick / 900 != lastTick / 900 || lastTick < 0) {
                frame = -1
                lastSegment = -1
                solo = tick/900%2 == 1L
            }
            val target=(tick%900).toInt()
            while(frame<target) {
                frame++
                val i=frame/3
                val row=rows[i]
                val time=1_000_000_000L+frame*1_000_000_000L/30
                if (frame%3==0) {
                    if (lastSegment != row.marker) {
                        before.resetReplay()
                        after.resetReplay()
                        lastSegment = row.marker
                    }
                    before.bind(row.ui.metrics!!,row.ui,false,time/1_000_000)
                    after.bind(row.ui.metrics!!,row.ui,false,time/1_000_000)
                    displayed.value=row
                    elapsed="%02d:%02d  /  00:30".format(0,i/10)
                }
                before.doFrame(time)
                after.doFrame(time)
            }
            if (tick%900<3) Log.i("RunningReview","tick=$tick start=$start now=$n")
            lastTick=tick
            invalidate()
        }
        clock.postFrameCallback(this)
    }

    override fun onDraw(c: Canvas) {
        if (frame < 0) return
        val i=frame/3
        c.save()
        c.scale(width/900f,height/540f)
        fun label(s:String,x:Float,y:Float,size:Float,col:Int,align:Paint.Align=Paint.Align.LEFT) {
            paint.color=col;paint.textAlign=align;paint.textSize=size
            c.drawText(s,x,y,paint)
        }
        fun line(x:Float,y:Float,x2:Float,y2:Float,color:Int=track,w:Float=1f) {
            paint.color=color;paint.strokeWidth=w
            c.drawLine(x,y,x2,y2,paint)
        }
        label("RUNNING",16f,28f,15f,accent)
        label(captions[i],450f,28f,16f,white,Paint.Align.CENTER)
        label(elapsed,884f,28f,15f,muted,Paint.Align.RIGHT)
        line(16f,45f,884f,45f)
        line(450f,65f,450f,461f)
        if (!solo) {
            label("BEFORE    /    V4",225f,77f,18f,muted,Paint.Align.CENTER)
            label("AFTER    /    UPDATED RUNNING",675f,77f,18f,accent,Paint.Align.CENTER)
            before.project(c,116f,318f,1f)
            after.project(c,566f,768f,1f)
            for (x in 0..1) {
                label("BACK",116f+x*450,466f,13f,muted,Paint.Align.CENTER)
                label("SIDE",318f+x*450,466f,13f,muted,Paint.Align.CENTER)
            }
        } else {
            label("BACK VIEW",225f,77f,17f,accent,Paint.Align.CENTER)
            label("SIDE VIEW",675f,77f,17f,accent,Paint.Align.CENTER)
            after.project(c,225f,675f,1.05f)
        }
        for (j in 0..4) {
            val l=16f+markers[j]*2.89f
            val r=16f+markers[j+1]*2.89f-5f
            line(l,485f,r,485f,track,4f)
            if (i>=markers[j]) line(l,485f,min(r,16f+frame*2.89f/3),485f,accent,4f)
        }
        val rail=rows[i].ui.metrics?.motion?.rail == true
        label(if(rail)"Possible rail hold" else "Illustrative motion",16f,520f,16f,muted)
        label(if(solo)"Recorded gait  ·  Updated Running" else "Same gait data  ·  Synchronized playback",884f,520f,16f,white,Paint.Align.RIGHT)
        c.restore()
    }
}
