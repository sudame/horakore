package io.github.sudame.horakore

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

/**
 * TV に映っている写真を、指で広げたり回したりして見せる画面。TV と同じ 16:9 の枠を出し、枠の中と同じところを TV に映す。
 * 写真選択画面を片付けると見ていた場所を忘れるので、入れ替えずに、上に重ねて出す。
 */
@Composable
fun ZoomScreen(model: PhoneViewModel) {
    val zoom = model.zoom ?: return
    Dialog(
        onDismissRequest = model::closeZoom,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // 描き直すたびに作り直すと、別の写真とみなされて指の動きが途切れる。
            val preview = model.preview
            val photo = remember(preview) { preview?.asImageBitmap() }
            if (photo == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                ZoomStage(photo, zoom, model::moveZoom, model::resetZoom)
            }
            Row(
                Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val lost = model.connection == Connection.Unreachable
                Text(
                    stringResource(if (lost) R.string.unreachable else R.string.zoom_help),
                    Modifier.weight(1f),
                    color = if (lost) MaterialTheme.colorScheme.error else Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
                ZoomButton(R.string.zoom_close, model::closeZoom)
            }
            Row(
                Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ZoomButton(R.string.turn, model::turnPhoto)
                ZoomButton(R.string.zoom_reset, model::resetZoom)
            }
        }
    }
}

/** 写真に重なっても読めるボタン。 */
@Composable
private fun ZoomButton(@StringRes label: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface)
    Button(onClick, modifier, colors = colors) { Text(stringResource(label)) }
}

/** 指を画面のどこに置いてもよいように、画面全体で操作を受ける。 */
@Composable
private fun ZoomStage(
    photo: ImageBitmap,
    zoom: Zoom,
    onMove: (Pinch, photo: Size, frame: Size) -> Unit,
    onReset: () -> Unit,
) {
    val whole = zoom.scale == 1f
    val turn = zoom.turn
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(photo, turn) {
                detectTransformGestures { centroid, pan, times, _ ->
                    val from = centroid - size.toSize().center
                    val to = from + pan
                    val frame = frameIn(size.toSize())
                    onMove(Pinch(from.x, from.y, to.x, to.y, times), photo.fitIn(frame, turn), frame)
                }
            }
            .pointerInput(photo, turn, whole) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (whole) {
                        val at = tap - size.toSize().center
                        val frame = frameIn(size.toSize())
                        onMove(Pinch(at.x, at.y, at.x, at.y, DOUBLE_TAP_SCALE), photo.fitIn(frame, turn), frame)
                    } else {
                        onReset()
                    }
                })
            },
    ) {
        val frame = frameIn(size)
        val shown = photo.fitIn(frame, turn) * zoom.scale
        val middle = center + Offset(shown.width * (0.5f - zoom.x), shown.height * (0.5f - zoom.y))
        // 回す前の大きさで置いてから、写真の中心で回す。
        val plain = shown.turned(turn)
        clipRect {
            rotate(turn * 90f, middle) {
                drawImage(
                    photo,
                    dstOffset = IntOffset(
                        (middle.x - plain.width / 2).roundToInt(),
                        (middle.y - plain.height / 2).roundToInt(),
                    ),
                    dstSize = IntSize(plain.width.roundToInt(), plain.height.roundToInt()),
                )
            }
        }
        drawFrame(frame)
    }
}

/** 枠の外は TV に映らないので、暗くする。 */
private fun DrawScope.drawFrame(frame: Size) {
    val left = (size.width - frame.width) / 2
    val top = (size.height - frame.height) / 2
    val shade = Color.Black.copy(alpha = 0.7f)
    drawRect(shade, Offset.Zero, Size(size.width, top))
    drawRect(shade, Offset(0f, top + frame.height), Size(size.width, top))
    drawRect(shade, Offset(0f, top), Size(left, frame.height))
    drawRect(shade, Offset(left + frame.width, top), Size(left, frame.height))
    drawRect(Color.White.copy(alpha = 0.4f), Offset(left, top), frame, style = Stroke(1.dp.toPx()))
}

/** 画面に入る、TV と同じ 16:9 の枠の大きさ。 */
private fun frameIn(screen: Size): Size {
    val width = minOf(screen.width, screen.height * 16 / 9)
    return Size(width, width * 9 / 16)
}

/** 回して枠に収めたときの大きさ。 */
private fun ImageBitmap.fitIn(frame: Size, turn: Int): Size {
    val turned = Size(width.toFloat(), height.toFloat()).turned(turn)
    return turned * minOf(frame.width / turned.width, frame.height / turned.height)
}

private fun Size.turned(turn: Int) = if (turn % 2 == 0) this else Size(height, width)

private const val DOUBLE_TAP_SCALE = 3f
