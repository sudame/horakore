package io.github.sudame.horakore

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** 動画の形式。[width] と [height] は記録された向きの大きさで、表示するときは [rotation] 度回す。 */
data class VideoInfo(
    val mime: String,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val rate: Int?,
    val profile: Int?,
    val hasAudio: Boolean,
)

/** 動画の形式を調べる。映像が入っていなければ [IOException]。 */
fun inspect(source: FileSource): VideoInfo {
    val extractor = MediaExtractor()
    try {
        val file = source.descriptor
        extractor.setDataSource(file.fileDescriptor, file.startOffset, source.size)
        val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        val video = tracks.firstOrNull { it.mime.startsWith("video/") } ?: throw IOException("映像が入っていない")
        return VideoInfo(
            mime = video.mime,
            width = video.getInteger(MediaFormat.KEY_WIDTH),
            height = video.getInteger(MediaFormat.KEY_HEIGHT),
            rotation = video.int(MediaFormat.KEY_ROTATION) ?: 0,
            rate = video.int(MediaFormat.KEY_FRAME_RATE),
            profile = video.int(MediaFormat.KEY_PROFILE),
            hasAudio = tracks.any { it.mime.startsWith("audio/") },
        )
    } finally {
        extractor.release()
    }
}

private val MediaFormat.mime get() = getString(MediaFormat.KEY_MIME).orEmpty()

private fun MediaFormat.int(key: String): Int? =
    if (containsKey(key)) getNumber(key)?.toFloat()?.roundToInt() else null

/** TV の画面(1920×1080)に収まる高さ。もともと収まっていればそのまま。エンコーダーのために偶数にする。 */
fun fittingHeight(info: VideoInfo): Int {
    val (width, height) = if (info.rotation % 180 == 0) info.width to info.height else info.height to info.width
    val scale = minOf(1920f / width, 1080f / height, 1f)
    return ((height * scale).roundToInt() / 2 * 2).coerceAtLeast(2)
}

/** どの TV でも再生できるように、画面に収まる大きさの H.264、普通の色(SDR)、60fps 以下に変換する。[onProgress] は 0〜100。 */
@OptIn(UnstableApi::class)
suspend fun convert(context: Context, uri: Uri, info: VideoInfo, output: File, onProgress: (Int) -> Unit) {
    val effects = buildList {
        if (info.rate != null && info.rate > 60) {
            add(FrameDropEffect.createSimpleFrameDropEffect(info.rate.toFloat(), 60f))
        }
        add(Presentation.createForHeight(fittingHeight(info)))
    }
    val item = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), effects)).build()
    val tracks = if (info.hasAudio) setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO) else setOf(C.TRACK_TYPE_VIDEO)
    val composition = Composition.Builder(EditedMediaItemSequence.Builder(tracks).addItem(item).build())
        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        .build()
    val started = System.nanoTime()
    // Transformer は、作ったのと同じスレッドから使う決まりになっている。
    withContext(Dispatchers.Main) {
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .build()
        coroutineScope {
            val watcher = launch {
                val holder = ProgressHolder()
                while (true) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                    delay(500)
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { waiting ->
                    transformer.addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) = waiting.resume(Unit)

                        override fun onError(composition: Composition, result: ExportResult, error: ExportException) =
                            waiting.resumeWithException(IOException("変換できない: ${error.errorCodeName}", error))
                    })
                    transformer.start(composition, output.path)
                }
            } catch (e: CancellationException) {
                transformer.cancel()
                throw e
            } finally {
                watcher.cancel()
            }
        }
    }
    Log.i("VideoConverter", "$info の変換に ${(System.nanoTime() - started) / 1_000_000} ミリ秒")
}
