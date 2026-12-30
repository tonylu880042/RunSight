package com.runsight.console.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.runsight.console.R
import com.runsight.designsystem.R as DsR
import com.runsight.designsystem.RsColors
import com.runsight.designsystem.RsIcon
import com.runsight.designsystem.RsShapes
import com.runsight.designsystem.rsBox

/** 手機未連線時取代骨架：左邊 QR，右邊三步驟。連不上中繼時不顯示 QR（掃了也連不進來），改提示檢查網路。 */
@Composable
fun PairPanel(pairUri: String, online: Boolean, modifier: Modifier = Modifier) {
    if (!online) {
        Column(modifier, Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            RsIcon(DsR.drawable.rs_wifi_off, RsColors.Warn, 58.dp)
            Text(stringResource(R.string.server_connecting), color = RsColors.Warn, fontSize = 29.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.server_check_network), Modifier.widthIn(max = 520.dp), color = RsColors.Body,
                fontSize = 17.sp, lineHeight = 26.sp, textAlign = TextAlign.Center)
        }
        return
    }
    Row(modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        QrCode(pairUri, Modifier.fillMaxHeight().aspectRatio(1f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.pair_title), color = RsColors.Text, fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
            listOf(R.string.pair_step1, R.string.pair_step2, R.string.pair_step3).forEachIndexed { i, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(32.dp).rsBox(RsColors.Selected, RsColors.AccentBorder, RsShapes.Chip), Alignment.Center) {
                        Text("${i + 1}", color = RsColors.AccentText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text(stringResource(s), Modifier.padding(top = 4.dp), color = RsColors.Body, fontSize = 16.sp, lineHeight = 23.sp)
                }
            }
        }
    }
}

@Composable
private fun QrCode(content: String, modifier: Modifier) {
    val m = remember(content) {
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
    }
    // 白底 + 4 模組寬的靜區，深色主題上手機才掃得到。
    Box(modifier.background(Color.White, RoundedCornerShape(12.dp)).padding(24.dp)) {
        Canvas(Modifier.aspectRatio(1f)) {
            val cell = size.width / m.width
            for (y in 0 until m.height) for (x in 0 until m.width) {
                if (m[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}
