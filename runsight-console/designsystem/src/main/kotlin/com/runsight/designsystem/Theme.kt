package com.runsight.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 色票：客戶 Zeplin「SG1 Colors」。藍 = 進行中／已選、綠 = 良好、琥珀 = 注意、紅 = 停止或錯誤。 */
object RsColors {
    val Bg = Color(0xFF0F1115)
    val Panel = Color(0xFF1A1D22)
    /** 面板內的按鈕、檔位、小方塊。 */
    val PanelHi = Color(0xFF21252C)
    val Track = Color(0xFF252931)
    val DisabledBg = Color(0xFF16191E)
    val Border = Color(0xFF282C34)
    val TileBorder = Color(0xFF313640)
    val DisabledBorder = Color(0xFF242831)
    val Text = Color(0xFFFFFFFF)
    val Body = Color(0xFFB5BCC8)
    val TextDim = Color(0xFF8A929E)
    val TextDisabled = Color(0xFF565D68)
    val Accent = Color(0xFF1D4368)
    val Selected = Color(0xFF1A3A59)
    val AccentBorder = Color(0xFF2A6296)
    /** 藍底上的文字與圖示、連結。 */
    val AccentText = Color(0xFF7CB9F5)
    val AccentBright = Color(0xFF1282F6)
    val BarFill = Color(0xFF1E4469)
    val Danger = Color(0xFFE06C65)
    val DangerBg = Color(0xFF3A2224)
    val DangerBorder = Color(0xFF593135)
    val Good = Color(0xFF4ADE80)
    val GoodBg = Color(0xFF17452B)
    val GoodBorder = Color(0xFF2E7D52)
    val Warn = Color(0xFFF4C779)
    val WarnBg = Color(0xFF332613)
    val WarnBorder = Color(0xFF8F6524)
}

/** 圓角：客戶 Zeplin「SG3 Layout and spacing」。 */
object RsShapes {
    val Panel = RoundedCornerShape(13.dp)
    val Tile = RoundedCornerShape(9.dp)
    val Chip = RoundedCornerShape(8.dp)
}

/** Roboto + Noto Sans TC 就是 Android 系統的 sans-serif，不必打包字型。 */
object RsFonts {
    val Labels: FontFamily = FontFamily.SansSerif
}

@Composable
fun RunSightTheme(content: @Composable () -> Unit) =
    MaterialTheme(
        colorScheme = darkColorScheme(background = RsColors.Bg, surface = RsColors.Panel),
        typography = androidx.compose.material3.Typography().run {
            copy(bodyLarge = bodyLarge.copy(fontFamily = RsFonts.Labels, letterSpacing = 0.sp))
        },
        content = content,
    )

/** 小型大寫標籤。 */
@Composable
fun RsLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = RsColors.TextDim,
    size: TextUnit = 13.sp,
    align: androidx.compose.ui.text.style.TextAlign? = null,
) = Text(text.uppercase(), modifier, color = color, fontSize = size, fontWeight = FontWeight.Medium, letterSpacing = 1.1.sp,
    lineHeight = size * 1.3f, textAlign = align)

/** 大數字 + 小單位，基線對齊。 */
@Composable
fun RsValue(
    value: String,
    unit: String = "",
    size: TextUnit = 28.sp,
    color: Color = RsColors.Text,
    weight: FontWeight = FontWeight.SemiBold,
    modifier: Modifier = Modifier,
) {
    Row(modifier) {
        Text(value, Modifier.alignByBaseline(), color = color, fontSize = size, lineHeight = size * 1.15f, fontWeight = weight,
            maxLines = 1, style = TextStyle(fontFamily = RsFonts.Labels, fontFeatureSettings = "tnum"))
        if (unit.isNotEmpty()) Text(unit, Modifier.alignByBaseline().padding(start = 5.dp), color = RsColors.TextDim,
            fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
