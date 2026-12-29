package io.github.sudame.horakore.tv

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlin.math.floor

/** [text] の QR コード。読み取りに必要な周囲 4 マスの余白も含めて、白地に描く。 */
@Composable
fun QrCode(text: String, description: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { Encoder.encode(text, ErrorCorrectionLevel.M).matrix }
    Canvas(modifier.semantics { contentDescription = description }) {
        drawRect(Color.White)
        // マスの境目ににじみが出ないように、1 マスを整数ピクセルにする。
        val cell = floor(size.minDimension / (matrix.width + 8))
        val left = floor((size.width - cell * matrix.width) / 2)
        val top = floor((size.height - cell * matrix.height) / 2)
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y).toInt() == 1) {
                drawRect(Color.Black, Offset(left + x * cell, top + y * cell), Size(cell, cell))
            }
        }
    }
}
