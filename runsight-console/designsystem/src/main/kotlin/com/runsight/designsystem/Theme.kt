package com.runsight.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** 色票（Stitch「Kinetic Telemetry」，docs/design/coach_hud_stitch_v1.png）。換 Echelon 視覺時從這裡開始改。 */
object RsColors {
    val Bg = Color(0xFF0E1013)
    val Panel = Color(0xFF1A1D21)
    val PanelHi = Color(0xFF22262C)
    val Track = Color(0xFF30353B)
    val Border = Color(0x14FFFFFF)
    val Text = Color(0xFFFFFFFF)
    val TextDim = Color(0xFF9CA3AF)
    val Accent = Color(0xFF2D6AB0)
    val AccentBright = Color(0xFF5AA0E8)
    val DangerBg = Color(0xFF4A2020)
    val Danger = Color(0xFFEF4444)
    val Good = Color(0xFF14B8A6)
    val GoodBg = Color(0xFF103B37)
    val Warn = Color(0xFFF59E0B)
    val WarnBg = Color(0xFF3A2E12)
}

/** 數字：Space Grotesk（等寬數字，跳動不晃）；標籤與內文：Inter。中文字由系統字型補上。 */
object RsFonts {
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    private fun variable(res: Int, weight: Int) =
        Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

    val Numbers = FontFamily(variable(R.font.space_grotesk, 500), variable(R.font.space_grotesk, 700))
    val Labels = FontFamily(variable(R.font.inter, 400), variable(R.font.inter, 600), variable(R.font.inter, 700))
}

@Composable
fun RunSightTheme(content: @Composable () -> Unit) =
    MaterialTheme(
        colorScheme = darkColorScheme(background = RsColors.Bg, surface = RsColors.Panel),
        typography = androidx.compose.material3.Typography().run {
            copy(bodyLarge = bodyLarge.copy(fontFamily = RsFonts.Labels), bodyMedium = bodyMedium.copy(fontFamily = RsFonts.Labels))
        },
        content = content,
    )

/** HIIT 風格的小型大寫標籤。 */
@Composable
fun RsLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = RsColors.TextDim,
    size: TextUnit = 10.sp,
    align: androidx.compose.ui.text.style.TextAlign? = null,
) = Text(text.uppercase(), modifier, color = color, fontSize = size, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp,
    fontFamily = RsFonts.Labels, textAlign = align)

/** 大數字 + 小單位。 */
@Composable
fun RsValue(value: String, unit: String = "", size: TextUnit = 36.sp, color: Color = RsColors.Text, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
        Text(value, color = color, fontSize = size, fontWeight = FontWeight.Bold, style = androidx.compose.ui.text.TextStyle(fontFamily = RsFonts.Numbers, fontFeatureSettings = "tnum"))
        if (unit.isNotEmpty()) Text(" $unit", color = RsColors.TextDim, fontSize = (size.value * 0.36f).sp, fontFamily = RsFonts.Labels)
    }
}
