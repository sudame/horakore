package io.github.sudame.horakore.tv

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * スマホが配る動画を、受け取りながら再生する。メインスレッドからだけ使う。
 * [onChange] には再生の様子を、[onLost] にはスマホと長くつながらず諦めたことを知らせる。
 */
@OptIn(UnstableApi::class)
class VideoPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onChange: (Playback) -> Unit,
    private val onLost: () -> Unit,
) {
    var player by mutableStateOf<ExoPlayer?>(null)
        private set

    /** 動画の縦横比。最初の場面が映るまでは null。 */
    var aspectRatio by mutableStateOf<Float?>(null)
        private set
    private var ratio by mutableFloatStateOf(16f / 9)
    private var ticker: Job? = null
    private var retry: Job? = null
    private var retries = 0
    private var failed = false

    fun open(url: String) {
        close()
        val next = ExoPlayer.Builder(context)
            .setLoadControl(
                // TV はメモリが少ないので、先読みを抑える。
                DefaultLoadControl.Builder()
                    .setTargetBufferBytes(BUFFER_BYTES)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build(),
            )
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .build()
        next.addListener(Listener(next))
        next.setMediaItem(MediaItem.fromUri(url))
        next.playWhenReady = true
        next.prepare()
        player = next
        ticker = scope.launch {
            while (isActive) {
                report()
                delay(500)
            }
        }
    }

    fun close() {
        ticker?.cancel()
        retry?.cancel()
        retry = null
        retries = 0
        failed = false
        aspectRatio = null
        player?.release()
        player = null
    }

    fun play() {
        val player = player ?: return
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
        report()
    }

    fun pause() {
        player?.pause()
        report()
    }

    fun toggle() {
        val player = player ?: return
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) pause() else play()
    }

    fun seekTo(position: Long) {
        val player = player ?: return
        val end = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo(position.coerceIn(0, end))
        report()
    }

    fun seekBy(millis: Long) = seekTo((player?.currentPosition ?: 0) + millis)

    private fun report() {
        val player = player ?: return
        val state = when {
            failed -> PlayState.Failed
            retries > 0 -> PlayState.Waiting
            player.playbackState == Player.STATE_ENDED -> PlayState.Ended
            !player.playWhenReady -> PlayState.Paused
            player.playbackState == Player.STATE_READY -> PlayState.Playing
            else -> PlayState.Loading
        }
        onChange(Playback(state, player.currentPosition.coerceAtLeast(0), player.duration.coerceAtLeast(0)))
    }

    private inner class Listener(private val owner: ExoPlayer) : Player.Listener {
        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width == 0 || size.height == 0) return
            ratio = size.width * size.pixelWidthHeightRatio / size.height
            if (aspectRatio != null) aspectRatio = ratio
        }

        override fun onRenderedFirstFrame() {
            aspectRatio = ratio
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) retries = 0
            report()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== owner) return
            Log.w(TAG, "再生できない: ${error.errorCodeName}", error)
            // 通信の失敗は 2000 番台。それ以外は形式の問題なので、やり直しても直らない。
            if (error.errorCode !in 2000..2999) {
                failed = true
            } else if (++retries > MAX_RETRIES) {
                onLost()
                return
            } else {
                retry = scope.launch {
                    delay(RETRY_MILLIS)
                    if (player === owner) owner.prepare()
                }
            }
            report()
        }
    }

    private companion object {
        const val TAG = "VideoPlayer"
        const val BUFFER_BYTES = 32 * 1024 * 1024
        const val RETRY_MILLIS = 2_000L
        const val MAX_RETRIES = 20
    }
}

/** この TV がなめらかに再生できると申告している形式か。ソフトウェアのデコーダーは遅いので、ほかになければ使う。 */
fun canDecode(video: Video): Boolean {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals(video.mime, ignoreCase = true) }
    }
    val format = MediaFormat.createVideoFormat(video.mime, video.width, video.height)
    video.rate?.let { format.setInteger(MediaFormat.KEY_FRAME_RATE, it) }
    video.profile?.let { format.setInteger(MediaFormat.KEY_PROFILE, it) }
    return decoders.filter(::isHardware).ifEmpty { decoders }.any { info ->
        try {
            info.getCapabilitiesForType(video.mime).isFormatSupported(format)
        } catch (e: IllegalArgumentException) {
            Log.w("VideoPlayer", "${info.name} の対応形式を調べられない", e)
            false
        }
    }
}

private fun isHardware(info: MediaCodecInfo) = Build.VERSION.SDK_INT < 29 || info.isHardwareAccelerated
