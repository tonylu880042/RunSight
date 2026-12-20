package com.runsight.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val BOUNCE_GAIN = 1.6f

data class Footprint(val left: Boolean, val offsetCm: Double?, val atMs: Long)

/** 背面：骨盆與落點。null = 目前量不到。warn 由呼叫端依教練邏輯決定。 */
data class BackView(
    /** 即時骨盆傾斜，+ = 右髖較低（從背後看）。畫面放大 3 倍。 */
    val pelvicTiltDeg: Double?,
    /** 左右兩側較大的下沉角，顯示在標註上。 */
    val pelvicDropDeg: Double?,
    val pelvisWarn: Boolean,
    val footprints: List<Footprint>,
)

/** 側面：步頻、彈跳、前傾、跑帶位置。 */
data class SideView(
    val cadenceSpm: Double?,
    val cadenceWarn: Boolean,
    val bounceCm: Double?,
    val bounceWarn: Boolean,
    /** + = 前傾。 */
    val leanDeg: Double?,
    val baselineLeanDeg: Double?,
    val leanWarn: Boolean,
    /** 與基準的前後差，+ = 往前。 */
    val beltDriftCm: Double?,
    val beltLimitCm: Double,
    val beltWarn: Boolean,
)

/**
 * 兩個由資料驅動的骨架：左半背面、右半側面。所有關節位置都從參數算出，
 * 側面人形以實際步頻跑步、以實際振幅彈跳。座標以「單位」設計（人形高約 340），再依畫布縮放。
 */
@Composable
fun RunnerSkeletons(back: BackView, side: SideView, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val words = Words(
        drop = stringResource(R.string.rs_pelvic_drop, back.pelvicDropDeg?.let { "%.1f°".format(it) } ?: "--"),
        lean = stringResource(R.string.rs_trunk_lean, side.leanDeg?.let { "%.0f°".format(it) } ?: "--"),
        bounce = stringResource(R.string.rs_bounce, side.bounceCm?.let { "%.1f cm".format(it) } ?: "--"),
        cadence = stringResource(R.string.rs_cadence, side.cadenceSpm?.let { "%.0f spm".format(it) } ?: "--"),
        footOk = stringResource(R.string.rs_foot_ok),
        footCross = stringResource(R.string.rs_foot_cross),
        footNone = stringResource(R.string.rs_foot_none),
        belt = stringResource(
            R.string.rs_belt,
            when {
                side.beltDriftCm == null -> "--"
                abs(side.beltDriftCm) <= side.beltLimitCm / 3 -> stringResource(R.string.rs_belt_center)
                side.beltDriftCm < 0 -> stringResource(R.string.rs_belt_back)
                else -> stringResource(R.string.rs_belt_forward)
            },
        ),
    )
    val stride = rememberStridePhase(side.cadenceSpm)
    val now = rememberFrameMs()
    val tilt by animateFloatAsState(((back.pelvicTiltDeg ?: 0.0) * 3).toFloat().coerceIn(-24f, 24f), label = "tilt")
    val lean by animateFloatAsState((side.leanDeg ?: 0.0).toFloat().coerceIn(-15f, 35f), label = "lean")
    val drift by animateFloatAsState((side.beltDriftCm ?: 0.0).toFloat(), label = "belt")
    val bounce by animateFloatAsState((side.bounceCm ?: 0.0).toFloat().coerceIn(0f, 16f), label = "vo")

    Canvas(modifier) {
        val u = min(size.height / 372f, size.width / 2 / 330f)
        val oy = (size.height - 372 * u) / 2
        fun p(x: Float, y: Float) = Offset(x, oy + y * u)

        // 中間分隔虛線
        drawLine(RsColors.Track, Offset(size.width / 2, oy + 20 * u), Offset(size.width / 2, oy + 350 * u), 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))

        val theta = stride.value * PI.toFloat() // 0..2π：一個跨步（左右各一步）
        val live = side.cadenceSpm != null
        // 彈跳放大 1.6 倍才看得出來；標註顯示實際公分數。
        val bob = if (live) bounce * BOUNCE_GAIN * cos(2 * theta) else 0f
        val text = Labels(measurer, words)

        drawBack(back, size.width * 0.25f, u, ::p, tilt, bob, now.value, side.cadenceSpm, text)
        drawSide(side, size.width * 0.75f, u, ::p, theta, bob, lean, drift, bounce, live, stride.value, text)
    }
}

// ---------------------------------------------------------------- 背面

private fun DrawScope.drawBack(
    v: BackView, cx: Float, u: Float, p: (Float, Float) -> Offset,
    tiltDeg: Float, bob: Float, now: Long, cadence: Double?, t: Labels,
) {
    val live = v.pelvicTiltDeg != null
    val c = if (live) RsColors.AccentBright else RsColors.Track
    val pelvisC = if (!live) RsColors.Track else if (v.pelvisWarn) RsColors.Warn else RsColors.AccentBright
    fun x(dx: Number) = cx + dx.toFloat() * u
    val hipY = 172 + bob * 0.5f
    val r = Math.toRadians(tiltDeg.toDouble())
    val hw = 30f
    val hl = Offset(x(-hw * cos(r).toFloat()), p(0f, hipY - hw * sin(r).toFloat()).y)
    val hr = Offset(x(hw * cos(r).toFloat()), p(0f, hipY + hw * sin(r).toFloat()).y)
    val hipMid = p(cx, hipY)

    // 最近一步是支撐腳，另一腳在步時內抬起又放下。
    val lastL = v.footprints.lastOrNull { it.left }
    val lastR = v.footprints.lastOrNull { !it.left }
    val latest = v.footprints.maxByOrNull { it.atMs }
    val stepMs = cadence?.let { 60_000 / it } ?: 330.0
    val swing = latest?.let { sin(PI * ((now - it.atMs) / stepMs).coerceIn(0.0, 1.0)).toFloat() * 22 } ?: 0f
    fun footX(f: Footprint?, left: Boolean): Float {
        val off = (f?.offsetCm ?: 6.0).toFloat().coerceIn(-12f, 20f)
        return x(if (left) -(6 + off * 2) else 6 + off * 2)
    }
    val fl = Offset(footX(lastL, true), p(0f, 322 - if (latest?.left == false) swing else 0f).y)
    val fr = Offset(footX(lastR, false), p(0f, 322 - if (latest?.left == true) swing else 0f).y)

    // 參考線：骨盆水平線、落點中線
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
    drawLine(RsColors.Track, p(x(-90), hipY), p(x(90), hipY), 1.5f, pathEffect = dash)
    drawLine(RsColors.Track, p(cx, 252f), p(cx, 338f), 1.5f, pathEffect = dash)

    // 軀幹、頭、手
    val neck = p(cx, 54 + bob * 0.5f)
    val sl = p(x(-40), 66 + bob * 0.5f)
    val sr = p(x(40), 66 + bob * 0.5f)
    bone(sl, sr, c, u * 4)
    bone(neck, hipMid, c, u * 5)
    bone(sl, p(x(-50), 116 + bob * 0.5f), c, u * 3.5f); bone(p(x(-50), 116 + bob * 0.5f), p(x(-44), 156 + bob * 0.5f), c, u * 3.5f)
    bone(sr, p(x(50), 116 + bob * 0.5f), c, u * 3.5f); bone(p(x(50), 116 + bob * 0.5f), p(x(44), 156 + bob * 0.5f), c, u * 3.5f)
    head(p(cx, 30 + bob * 0.5f), 18 * u, c)

    // 腿：髖 → 膝 → 腳
    val kl = Offset((hl.x + fl.x) / 2 - 3 * u, (hl.y + fl.y) / 2)
    val kr = Offset((hr.x + fr.x) / 2 + 3 * u, (hr.y + fr.y) / 2)
    bone(hl, kl, c, u * 4.5f); bone(kl, fl, c, u * 4.5f)
    bone(hr, kr, c, u * 4.5f); bone(kr, fr, c, u * 4.5f)

    // 骨盆：最粗的一條，出問題時變琥珀
    bone(hl, hr, pelvisC, u * 9)
    listOf(sl, sr, kl, kr).forEach { joint(it, 5 * u, c) }
    joint(hl, 7 * u, pelvisC); joint(hr, 7 * u, pelvisC)

    // 落點波紋：1.2 秒內擴散淡出。單步的橫向量測有 ±10 cm 雜訊，最近 4 步有 3 步跨過中線才判定交叉步、變紅。
    val offsets = v.footprints.filter { now - it.atMs < 3000 }.takeLast(4).mapNotNull { it.offsetCm }
    val footLive = live && offsets.size >= 3
    val cross = footLive && offsets.count { it < 0 } >= 3
    for (f in v.footprints) {
        val age = (now - f.atMs) / 1200f
        if (age !in 0f..1f) continue
        val fx = footX(f, f.left)
        val col = if (cross) RsColors.Danger else RsColors.Good
        drawCircle(col.copy(alpha = (1 - age) * 0.8f), (8 + age * 26) * u, Offset(fx, p(0f, 324f).y), style = Stroke(2 * u))
    }
    joint(fl, 6 * u, if (cross) RsColors.Danger else c, filled = true)
    joint(fr, 6 * u, if (cross) RsColors.Danger else c, filled = true)

    // 標註
    t.callout(this, hl, Offset(x(-96), p(0f, hipY - 28).y), alignEnd = true,
        "Pelvic drop", t.words.drop, if (live) pelvisC else RsColors.TextDim)
    val footC = if (!footLive) RsColors.TextDim else if (cross) RsColors.Danger else RsColors.Good
    t.callout(this, Offset(max(fl.x, fr.x) + 8 * u, fr.y), Offset(x(64), p(0f, 284f).y), alignEnd = false,
        "Foot placement", if (!footLive) t.words.footNone else if (cross) t.words.footCross else t.words.footOk, footC)
}

// ---------------------------------------------------------------- 側面

private fun DrawScope.drawSide(
    v: SideView, cx0: Float, u: Float, p: (Float, Float) -> Offset,
    theta: Float, bob: Float, leanDeg: Float, driftCm: Float, bounceCm: Float, live: Boolean, stride: Float, t: Labels,
) {
    val c = if (live) RsColors.AccentBright else RsColors.Track
    val far = c.copy(alpha = 0.4f)
    val beltHalf = 130f
    val k = beltHalf / (v.beltLimitCm.toFloat() * 1.6f)
    val cx = cx0 + (driftCm * k).coerceIn(-beltHalf, beltHalf) * u
    fun x(dx: Number) = cx + dx.toFloat() * u
    val ground = 324f
    val hipY = 170 + bob
    val hip = p(cx, hipY)

    // 跑步週期：大腿擺 ±28°，膝蓋在擺盪期彎到約 95°（腳跟後踢），支撐期微彎。
    fun leg(a: Float): Pair<Offset, Offset> {
        val thigh = 28 * sin(a)
        val ca = cos(a)
        val flex = 20 + 75 * max(0f, ca).pow(1.5f) + 12 * max(0f, -ca)
        val tr = Math.toRadians(thigh.toDouble()); val sr = Math.toRadians((thigh - flex).toDouble())
        val knee = Offset(hip.x + 80 * u * sin(tr).toFloat(), hip.y + 80 * u * cos(tr).toFloat())
        val foot = Offset(knee.x + 80 * u * sin(sr).toFloat(), min(knee.y + 80 * u * cos(sr).toFloat(), p(0f, ground).y))
        return knee to foot
    }
    val lr = Math.toRadians(leanDeg.toDouble())
    val shoulder = Offset(hip.x + 100 * u * sin(lr).toFloat(), hip.y - 100 * u * cos(lr).toFloat())
    val headC = Offset(shoulder.x + 28 * u * sin(lr).toFloat(), shoulder.y - 28 * u * cos(lr).toFloat())
    fun arm(a: Float): Pair<Offset, Offset> {
        val up = Math.toRadians((-38 * sin(a)).toDouble()); val fore = up + Math.toRadians(80.0)
        val elbow = Offset(shoulder.x + 46 * u * sin(up).toFloat(), shoulder.y + 46 * u * cos(up).toFloat())
        return elbow to Offset(elbow.x + 42 * u * sin(fore).toFloat(), elbow.y + 42 * u * cos(fore).toFloat())
    }
    val (kA, fA) = leg(theta); val (kB, fB) = leg(theta + PI.toFloat())
    val (eA, wA) = arm(theta + PI.toFloat()); val (eB, wB) = arm(theta)

    // 跑帶：中線 = 基準位置，紅線 = 容許範圍，點 = 目前位置
    val beltY = p(0f, ground + 14).y
    drawRoundRect(RsColors.Track, Offset(cx0 - beltHalf * u, beltY - 5 * u), Size(2 * beltHalf * u, 10 * u), CornerRadius(5 * u))
    val lim = v.beltLimitCm.toFloat() * k * u
    for (dx in listOf(-lim, lim)) drawLine(RsColors.Danger, Offset(cx0 + dx, beltY - 10 * u), Offset(cx0 + dx, beltY + 10 * u), 2 * u)
    drawLine(RsColors.TextDim, Offset(cx0, beltY - 7 * u), Offset(cx0, beltY + 7 * u), 1.5f * u)
    val beltC = if (v.beltDriftCm == null) RsColors.Track else if (v.beltWarn) RsColors.Warn else RsColors.Good
    if (v.beltDriftCm != null) drawCircle(beltC, 6 * u, Offset(cx, beltY))

    // 遠側肢體先畫、淡色
    bone(hip, kB, far, u * 4); bone(kB, fB, far, u * 4)
    bone(shoulder, eB, far, u * 3); bone(eB, wB, far, u * 3)

    // 個人基準前傾（虛線）
    v.baselineLeanDeg?.let { b ->
        val br = Math.toRadians(b)
        drawLine(RsColors.TextDim, hip, Offset(hip.x + 112 * u * sin(br).toFloat(), hip.y - 112 * u * cos(br).toFloat()), 1.5f * u,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
    }
    val torsoC = if (!live) RsColors.Track else if (v.leanWarn) RsColors.Warn else c
    bone(hip, shoulder, torsoC, u * 6)
    head(headC, 17 * u, c)
    bone(hip, kA, c, u * 5); bone(kA, fA, c, u * 5)
    bone(shoulder, eA, c, u * 3.5f); bone(eA, wA, c, u * 3.5f)
    joint(shoulder, 6 * u, torsoC); joint(hip, 7 * u, c)
    listOf(kA, eA).forEach { joint(it, 5 * u, c) }
    joint(fA, 5 * u, c, filled = true)

    // 彈跳括號：以基準髖高為中心、上下各一個振幅
    val bc = if (!live) RsColors.Track else if (v.bounceWarn) RsColors.Warn else RsColors.AccentBright
    val bx = x(-70)
    val amp = max(bounceCm, 1f) * BOUNCE_GAIN
    val top = p(0f, 170 - amp).y; val bot = p(0f, 170 + amp).y
    drawLine(bc, Offset(bx, top), Offset(bx, bot), 2.5f * u)
    drawLine(bc, Offset(bx - 6 * u, top), Offset(bx + 6 * u, top), 2.5f * u)
    drawLine(bc, Offset(bx - 6 * u, bot), Offset(bx + 6 * u, bot), 2.5f * u)

    // 標註
    val leanC = if (!live) RsColors.TextDim else if (v.leanWarn) RsColors.Warn else RsColors.AccentBright
    t.callout(this, shoulder, Offset(x(78), p(0f, 40f).y), alignEnd = false,
        "Trunk lean", t.words.lean, leanC)
    t.callout(this, Offset(bx - 8 * u, (top + bot) / 2), Offset(bx - 20 * u, (top + bot) / 2 - 18 * u), alignEnd = true,
        "Bounce", t.words.bounce, if (live) bc else RsColors.TextDim)
    val cadC = if (!live) RsColors.TextDim else if (v.cadenceWarn) RsColors.Warn else RsColors.Good
    t.callout(this, p(cx0 + 46 * u, ground - 8), Offset(cx0 + 84 * u, p(0f, 262f).y), alignEnd = false,
        "Cadence", t.words.cadence, cadC)
    // 節拍點：每一步閃一下
    if (live) drawCircle(cadC.copy(alpha = 1 - (stride % 1f)), 4 * u, Offset(cx0 + 78 * u, p(0f, 268f).y))
    t.centered(this, Offset(cx0, beltY + 14 * u), t.words.belt, if (v.beltDriftCm == null) RsColors.TextDim else beltC)
}

// ---------------------------------------------------------------- 繪圖小工具

/** 帶光暈的骨頭：寬的半透明底 + 實線。 */
private fun DrawScope.bone(a: Offset, b: Offset, c: Color, w: Float) {
    drawLine(c.copy(alpha = c.alpha * 0.18f), a, b, w * 2.8f, StrokeCap.Round)
    drawLine(c, a, b, w, StrokeCap.Round)
}

/** 空心關節（Stitch 稿的樣式）。 */
private fun DrawScope.joint(at: Offset, r: Float, c: Color, filled: Boolean = false) {
    drawCircle(if (filled) c else RsColors.Panel, r, at)
    drawCircle(c, r, at, style = Stroke(r * 0.45f))
}

private fun DrawScope.head(at: Offset, r: Float, c: Color) {
    drawCircle(c.copy(alpha = c.alpha * 0.18f), r + 4, at, style = Stroke(r * 0.5f))
    drawCircle(RsColors.Panel, r, at)
    drawCircle(c, r, at, style = Stroke(r * 0.2f))
}

/** 標註：英文大寫小標 + 中文數值，細引線連到身體部位。 */
/** 依語系解析好的標註文字（values / values-zh-rTW）。 */
private class Words(
    val drop: String, val lean: String, val bounce: String, val cadence: String,
    val footOk: String, val footCross: String, val footNone: String, val belt: String,
)

private class Labels(private val m: TextMeasurer, val words: Words) {
    private val small = TextStyle(fontFamily = RsFonts.Labels, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
    private val big = TextStyle(fontFamily = RsFonts.Labels, fontSize = 16.sp, fontWeight = FontWeight.Bold)

    fun callout(s: DrawScope, anchor: Offset, at: Offset, alignEnd: Boolean, label: String, value: String, c: Color) {
        val l = m.measure(label.uppercase(), small.copy(color = c))
        val v = m.measure(value, big.copy(color = RsColors.Text))
        val w = max(l.size.width, v.size.width).toFloat()
        val left = if (alignEnd) at.x - w else at.x
        val lineEnd = Offset(if (alignEnd) at.x + 4 else at.x - 4, at.y + l.size.height)
        s.drawLine(c.copy(alpha = 0.7f), anchor, lineEnd, 1.5f)
        s.drawText(l, topLeft = Offset(if (alignEnd) at.x - l.size.width else left, at.y))
        s.drawText(v, topLeft = Offset(if (alignEnd) at.x - v.size.width else left, at.y + l.size.height))
    }

    fun centered(s: DrawScope, at: Offset, text: String, c: Color) {
        val l = m.measure(text, small.copy(color = c))
        s.drawText(l, topLeft = Offset(at.x - l.size.width / 2, at.y))
    }
}

// ---------------------------------------------------------------- 時鐘

/** 跨步相位 0→2（一步 = 1）。在 Canvas 內讀取，只觸發重繪不觸發重組。沒有步頻時停住。 */
@Composable
private fun rememberStridePhase(spm: Double?): State<Float> {
    val phase = remember { mutableFloatStateOf(0.5f) }
    val rate by rememberUpdatedState(spm)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameMillis { t ->
            val r = rate
            if (last != 0L && r != null && r > 0) phase.floatValue = (phase.floatValue + (t - last) * r.toFloat() / 60_000f) % 2f
            last = t
        }
    }
    return phase
}

/** 每幀更新的牆鐘時間（與 Footprint.atMs 同基準）。 */
@Composable
internal fun rememberFrameMs(): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) withFrameMillis { now.longValue = System.currentTimeMillis() } }
    return now
}
