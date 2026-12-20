package com.runsight.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

enum class Tone { NEUTRAL, WARN, GOOD }

data class Preset(val label: String, val value: String)

@Composable
fun RsPanel(modifier: Modifier = Modifier, color: Color = RsColors.Panel, content: @Composable ColumnScope.() -> Unit) =
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(color)
            .border(1.dp, RsColors.Border, RoundedCornerShape(14.dp)).padding(12.dp),
        content = content,
    )

// ---------------------------------------------------------------- 頂列

@Composable
fun TopBar(status: String, statusColor: Color, chip: String, chipColor: Color, clock: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)).background(RsColors.Panel).clickable(onClick = withClick(onClose)), Alignment.Center) {
            Text("✕", color = RsColors.TextDim, fontSize = 18.sp)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
            Spacer(Modifier.size(6.dp))
            RsLabel(status, color = RsColors.Text, size = 11.sp)
        }
        RsLabel(chip, color = chipColor)
        Spacer(Modifier.size(12.dp))
        RsLabel(clock, color = RsColors.Text)
    }
}

// ---------------------------------------------------------------- 左右兩欄

/** 速度／坡度欄：目前值、建議目標膠囊、預設檔位、＋／－。 */
@Composable
fun PresetColumn(
    title: String,
    value: String,
    unit: String,
    presets: List<Preset>,
    selected: Int?,
    target: String?,
    targetTone: Tone,
    enabled: Boolean,
    onPreset: (Int) -> Unit,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) = RsPanel(modifier) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        RsLabel(title)
        RsValue(value, unit, 34.sp)
    }
    TargetCapsule(target, targetTone)
    Spacer(Modifier.size(6.dp))
    presets.forEachIndexed { i, p ->
        val sel = i == selected
        Box(
            Modifier.fillMaxWidth().weight(1f).padding(vertical = 3.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (sel) RsColors.Accent else RsColors.PanelHi)
                .border(1.dp, if (sel) RsColors.Accent else RsColors.Border, RoundedCornerShape(8.dp))
                .clickable(enabled, onClick = withClick { onPreset(i) }),
            Alignment.Center,
        ) {
            // 欄內寬 126dp；18sp 最長的 "RECOVER 6" 約 110dp，再大會換行。
            Text(
                "${p.label} ${p.value}".uppercase(), color = if (sel) RsColors.Text else RsColors.Text.copy(alpha = 0.85f),
                fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, fontFamily = RsFonts.Labels, maxLines = 1,
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StepButton("−", enabled, onMinus, Modifier.weight(1f))
        StepButton("+", enabled, onPlus, Modifier.weight(1f))
    }
}

@Composable
private fun TargetCapsule(text: String?, tone: Tone) {
    Box(Modifier.fillMaxWidth().height(24.dp), Alignment.Center) {
        if (text == null) return@Box
        val good = tone == Tone.GOOD
        val (bg, fg) = if (good) RsColors.GoodBg to RsColors.Good else RsColors.WarnBg to RsColors.Warn
        val label = if (good) "✓ $text" else androidx.compose.ui.res.stringResource(R.string.rs_target_prefix, text)
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(bg).border(1.dp, fg.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp)) {
            Text(label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = RsFonts.Labels)
        }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) =
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(8.dp)).background(RsColors.PanelHi)
            .border(1.dp, RsColors.Border, RoundedCornerShape(8.dp)).clickable(enabled, onClick = withClick(onClick)),
        Alignment.Center,
    ) { Text(text, color = if (enabled) RsColors.Text else RsColors.TextDim, fontSize = 30.sp, fontWeight = FontWeight.Bold) }

// ---------------------------------------------------------------- 中央教練區

/** 取代 HIIT 的 ±30s 列：暖身／基準期顯示進度。 */
@Composable
fun PhaseBar(text: String, progress: Float, modifier: Modifier = Modifier) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), label = "phase")
    Box(modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(RsColors.PanelHi)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(RsColors.Accent))
        RsLabel(text, Modifier.align(Alignment.Center), color = RsColors.Text, size = 11.sp)
    }
}

/** 建議目標膠囊：語音提示文字 + 右側目標。 */
@Composable
fun AdviceCapsule(text: String, trailing: String?, tone: Tone, modifier: Modifier = Modifier) {
    val (bg, fg) = when (tone) {
        Tone.WARN -> RsColors.WarnBg to RsColors.Warn
        Tone.GOOD -> RsColors.GoodBg to RsColors.Good
        Tone.NEUTRAL -> RsColors.PanelHi to RsColors.Text
    }
    Row(
        modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp)).background(bg)
            .border(1.dp, fg.copy(alpha = 0.35f), RoundedCornerShape(10.dp)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (tone == Tone.WARN) Text("⚠  ", color = fg, fontSize = 16.sp)
        Text(text, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, fontFamily = RsFonts.Labels)
        if (trailing != null) Text("  $trailing", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

/** 藥丸標籤：階段、疲勞偏離。 */
@Composable
fun RsChip(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val fg = when (tone) {
        Tone.WARN -> RsColors.Warn
        Tone.GOOD -> RsColors.Good
        Tone.NEUTRAL -> RsColors.TextDim
    }
    Row(
        modifier.clip(RoundedCornerShape(50)).background(fg.copy(alpha = 0.12f))
            .border(1.dp, fg.copy(alpha = 0.6f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        Spacer(Modifier.size(6.dp))
        RsLabel(text, color = fg, size = 11.sp)
    }
}

// ---------------------------------------------------------------- 底部

@Composable
fun StatTile(label: String, value: String, unit: String, modifier: Modifier = Modifier) = RsPanel(modifier.fillMaxHeight()) {
    RsLabel(label)
    Spacer(Modifier.weight(1f))
    RsValue(value, unit, 28.sp)
}

enum class ActionStyle { PRIMARY, DANGER, NEUTRAL }

/** 按鍵音，由 App 提供。不用 View.playSoundEffect：機台系統的觸控音常被關掉。停用的按鈕不會響。 */
val LocalClickSound = staticCompositionLocalOf<() -> Unit> { {} }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ActionButton(
    text: String,
    style: ActionStyle,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
    onLongClick: (() -> Unit)? = null,
    textSize: TextUnit = 24.sp,
) {
    val (bg, fg) = when {
        !enabled -> RsColors.Panel to RsColors.TextDim.copy(alpha = 0.5f)
        style == ActionStyle.PRIMARY -> RsColors.Accent to RsColors.Text
        style == ActionStyle.DANGER -> RsColors.DangerBg to RsColors.Danger
        else -> RsColors.PanelHi to RsColors.Text
    }
    Column(
        modifier.fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(bg)
            .combinedClickable(enabled = enabled, onClick = withClick(onClick), onLongClick = onLongClick?.let { withClick(it) }),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = fg, fontSize = textSize, fontWeight = FontWeight.Bold, maxLines = 1)
        if (sub != null) RsLabel(sub, color = fg.copy(alpha = 0.6f), size = 9.sp)
    }
}

@Composable
private fun withClick(action: () -> Unit): () -> Unit {
    val click = LocalClickSound.current
    return { click(); action() }
}
