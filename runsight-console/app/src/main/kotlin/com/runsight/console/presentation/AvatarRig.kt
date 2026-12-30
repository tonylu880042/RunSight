package com.runsight.console.presentation

import android.content.Context
import android.graphics.*
import android.view.View
import com.runsight.console.domain.RearArm
import com.runsight.console.domain.StridePose
import com.runsight.console.domain.RunningPose
import androidx.core.graphics.PathParser
import kotlin.math.*

/** Shared live/replay renderer. Only local joint transforms run on each frame. */
internal abstract class AvatarRig(context: Context) : View(context) {
    protected var seconds = 0f
    protected var phase = 0f
    protected var tilt = 0f
    protected var lean = 0f
    protected var bounce = 0f
    protected var hipAlert = false
    protected var runningPose = false
    protected var standing = false
    protected var landingFlex = 24f
    private val run = RunningPose()
    protected var walkMix = 0f
    protected var useStridePose = false
    protected var beltTravel = 180f
    protected var supportFraction = .38f
    private val rightFoot = StridePose()
    private val leftFoot = StridePose()

    // Solve once per draw. Both projections use the same shoe, clearance and stance.
    protected fun prepareStride() {
        if (standing) {
            bracing = 0f
            return
        }
        // Rail evidence constrains the hands only. Never change the measured stride.
        bracing = (grip(true) + grip(false)) * .5f
        if (runningPose) {
            run.update(phase, supportFraction, beltTravel, bounce, landingFlex, hipTurn, armSwing,
                handSwing, kneeTravel, ankleTravel, ankleHeight, false)
            return
        }
        if (!useStridePose) return
        val travel = ankleTravel - cos(phase*tau+.48f)
        rightFoot.solve(phase, walkMix, beltTravel, supportFraction, travel, -ankleHeight)
        leftFoot.solve((phase+.5f)%1f, walkMix, beltTravel, supportFraction, -travel, ankleHeight)
    }
    protected var showContact = true
    protected var strideScale = 1f
    protected abstract val armSwing: Float
    protected abstract val handSwing: Float
    protected abstract val hipTurn: Float
    protected abstract val kneeTravel: Float
    protected abstract val ankleTravel: Float
    protected abstract val ankleHeight: Float
    protected abstract val rail: Boolean
    protected open fun grip(left: Boolean) = if (rail) 1f else 0f
    private var bracing = 0f
    protected val textureBytes get() = sprites.values.sumOf { it.pixels.allocationByteCount }

    protected val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val face = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    protected val blue = 0xff7cb9f5.toInt()
    protected val teal = 0xff4ade80.toInt()
    protected val dim = 0xffb5bcc8.toInt()
    protected val gold = 0xfff4c779.toInt()
    protected val white = 0xffffffff.toInt()
    protected val line = 0xff313640.toInt()

    // Bake the vector layers once. Coordinates are relative to each joint.
    private class Sprite(val pixels:Bitmap,val dx:Float,val dy:Float)
    // All Views are constructed on the main thread. Keep only cropped pixels, never a Context.
    private companion object {
        val sprites = mutableMapOf<String, Sprite>()
    }
    private fun bake(key:String, vararg layers:Pair<String,String>) {
        val b = Bitmap.createBitmap(200,320,Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(2f,2f)
        c.translate(50f,68f)
        val bounds=RectF()
        for ((palette,path) in layers) {
            val colors=palette.split(" ").map { Color.parseColor("#"+it) }
            val shape=PathParser.createPathFromPathData(path)
            val r=RectF()
            shape.computeBounds(r,true)
            bounds.union(r)
            ink.color=colors.first()
            ink.shader=if(colors.size==1) null else LinearGradient(r.left,0f,r.right,0f,colors.toIntArray(),null,Shader.TileMode.CLAMP)
            c.drawPath(shape,ink)
        }
        ink.shader=null
        val x=floor(98+2*bounds.left).toInt()
        val y=floor(134+2*bounds.top).toInt()
        sprites[key]=Sprite(Bitmap.createBitmap(b,x,y,ceil(bounds.width()*2+5).toInt(),
            ceil(bounds.height()*2+5).toInt()),x-100f,y-136f)
    }
    private val skin="99503d d4835d f4b884 ffcca0 d7835d"
    private val navy="101c32 293b59 445875 182238"
    private val jersey="082354 084698 1067cb 1b85dd 1a68b7 08295e"
    private fun art(){
        bake("back",
            skin to "M-9 -54 L10 -54 Q7 -37 23 -34 L0 -8 -23 -34 Q-7 -37 -9 -54",

            jersey to "M-11 -41 C-17 -35 -33 -36 -36 -25 Q-37 -8 -30 4 Q-21 29 -26 49 Q0 54 26 49 Q21 27 30 4 Q37 -8 36 -25 C33 -36 17 -35 11 -41 Q0 -33 -11 -41",
            "0d428a" to "M-31 -18 Q-22 2 -8 4 Q-24 1 -19 21 L-29 6 M31 -18 Q22 2 8 4 Q24 1 19 21 L29 6 M-24 32 Q-9 41 16 35 L-23 39 M-23 43 L15 46 -24 48",
            "4ba6ee" to "M-34 -29 L-16 -36 -5 -31 -18 -33 M34 -29 L16 -36 5 -31 18 -33 M-17 -11 Q-9 -9 -3 0 L-12 -6",
            "081f47" to "M-12 -40 Q0 -34 12 -40 L14 -38 Q0 -29 -14 -38 Z",
            "a9e8ff" to "M-5 -24 L-2 -24 1 -18 -2 -18 M0 -24 L3 -24 6 -18 3 -18 M-26 41 L-24 41 -24 47 -26 47 M26 41 L24 41 24 47 26 47")
        // Mirrored fabric folds move separately from the spine and collar.
        bake("blade",
            "45052d65" to "M-9 -8 Q-2 8 9 10 L7 17 Q-6 12 -9 -8",
            "665cbfff" to "M-10 -10 Q-2 -16 10 -12 L12 -8 Q3 -13 -10 -10",
            "362593ef" to "M-8 -7 Q-2 -10 9 -7 L4 8 Q-6 5 -8 -7",
            "44144a8a" to "M-7 6 L6 18 1 16 Z")
        bake("rearArm",
            "9e513d d98259 f4ad7b ffca9c c97852" to "M-10 14 Q-13 29 -9 41 L-7 54 Q-6 62 1 61 Q9 60 8 50 L10 38 Q14 25 9 14 Z",
            "b96b50" to "M-9 25 Q-10 43 -4 49 L-6 36 M-5 54 Q0 57 5 52 Q2 60 -5 54",
            "104c99 1173cb 268ee0 125aaf 082951" to "M-12 19 C-11 7 -13 -10 -4 -14 Q12 -16 14 21 Q0 25 -12 19",
            "70c3fa" to "M-6 -13 Q5 -18 10 0 Q4 -13 -6 -13 M-12 17 Q2 22 14 18 L14 20 Q1 24 -12 19",
            "174d91" to "M-11 8 Q-8 1 -6 -4 L-7 13 Z")
        bake("side",
            skin to "M-4 -51 L13 -49 11 -36 19 -28 -14 -27 Z",
            jersey to "M-6 -39 Q-30 -31 -22 -4 L-18 28 -23 50 Q-4 45 21 52 L17 26 Q18 11 26 -6 Q30 -22 12 -34 Z",
            "063f91" to "M-19 -22 Q-9 0 19 4 L8 10 -13 9 -6 28 -17 24 M-17 33 L12 43 -12 39 9 47 -20 44",
            "76caff" to "M-8 -36 Q10 -36 21 -21 L7 -29 Z",
            "ffffff" to "M18 -12 L24 -15 19 -9 14 -8 Z")
        bake("head",
            skin to "M-14 -26 Q-2 -39 13 -29 L16 -19 20 -12 17 -10 16 -3 Q16 2 10 2 L3 1 -3 10 -13 6 Z",
            "bb684b" to "M-7 -11 L2 -4 13 1 4 0 -4 9",
            "131b30 27395a 14223c" to "M-12 -3 Q-21 -15 -17 -27 L-20 -27 Q-15 -37 -6 -36 Q3 -43 14 -36 L19 -33 13 -28 5 -27 4 -16 0 -18 -4 -10 -6 -4 Z",
            "48729b" to "M-16 -27 Q-7 -40 10 -36 L-3 -33 4 -33 -11 -29",
            "e79a6e" to "M0 -16 Q-7 -21 -4 -12 L0 -9 Z",
            "633629" to "M11 -19 L16 -18 12 -17 Z")
        bake("rearHead",skin to "M-17 -17 L-14 -6 -9 -5 -8 4 8 4 9 -5 14 -6 17 -17 Z",
            "101929 273d5d 12192e" to "M-13 -9 Q-22 -35 -8 -34 L-12 -37 Q-2 -42 6 -37 Q23 -37 13 -10 L8 -4 -8 -4 Z",
            "0b1326" to "M-15 -21 Q-8 -10 12 -18 L9 -6 -8 -6 Z",
            "486687" to "M-15 -23 Q-14 -39 4 -36 L-7 -33 4 -34 -8 -29 Z M-6 -29 L10 -34 3 -30 13 -30 5 -27 Z")
        bake("arm",skin to "M-10 10 Q-14 26 -9 38 L-7 54 Q-6 62 1 61 Q8 61 8 51 L10 38 Q13 28 9 11 Z",
            "bd684d" to "M-10 24 Q-9 38 -5 46 L-6 32",
            jersey to "M-13 21 C-16 5 -15 -13 -3 -14 Q13 -16 14 20 Q1 25 -13 21",
            "61b8f3" to "M-12 2 Q-12 -12 0 -13 Q-10 -9 -12 2 M-13 18 Q0 21 14 17 L14 19 Q1 23 -13 20",
            "15447f" to "M-11 11 Q-8 1 -4 -5 L-6 11 Z")
        bake("wrist",skin to "M-7 -1 C-6 -10 5 -11 7 -3 Q11 6 6 24 L4 40 8 48 Q9 58 3 60 L-4 59 Q-9 56 -7 47 L-4 39 -9 14 Z",
            "ad6043" to "M-8 6 L-2 24 -4 35 M-4 47 Q1 43 6 50 L2 48 -2 51 M-5 54 L2 56 -5 56",
            "ffcea6" to "M7 4 L7 13 4 24",
            "152c46" to "M-5 36 L5 36 5 41 -5 41 Z")
        bake("gripHand",
            "94533d e29869 f8c095 b9674c" to "M-7 -3 Q-6 -8 1 -7 Q8 -7 8 -1 L7 4 Q6 7 4 5 Q2 8 0 6 Q-3 8 -4 4 L-6 3 Z",
            "a15945" to "M-3 1 L-2 6 -4 4 M1 0 L2 6 0 6 M5 0 L5 5 4 5",
            "ffe0b3" to "M-4 -4 Q1 -7 6 -3 L1 -4 Z")
        bake("forearmBack", "a5573d ce7954 f5ab7b" to "M-7 -2 Q-1 -11 7 -3 Q10 5 5 23 L4 43 -4 43 -9 12 Z",
            "b6674b" to "M-7 4 L-2 21 -4 37 Z")
        bake("hip",navy to "M-24 -14 Q0 -17 24 -14 L27 6 Q23 19 0 14 Q-23 19 -27 6 Z",
            "0c1d36" to "M-23 -12 L23 -12 24 -7 -24 -7 Z",
            "537294" to "M-21 -5 L-4 -2 0 9 -2 -1 22 -5 0 1 Z")
        bake("thigh",skin to "M-13 21 L14 20 Q20 43 10 59 L9 68 Q0 75 -9 68 L-11 51 Z",
            "b86348" to "M-12 42 L-4 55 -7 64 -11 55 Z",
            navy to "M-14 -4 Q-5 -17 12 -7 Q21 5 16 41 L-14 44 Q-19 20 -14 -4",
            "6b92bb" to "M-13 1 L-12 38 -10 35 Z",
            "101f35" to "M-15 40 L16 37 16 41 -14 44")
        bake("calf",skin to "M-9 0 Q0 -12 9 -1 L9 14 Q12 25 8 35 L5 66 -5 66 Q-4 46 -11 31 Q-15 19 -9 0",
            "b16449" to "M-10 11 Q-8 32 0 34 L-4 52 -11 30 Z",
            "e3f0ff afcde7 ffffff" to "M-6 51 L6 51 6 70 -6 70 Z",
            "2264ae" to "M-6 54 L6 54 6 56 -6 56 Z")
        bake("shoe","0c3e93 2083e7 1453ac" to "M-10 9 L-9 -4 -2 -2 6 -6 19 3 30 6 32 11 19 14 -9 13 Z",
            "f6fcff" to "M-11 8 L13 11 32 7 Q36 14 17 15 L-10 14 Z M-4 6 L11 0 5 6 Z",
            "82dfff" to "M-8 -3 L-1 1 -8 1 Z")
        bake("heel","163379 237bd6 153976" to "M-10 10 L-9 -5 Q0 -1 9 -5 L10 10 Z",
            "e6f6ff" to "M-11 7 Q0 10 11 7 L10 14 Q0 16 -10 14 Z M-2 -2 L2 -2 2 4 -2 4 Z",
            "083164" to "M-10 13 L10 13 9 15 -9 15 Z")
        bake("sole","eaf5ff" to "M-9 -3 Q0 -12 9 -3 Q7 6 11 18 Q10 33 -1 32 Q-12 31 -11 19 Z",
            "0a1f41 1e548e 102547" to "M-7 -2 Q0 -8 7 -2 L6 8 9 19 Q8 31 -3 29 Q-10 26 -9 18 Z",
            "508bcc" to "M-7 1 L7 1 7 3 -7 3 M-7 14 L8 12 8 14 -7 16 M-8 21 L8 18 8 20 -8 23",
            "67def7" to "M-5 25 L3 23 2 27 -4 27 Z")
    }
    private val shade=LightingColorFilter(0xff9cadca.toInt(),0)
    private val normalPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val farPaint = Paint(normalPaint).apply { colorFilter = shade }

    private fun Canvas.part(sprite:Sprite,x:Float,y:Float,a:Float=0f,w:Float=1f,h:Float=1f,far:Boolean=false){
        save()
        translate(x,y)
        if (a != 0f) rotate(a)
        scale(w*.5f,h*.5f)
        drawBitmap(sprite.pixels,sprite.dx,sprite.dy,if(far) farPaint else normalPaint)
        restore()
    }
    protected fun Canvas.rule(x:Float,y:Float,u:Float,v:Float,color:Int,size:Float=1f){
        ink.color=color;ink.strokeWidth=size;drawLine(x,y,u,v,ink)
    }
    protected fun Canvas.txt(s:String,x:Float,y:Float,sz:Float,color:Int=white,strong:Boolean=false){
        ink.color=color;ink.typeface=if(strong)bold else face;ink.textSize=sz
        drawText(s,x,y,ink)
    }
    protected fun Canvas.metric(label:String,x:Float,y:Float,s:String,accent:Int=blue){
        txt(label,x,y,17f,accent,true);txt(s,x,y+30,28f,if(s=="—")dim else white,true)
    }
    // One sagittal ankle trajectory drives both cameras. Stance moves with the belt.
    private val reach=floatArrayOf(23f,6f,-11f,-28f,-45f,-60f,-70f,-61f,-32f,6f,34f,36f)
    private val lift=floatArrayOf(0f,0f,0f,0f,2f,21f,49f,68f,61f,38f,18f,6f)
    private val pitch=floatArrayOf(-6f,0f,0f,9f,33f,58f,76f,78f,61f,39f,15f,-3f)
    private val tau=6.2831853f
    protected val cyan=0xff53edff.toInt()
    private val halo=RadialGradient(0f,0f,1f,intArrayOf(0xffefffff.toInt(),0xb543edff.toInt(),0x0035abff),floatArrayOf(0f,.25f,1f),Shader.TileMode.CLAMP)
    private val warning=RadialGradient(0f,0f,1f,0xffffbc46.toInt(),0x00ff9216,Shader.TileMode.CLAMP)
    private fun Canvas.light(x:Float,y:Float,rx:Float,ry:Float,amber:Boolean=false) {
        save();translate(x,y);scale(rx,ry)
        ink.shader=if(amber)warning else halo
        ink.alpha=(171+32*sin(seconds*4f)).toInt()
        drawCircle(0f,0f,1f,ink)
        ink.shader=null;ink.alpha=255;restore()
    }
    protected enum class Focus { HIPS, LEAN, FEET, ANGLE, RHYTHM, FRAMING }
    protected var focus=Focus.FRAMING
    private var ground=0f
    private var sway=0f
    private var roll=0f
    private fun curve(track:FloatArray,t:Float):Float{
        val x=t*track.size
        val i=x.toInt()
        val u=x-i
        fun at(j:Int)=track[(i+j+track.size)%track.size]
        val a=at(-1);val b=at(0);val c=at(1);val d=at(2)
        return b+.5f*u*(c-a+u*(2*a-5*b+4*c-d+u*(3*(b-c)+d-a)))
    }
    private fun rad(a:Float)=a*.017453293f
    private fun Canvas.leg(t:Float,back:Boolean,left:Boolean){
        val s=if(left)-1f else 1f
        val joint = if (left) run.left else run.right
        val foot = if (runningPose) joint.shoe else if (left) leftFoot else rightFoot
        val dx: Float
        val h: Float
        val toe: Float
        val soleHeight: Float
        if (useStridePose) {
            dx = foot.x
            h = foot.clearance
            toe = foot.angle
            soleHeight = foot.sole
        } else {
            val air = curve(lift,t).coerceAtLeast(0f)
            val swing = (air/54f).coerceIn(0f,1f)
            val travel = (s*ankleTravel-cos(tau*t+.48f)).coerceIn(-.8f,.8f)
            dx = (curve(reach,t)+swing*travel*17f)*strideScale
            h = air*strideScale*.93f*(1f+.18f*(-s*ankleHeight-.45f))
            toe = curve(pitch,t)*strideScale
            val toeRad = rad(toe)
            soleHeight = 15*cos(toeRad)+max(-9*sin(toeRad),29*sin(toeRad))
        }
        val dy=if (runningPose) joint.ankleY else ground-h-soleHeight
        val turn = if (runningPose) run.yaw else hipTurn
        val x: Float
        val y: Float
        val kx: Float
        val ky: Float
        if (runningPose) {
            x = if (back) s*(13.5f-1.3f*turn*turn)-2.4f*turn else joint.hipX
            y = if (back) x*sin(rad(roll)) - s*1.3f*turn else joint.hipY
            kx = if (back) x*.45f+s*(4.9f+h*.052f)-sway*.5f-1.1f*kneeTravel else joint.kneeX
            ky = joint.kneeY + if (back) y*.48f else 0f
        } else {
            val len=hypot(dx,dy)
            val bend=sqrt(max(0f,68f*68f-len*len*.25f))/len
            val kneeX=dx*.5f+dy*bend+5f*(s*kneeTravel-cos(tau*t+.58f))
            val kneeY=dy*.5f-dx*bend
            x=if(back)s*(13f-1.1f*hipTurn*hipTurn)-1.6f*hipTurn else s*3.4f*hipTurn
            y=if(back)x*sin(rad(roll))-s*1.2f*hipTurn else s*.65f*roll
            kx=if(back)s*(10.5f+min(4f,h*.07f))-sway*.6f-1.6f*kneeTravel else kneeX
            ky=if(back)kneeY+y*.4f else kneeY
        }
        val fx=if(back)s*(9f+min(6f,h*.11f))-sway else dx
        val fy=if(back && !useStridePose)ground-h-15f else dy
        val far=left && !back
        if(showContact && back && t<.21f){
            val strength=1f-t/.21f
            rule(fx-10f,ground+1,fx+10f,ground+1,Color.argb((230*strength).toInt(),65,238,210),2.3f)
        }
        if(h<9f){
            val weight=1f-h/9
            val center = if (back) 0f else if (useStridePose) foot.pressure else 8f
            save();translate(fx+center,ground)
            scale(if(back)18f else if(useStridePose && abs(toe)>10f)16f else 32f,4f);ink.shader=floor;ink.alpha=(220*weight).toInt()
            drawCircle(0f,0f,1f,ink);ink.shader=null;ink.alpha=255;restore()
        }
        val thighAngle=-atan2(kx-x,ky-y)*57.29578f
        val calfAngle=-atan2(fx-kx,fy-ky)*57.29578f
        if(back)part(thighSprite,x,y,thighAngle,.91f-.08f*s*turn,hypot(kx-x,ky-y)/66f)
        part(calfSprite,kx,ky,calfAngle,if(back).89f else 1f,hypot(fx-kx,fy-ky)/65f,far)
        if(back){
            val reveal=((toe-8)/60f).coerceIn(0f,1f)
            part(heelSprite,fx,fy,0f,.91f,1f-.48f*reveal)
            if(reveal>.13f)part(soleSprite,fx,fy+6f-10f*reveal,s*7f,.91f,reveal*.91f)
        } else {
            part(thighSprite,x,y,thighAngle,1f,hypot(kx-x,ky-y)/66f,far)
            part(shoeSprite,fx,fy,toe,far=far)
        }
        if(focus==Focus.FEET)light(fx,fy+6f,if(back)19f else 28f,17f,true)
    }
    private val leftArm = RearArm()
    private val rightArm = RearArm()
    private val limbMatrix = Matrix()
    private val values = floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f)

    // Map the sprite axis directly to the projected bone. No per-limb clipping or angle conversion.
    private fun Canvas.bone(sprite:Sprite, side:Float, x:Float, y:Float, dx:Float, dy:Float,
                            width:Float, length:Float) {
        val lateral = .5f*width/sqrt(max(1f,dx*dx+dy*dy))
        val axial = .5f/length
        val m = values
        m[0] = side*dy*lateral
        m[1] = side*dx*axial
        m[3] = -dx*lateral
        m[4] = dy*axial
        m[2] = side*x + m[0]*sprite.dx + m[1]*sprite.dy
        m[5] = y + m[3]*sprite.dx + m[4]*sprite.dy
        limbMatrix.setValues(m)
        drawBitmap(sprite.pixels,limbMatrix,normalPaint)
    }

    private fun Canvas.runningArm(s: Float, top: Boolean) {
        val a = if (s < 0) leftArm else rightArm
        val k = grip(s < 0)
        val free = 1f-k
        if (!top) {
            a.solve(s*run.elbow*free, s*run.wrist*free, -s*run.shoulder*free)
            if (k > 0f) {
                val gx = 54f-s*sway
                val gy = ground-119f
                val ex = (a.x+a.dx)*free + 44f*k
                val ey = (a.y+a.dy)*free + 27f*k
                railMark(s*gx,gy,k)
                bone(wristSprite,s,ex,ey,a.foreX*free+(gx-ex)*k,
                    a.foreY*free+(gy-ey)*k+64f*k*free,.92f,55f)
                grippingHand(s*gx,gy,s,k)
                return
            }
            bone(wristSprite,s,a.x+a.dx,a.y+a.dy,a.foreX,a.foreY,.91f+.10f*a.depth,55f)
            return
        }
        part(bladeSprite,s*(17f-4f*a.blade),-17f-2f*a.blade,-s*12f*a.blade,s*(1f+.12f*a.blade))
        bone(rearArmSprite,s,a.x,a.y,a.dx*free+(44f-a.x)*k,a.dy*free+(27f-a.y)*k,.91f+.17f*a.depth,54f)
    }

    // The far end of a foreshortened forearm must not flatten the fingers.
    private fun Canvas.grippingHand(x:Float,y:Float,side:Float,k:Float) {
        val size = ((k-.65f)/.35f).coerceIn(0f,1f)
        if (size > 0f) part(gripHandSprite,x,y,0f,side*size,size)
    }

    private fun Canvas.railMark(x:Float,y:Float,k:Float) {
        rule(x-15f,y,x+15f,y,Color.argb((255*k).toInt(),86,101,119),7f)
    }

    // Front-to-back depth affects the cap, elbow width, forearm projection and occlusion.
    private fun Canvas.arm(back:Boolean,left:Boolean,top:Boolean=false){
        val s=if(left)-1f else 1f
        if (runningPose && back) {
            runningArm(s,top)
            return
        }
        // Shoulder extension opposes the leading leg. The wrist follows the elbow.
        val walk = if (useStridePose) walkMix else 0f
        val depth = if (runningPose) s*run.elbow else s*(armSwing + walk*.60f*(cos(tau*phase-.22f)-armSwing))
        val hand = if (runningPose) s*run.wrist else s*(handSwing + walk*.65f*(cos(tau*phase-.51f)-handSwing))
        val x=if(back)s*(30f+depth*2.1f) else -3f-2.7f*depth
        val y=-19f-1.7f*depth
        val k = grip(left)
        val free = 1f-k
        val jogAngle = -13f-39f*depth*strideScale
        val walkAngle = -7f-(18f + (beltTravel-116f)*.095f)*depth
        val a = if (back) s*(14f+5.7f*depth) else jogAngle+(walkAngle-jogAngle)*walk
        val elbow = 91f-9f*hand
        val flex = 31f-15f*hand
        val b = if (back) -s*(75f-35f*hand + walk*(-59f+27f*hand)) else a+elbow+(flex-elbow)*walk
        val h=if(back).9f-.18f*depth*depth-.15f*depth else .94f
        val ex=x+54*h*sin(rad(a));val ey=y+54*h*cos(rad(a))
        if (k > 0f) {
            val gx = if (back) 54f*s-sway else 55f
            val gy = ground-119f
            val u = ex*free + (if (back) s*44f else 10f)*k
            val v = ey*free + 27f*k
            if (!top) {
                railMark(gx,gy,k)
                val length = if (back) 55f*(.77f-.13f*hand*hand) else 55f*.84f
                val dx = length*sin(rad(b))*free + (gx-u)*k
                val dy = length*cos(rad(b))*free + (gy-v)*k
                part(armSprite,x,y,-atan2(u-x,v-y)*57.29578f,1f,hypot(u-x,v-y)/54f,left&&!back)
                if (left && !back) {
                    part(wristSprite,u,v,-atan2(dx,dy)*57.29578f,.94f,hypot(dx,dy)/55f,true)
                } else bone(wristSprite,1f,u,v,dx,dy,.94f,55f)
                if (back) grippingHand(gx,gy,s,k)
            } else if (depth > .01f) {
                save()
                val edge = 32f-11f*depth
                if(left) clipRect(-70f,-40f,-edge,65f) else clipRect(edge,-40f,70f,65f)
                bone(armSprite,1f,x,y,u-x,v-y,1f,54f)
                restore()
            }
            return
        }
        if(back){
            if(!top) {
                if (walk > .5f) part(wristSprite,ex,ey,-b,.91f,.77f-.13f*hand*hand)
                else part(forearmBackSprite,ex,ey,-b,1f+.08f*depth,.72f-.21f*hand)
            }
            // Only the trailing upper arm passes behind the runner toward the viewer.
            if(top && depth<.01f)return
            if(top){
                save()
                val edge=32f-11f*depth
                if(left)clipRect(-70f,-40f,-edge,65f) else clipRect(edge,-40f,70f,65f)
            }
            part(armSprite,x,y,-a,1f+.12f*depth,h)
            if(top)restore()
        }else{
            part(armSprite,x,y,-a,1f,h,left)
            part(wristSprite,ex,ey,-b,.96f,.84f,left)
        }
    }
    private fun Canvas.pelvis(back:Boolean){
        if(!back){
            part(hipSprite,0f,0f,roll,.81f)
            return
        }
        // A curved waistband and displaced center seam project the pelvis around its vertical axis.
        save();rotate(roll)
        val turn = if (runningPose) run.yaw else hipTurn
        val seam = -8f*turn
        if (runningPose) { translate(-1.7f*turn,0f); skew(-.085f*turn,0f) }
        scale(1f-.052f*turn*turn,1f)
        part(hipSprite,0f,0f)
        rule(-24f,-5f,seam,0f,0xff6386ab.toInt(),1.4f)
        rule(seam,0f,24f,-5f,0xff6386ab.toInt(),1.4f)
        rule(seam,0f,seam*.58f,13f,0xff16283f.toInt(),2f)
        rule(seam-4f,-6f,seam+4f,-6f,0xff9cb1d0.toInt(),1.6f)
        restore()
    }
    private fun Canvas.standingLeg(back: Boolean, left: Boolean) {
        val s = if (left) -1f else 1f
        val dy = ground - 15f
        val x = if (back) s * 13f else 0f
        val fx = if (back) s * 11f else if (left) -5f else 5f
        val kx: Float
        val ky: Float
        if (back) {
            kx = s * 11.5f
            ky = dy * .5f
        } else {
            val len = hypot(fx, dy).coerceAtLeast(1f)
            val bend = sqrt(max(0f, 68f * 68f - len * len * .25f)) / len
            kx = fx * .5f + dy * bend
            ky = dy * .5f - fx * bend
        }
        val far = left && !back
        val center = if (back) 0f else 8f
        save(); translate(fx + center, ground)
        scale(if (back) 18f else 32f, 4f); ink.shader = floor; ink.alpha = 220
        drawCircle(0f, 0f, 1f, ink); ink.shader = null; ink.alpha = 255; restore()
        val thighAngle = -atan2(kx - x, ky) * 57.29578f
        val calfAngle = -atan2(fx - kx, dy - ky) * 57.29578f
        if (back) part(thighSprite, x, 0f, thighAngle, .91f, hypot(kx - x, ky) / 66f)
        part(calfSprite, kx, ky, calfAngle, if (back) .89f else 1f, hypot(fx - kx, dy - ky) / 65f, far)
        if (back) {
            part(heelSprite, fx, dy, 0f, .91f, 1f)
        } else {
            part(thighSprite, x, 0f, thighAngle, 1f, hypot(kx - x, ky) / 66f, far)
            part(shoeSprite, fx, dy, 0f, far = far)
        }
    }

    private fun Canvas.standingArm(back: Boolean, left: Boolean) {
        val s = if (left) -1f else 1f
        if (back) {
            val x = s * 30f
            val y = -19f
            val a = s * 10f
            val ex = x + 54f * .90f * sin(rad(a))
            val ey = y + 54f * .90f * cos(rad(a))
            val b = s * 4f
            part(wristSprite, ex, ey, -b, .92f, .80f)
            part(armSprite, x, y, -a, 1f, .90f)
        } else {
            val x = if (left) -1f else -3f
            val y = -19f
            val a = if (left) -2f else -7f
            val ex = x + 54f * .94f * sin(rad(a))
            val ey = y + 54f * .94f * cos(rad(a))
            val b = a + 18f
            part(armSprite, x, y, -a, 1f, .94f, left)
            part(wristSprite, ex, ey, -b, .96f, .84f, left)
        }
    }

    protected fun Canvas.runner(x:Float,back:Boolean){
        if (standing) {
            val breath = sin(seconds * 1.8f)
            sway = 0f
            roll = 0f
            val hipY = 292f + 0.6f * breath
            ground = (462f - hipY) / 1.13f
            save(); translate(x, hipY); scale(1.13f, 1.13f)
            standingLeg(back, true)
            if (back) standingLeg(true, false)
            part(hipSprite, 0f, 0f, 0f, if (back) 1f else .81f)
            if (!back) standingLeg(false, false)
            save()
            if (!back) rotate(2f)
            translate(0f, -57f - 1.2f * breath)
            if (back) {
                standingArm(true, true); standingArm(true, false)
                part(backSprite, 0f, 0f)
                part(rearHeadSprite, 0f, -48f, 0f)
            } else {
                standingArm(false, true)
                part(sideSprite, 0f, 0f)
                part(headSprite, 6f, -48f, -2f)
                standingArm(false, false)
            }
            restore()
            restore()
            return
        }
        val other=(phase+.5f)%1f
        val walk = if (useStridePose) walkMix else 0f
        val transfer = if (!back) 0f else cos(tau*(phase-.136f-.11f*walk))*(1f-.4f*bracing)
        val amplitude = bounce.coerceIn(0f,12f)
        val hop = if (runningPose) 0f else if (useStridePose) {
            // Walk rises through single support. Jog compresses mid-stance and rises in flight.
            val jog = (amplitude*.82f+1f)*cos(2*tau*(phase-supportFraction*.5f))
            val step = (amplitude*.78f+1f)*cos(2*tau*(phase-.025f))
            2.5f + jog + (step-jog)*walk
        } else strideScale*(amplitude*.9f+1.5f)*cos(2*tau*(phase-.135f))
        sway=if(back)4.5f*transfer+1.2f*hipTurn else 0f
        roll=if(back)tilt.coerceIn(-7f,7f)*.76f-3.4f*transfer else 1.5f*hipTurn
        if (runningPose) {
            sway = if (back) run.shift else 0f
            roll = if (back) tilt.coerceIn(-7f,7f)*.75f - run.shift*.72f else 2f*run.yaw
        }
        val hipY=if (runningPose) 462f-run.ground*1.13f else 296f+hop
        ground=if (runningPose) run.ground else (462f-hipY)/1.13f
        save();translate(x,hipY);scale(1.13f,1.13f);translate(sway,0f)
        if(back && (if(runningPose) run.left.shoe.clearance > run.right.shoe.clearance else if(useStridePose) leftFoot.clearance > rightFoot.clearance else curve(lift,other)>curve(lift,phase))){
            leg(phase,true,false);leg(other,true,true)
        }else{
            leg(other,back,true)
            if(back)leg(phase,true,false)
        }
        pelvis(back)
        if(!back)leg(phase,false,false)
        save()
        if(back)rotate((-2.7f*transfer-roll*.33f)*(1f-bracing)) else rotate(lean*(1f-.60f*walk)*(1f-bracing))
        translate(0f,-57f)
        if(back){
            val turn=(if (runningPose) -run.shoulder else armSwing)*(1f-bracing)
            skew(.062f*turn,0f)
            arm(true,true);arm(true,false)
            part(backSprite,0f,0f,0f,1f-.035f*turn*turn,1f)
            if (runningPose) {
                arm(true,true,true)
                arm(true,false,true)
            } else arm(true,turn<0f,true)
            part(rearHeadSprite,2.5f*turn,-48f,2.6f*transfer)
        }else{
            arm(false,true)
            part(sideSprite,0f,0f)
            part(headSprite,6f,-48f,-3f)
            arm(false,false)
            if(focus==Focus.LEAN){
                light(0f,-21f,21f,21f)
                rule(0f,-21f,0f,57f,cyan,2f)
                light(0f,57f,16f,16f)
            }
        }
        restore()
        if(back && focus==Focus.HIPS){
            val dy=23f*sin(rad(tilt))
            val alert=hipAlert
            val col=if(alert)gold else cyan
            rule(-40f,0f,40f,0f,0x8899b8d8.toInt())
            light(0f,0f,42f,13f,alert)
            rule(-23f,-dy,23f,dy,col,2f)
            for(s in -1..1 step 2){
                light(23f*s,dy*s,16f,16f,alert)
                ink.color=col;drawCircle(23f*s,dy*s,4.1f,ink)
                ink.color=white;drawCircle(23f*s,dy*s,2f,ink)
            }
        }
        restore()
    }
    private val floor=RadialGradient(0f,0f,1f,0x99000000.toInt(),0x00000000,Shader.TileMode.CLAMP)
    protected fun Canvas.shadow(x:Float){
        save();translate(x,461f);scale(112f,11f)
        ink.shader=floor;ink.alpha=255;drawCircle(0f,0f,1f,ink);ink.shader=null;restore()
    }

    init { if (sprites.isEmpty()) art() }
    // Resolve once per view. Each frame reuses the same pixels and immutable bitmap paints.
    private val armSprite = sprites.getValue("arm")
    private val backSprite = sprites.getValue("back")
    private val bladeSprite = sprites.getValue("blade")
    private val calfSprite = sprites.getValue("calf")
    private val forearmBackSprite = sprites.getValue("forearmBack")
    private val gripHandSprite = sprites.getValue("gripHand")
    private val headSprite = sprites.getValue("head")
    private val heelSprite = sprites.getValue("heel")
    private val hipSprite = sprites.getValue("hip")
    private val rearArmSprite = sprites.getValue("rearArm")
    private val rearHeadSprite = sprites.getValue("rearHead")
    private val shoeSprite = sprites.getValue("shoe")
    private val sideSprite = sprites.getValue("side")
    private val soleSprite = sprites.getValue("sole")
    private val thighSprite = sprites.getValue("thigh")
    private val wristSprite = sprites.getValue("wrist")
}
