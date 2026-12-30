package com.runsight.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class Tone { NEUTRAL, WARN, GOOD }

private data class ToneColors(val bg: Color, val border: Color, val fg: Color)

private fun Tone.colors() = when (this) {
    Tone.WARN -> ToneColors(RsColors.WarnBg, RsColors.WarnBorder, RsColors.Warn)
    Tone.GOOD -> ToneColors(RsColors.GoodBg, RsColors.GoodBorder, RsColors.Good)
    Tone.NEUTRAL -> ToneColors(RsColors.PanelHi, RsColors.TileBorder, RsColors.Text)
}

data class Preset(val label: String, val value: String)

/** 底色 + 1 px 邊框 + 圓角；全部面板、方塊、按鈕、標籤共用。 */
fun Modifier.rsBox(bg: Color, border: Color, shape: Shape) = clip(shape).background(bg).border(1.dp, border, shape)

@Composable
fun RsIcon(@DrawableRes id: Int, color: Color, size: Dp, modifier: Modifier = Modifier) =
    Icon(painterResource(id), null, modifier.size(size), tint = color)

@Composable
fun RsPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.rsBox(RsColors.Panel, RsColors.Border, RsShapes.Panel).padding(16.dp), content = content)

/** 按住縮到 97%（M01）。系統關閉動畫時 Compose 會直接跳到終值。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.press(enabled: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(120), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }.combinedClickable(
        interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
        onClick = withClick(onClick), onLongClick = onLongClick?.let { withClick(it) },
    )
}

/** 狀態燈 1.6 秒淡到 35% 再回來（M10）。終點設為全亮：系統關閉動畫時會停在終值。 */
@Composable
private fun Modifier.pulse(): Modifier {
    val a = rememberInfiniteTransition(label = "pulse")
        .animateFloat(0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    return graphicsLayer { alpha = a.value }
}

/** 愛心照實際心率跳兩下（M11）；每差 5 BPM 才重啟，避免數值微動時抖動。 */
@Composable
fun Modifier.heartbeat(bpm: Int): Modifier = if (bpm <= 0) this else key(bpm / 5) {
    val s = rememberInfiniteTransition(label = "heart").animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        val p = 60_000 / bpm
        durationMillis = p
        1f at 0
        1.25f at p * 15 / 100
        1f at p * 30 / 100
        1.15f at p * 42 / 100
        1f at p * 60 / 100
    }), label = "beat")
    graphicsLayer { scaleX = s.value; scaleY = s.value }
}

// ---------------------------------------------------------------- 頂列

@Composable
fun TopBar(status: String, statusColor: Color, chip: String, chipColor: Color, clock: String, onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(76.dp)) {
        Box(
            Modifier.align(Alignment.CenterStart).size(44.dp).press(true, onClose)
                .rsBox(RsColors.PanelHi, RsColors.TileBorder, RsShapes.Tile),
            Alignment.Center,
        ) { RsIcon(R.drawable.rs_close, RsColors.Text, 20.dp) }
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).pulse().clip(CircleShape).background(statusColor))
            Spacer(Modifier.size(10.dp))
            Text(status.uppercase(), color = RsColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.7.sp, maxLines = 1)
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            RsLabel(chip, color = chipColor)
            Spacer(Modifier.size(12.dp))
            Text(clock, color = RsColors.Body, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        }
    }
}

// ---------------------------------------------------------------- 左右兩欄

/** 速度／坡度欄：目前值、建議目標膠囊、預設檔位、＋／－。[connected] 只管外觀，[enabled] 管能不能按。 */
@Composable
fun PresetColumn(
    title: String,
    value: String,
    unit: String,
    presets: List<Preset>,
    selected: Int?,
    target: String?,
    targetTone: Tone,
    connected: Boolean,
    enabled: Boolean,
    onPreset: (Int) -> Unit,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) = Column(modifier.rsBox(RsColors.Panel, RsColors.Border, RsShapes.Panel).padding(11.dp)) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        RsLabel(title)
        RsValue(value, unit, 52.sp, if (connected) RsColors.Text else RsColors.TextDisabled, FontWeight.Bold)
    }
    TargetCapsule(target, targetTone)
    Spacer(Modifier.size(9.dp))
    // 每格最高 64 dp，多的空間留在 ± 上方；螢幕矮時等比縮。
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        presets.forEachIndexed { i, p ->
            val sel = i == selected
            val (bg, border, fg) = when {
                !connected -> ToneColors(RsColors.DisabledBg, RsColors.DisabledBorder, RsColors.TextDisabled)
                sel -> ToneColors(RsColors.Selected, RsColors.AccentBorder, RsColors.AccentText)
                else -> ToneColors(RsColors.PanelHi, RsColors.TileBorder, RsColors.Text)
            }
            Row(
                Modifier.weight(1f, fill = false).heightIn(max = 64.dp).fillMaxHeight().fillMaxWidth()
                    .press(enabled, { onPreset(i) }).rsBox(bg, border, RsShapes.Tile).padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RsLabel(p.label, Modifier.weight(1f), color = if (connected && !sel) RsColors.TextDim else fg)
                Text(p.value, color = fg, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        StepButton(R.drawable.rs_minus, "$title −", enabled, onMinus, Modifier.weight(1f))
        StepButton(R.drawable.rs_plus, "$title +", enabled, onPlus, Modifier.weight(1f))
    }
}

@Composable
private fun TargetCapsule(text: String?, tone: Tone) {
    Box(Modifier.fillMaxWidth().height(27.dp), Alignment.Center) {
        if (text == null) return@Box
        val (bg, border, fg) = tone.colors()
        val label = if (tone == Tone.GOOD) "✓ $text" else stringResource(R.string.rs_target_prefix, text)
        Box(Modifier.rsBox(bg, border, RsShapes.Chip).padding(horizontal = 11.dp, vertical = 4.dp)) {
            Text(label, color = fg, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
private fun StepButton(@DrawableRes icon: Int, description: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) =
    Box(
        modifier.height(50.dp).semantics { contentDescription = description }.press(enabled, onClick).rsBox(
            if (enabled) RsColors.PanelHi else RsColors.DisabledBg,
            if (enabled) RsColors.TileBorder else RsColors.DisabledBorder, RsShapes.Tile,
        ),
        Alignment.Center,
    ) { RsIcon(icon, if (enabled) RsColors.Text else RsColors.TextDisabled, 22.dp) }

// ---------------------------------------------------------------- 中央教練區

/** 暖身／基準期顯示進度。 */
@Composable
fun PhaseBar(text: String, progress: Float, modifier: Modifier = Modifier) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), label = "phase")
    Box(modifier.fillMaxWidth().height(52.dp).rsBox(RsColors.Track, RsColors.TileBorder, RsShapes.Tile)) {
        Row(Modifier.fillMaxHeight().fillMaxWidth(p).background(RsColors.BarFill), Arrangement.End) {
            Box(Modifier.fillMaxHeight().width(2.dp).background(RsColors.AccentBorder))
        }
        RsLabel(text, Modifier.align(Alignment.Center), color = RsColors.Text)
    }
}

/** 教練提示：圖示 + 一句話。 */
@Composable
fun AdviceCapsule(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val (bg, border, fg) = tone.colors()
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).rsBox(bg, border, RsShapes.Tile).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        RsIcon(
            when (tone) {
                Tone.WARN -> R.drawable.rs_warning
                Tone.GOOD -> R.drawable.rs_check
                Tone.NEUTRAL -> R.drawable.rs_info
            }, if (tone == Tone.NEUTRAL) RsColors.Body else fg, 20.dp,
        )
        Spacer(Modifier.size(10.dp))
        Text(text, Modifier.weight(1f, fill = false), color = fg, fontSize = 18.sp, lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2)
    }
}

/** 狀態標籤：階段、疲勞偏離、模式。 */
@Composable
fun RsChip(text: String, tone: Tone, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val (bg, border, fg) = tone.colors()
    val color = if (tone == Tone.NEUTRAL) RsColors.Body else fg
    Row(
        modifier.rsBox(bg, border, RsShapes.Chip).padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            RsIcon(icon, color, 15.dp)
            Spacer(Modifier.size(7.dp))
        }
        RsLabel(text, color = color)
    }
}

// ---------------------------------------------------------------- 底部

@Composable
fun StatTile(label: String, value: String, unit: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null,
    iconModifier: Modifier = Modifier) =
    RsPanel(modifier.fillMaxHeight()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                RsIcon(icon, RsColors.Danger, 14.dp, iconModifier)
                Spacer(Modifier.size(6.dp))
            }
            RsLabel(label)
        }
        Spacer(Modifier.weight(1f))
        RsValue(value, unit)
    }

enum class ActionStyle { PRIMARY, SELECTED, DANGER, NEUTRAL }

/** 按鍵音，由 App 提供。不用 View.playSoundEffect：機台系統的觸控音常被關掉。停用的按鈕不會響。 */
val LocalClickSound = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
fun ActionButton(
    text: String,
    @DrawableRes icon: Int,
    style: ActionStyle,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val (bg, border, fg) = when {
        !enabled -> ToneColors(RsColors.DisabledBg, RsColors.DisabledBorder, RsColors.TextDisabled)
        style == ActionStyle.PRIMARY -> ToneColors(RsColors.Accent, RsColors.AccentBorder, RsColors.AccentText)
        style == ActionStyle.SELECTED -> ToneColors(RsColors.Selected, RsColors.AccentBorder, RsColors.AccentText)
        style == ActionStyle.DANGER -> ToneColors(RsColors.DangerBg, RsColors.DangerBorder, RsColors.Danger)
        else -> ToneColors(RsColors.PanelHi, RsColors.TileBorder, RsColors.Text)
    }
    Column(
        modifier.fillMaxHeight().press(enabled, onClick, onLongClick).rsBox(bg, border, RsShapes.Panel),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RsIcon(icon, fg, if (sub == null) 28.dp else 19.dp)
            Spacer(Modifier.size(if (sub == null) 13.dp else 10.dp))
            Text(text, color = fg, fontSize = if (sub == null) 30.sp else 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        if (sub != null) RsLabel(sub, color = if (fg == RsColors.Text) RsColors.TextDim else fg, size = 12.sp)
    }
}

@Composable
private fun withClick(action: () -> Unit): () -> Unit {
    val click = LocalClickSound.current
    return { click(); action() }
}
