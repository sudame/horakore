package io.github.sudame.horakore.tv

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import java.util.Locale
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val model by viewModels<PhotoViewModel>()

    /** リモコンで動画を操作した回数。変わるたびに、再生位置をしばらく出す。 */
    private var presses by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // リモコンを触らずに眺めるアプリなので、スクリーンセーバーに切り替わらないようにする。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), shape = RectangleShape) {
                    App(model, presses)
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (model.playback == null) return super.onKeyDown(keyCode, event)
        val video = model.video
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                if (event.repeatCount == 0) video.toggle()
            KeyEvent.KEYCODE_MEDIA_PLAY -> video.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> video.pause()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> video.seekBy(-SEEK_MILLIS)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> video.seekBy(SEEK_MILLIS)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            else -> return super.onKeyDown(keyCode, event)
        }
        presses++
        return true
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onStop() {
        super.onStop()
        // ホームに戻ったら写真を消し、受け取りも止める。
        if (!isChangingConfigurations) model.stop()
    }

    private companion object {
        const val SEEK_MILLIS = 10_000L
    }
}

@Composable
private fun App(model: PhotoViewModel, presses: Int) {
    val playback = model.playback
    BackHandler(enabled = model.photo != null || playback != null) { model.clearPhoto() }
    if (playback != null) {
        VideoScreen(model, playback, presses)
        return
    }
    Crossfade(model.photo, animationSpec = tween(400), label = "photo") { photo ->
        if (photo == null) WaitingScreen(model) else PhotoScreen(photo)
    }
    // 写真の切り替え中に重なって薄くならないように、Crossfade の外に置く。
    // 拡大している間は、見たいところに重ならないように出さない。
    if (model.photo?.zoom?.scale == 1f) {
        Box(Modifier.fillMaxSize()) { PhotoOverlay(model.senderName, model.url) }
    }
}

@Composable
private fun WaitingScreen(model: PhotoViewModel) {
    var people by remember { mutableIntStateOf(0) }
    LaunchedEffect(model) {
        while (true) {
            people = model.people()
            delay(1_000)
        }
    }

    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.title), style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(R.string.step_scan),
                modifier = Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.step_pick), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.step_tap), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.people, people),
                modifier = Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(R.string.remote_help),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val url = model.url
        if (url != null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QrCode(url, stringResource(R.string.qr_description), Modifier.size(300.dp))
                Text(url, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Text(
                stringResource(if (model.serverFailed) R.string.server_failed else R.string.no_network),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
private fun PhotoScreen(photo: ShownPhoto) {
    val bitmap = photo.bitmap
    // スマホからの知らせは飛び飛びに届くので、間をなめらかにつなぐ。
    val scale by animateFloatAsState(photo.zoom.scale, FOLLOW, label = "scale")
    val x by animateFloatAsState(photo.zoom.x, FOLLOW, label = "x")
    val y by animateFloatAsState(photo.zoom.y, FOLLOW, label = "y")
    val angle by animateFloatAsState(photo.turns * 90f, FOLLOW, label = "angle")
    // 横倒しにした割合。0 なら元の縦横のまま、1 なら縦と横が入れ替わっている。
    val lying by animateFloatAsState((photo.turns % 2).toFloat(), FOLLOW, label = "lying")
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Image(
            bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.photo_description),
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val upright = minOf(size.width / bitmap.width, size.height / bitmap.height)
                val sideways = minOf(size.width / bitmap.height, size.height / bitmap.width)
                val fit = lerp(upright, sideways, lying) * scale
                val turned = photo.turns % 2 == 1
                rotationZ = angle
                scaleX = fit / upright
                scaleY = fit / upright
                translationX = shift(x, (if (turned) bitmap.height else bitmap.width) * fit, size.width)
                translationY = shift(y, (if (turned) bitmap.width else bitmap.height) * fit, size.height)
            },
            contentScale = ContentScale.Fit,
        )
    }
}

private val FOLLOW = spring<Float>(stiffness = Spring.StiffnessMedium)

/** 長さ [photo] の写真の [center](0〜1)を、長さ [screen] の画面の中央に置くためのずれ。写真の外側の余白が見えない範囲に収める。 */
private fun shift(center: Float, photo: Float, screen: Float): Float {
    val limit = ((photo - screen) / 2).coerceAtLeast(0f)
    return ((0.5f - center) * photo).coerceIn(-limit, limit)
}

/** 動画。送った人の名前、QR コード、再生位置は、見る邪魔にならないように、止まっているときと操作した直後だけ出す。 */
@OptIn(UnstableApi::class)
@Composable
private fun VideoScreen(model: PhotoViewModel, playback: Playback, presses: Int) {
    var recent by remember { mutableStateOf(false) }
    LaunchedEffect(presses) {
        if (presses == 0) return@LaunchedEffect
        recent = true
        delay(4_000)
        recent = false
    }
    Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
        val ratio = model.video.aspectRatio
        model.video.player?.let { player ->
            // 縦横比が分かるまでは画面いっぱいに置き、下の黒い幕で隠しておく。
            PlayerSurface(player, if (ratio == null) Modifier.fillMaxSize() else Modifier.aspectRatio(ratio))
        }
        if (ratio == null) Box(Modifier.fillMaxSize().background(Color.Black))
        val message = when (playback.state) {
            PlayState.Loading -> if (ratio == null) R.string.video_loading else null
            PlayState.Waiting -> R.string.video_waiting
            PlayState.Failed -> R.string.video_failed
            PlayState.Playing, PlayState.Paused, PlayState.Ended -> null
        }
        if (message != null) {
            Text(
                stringResource(message),
                Modifier.background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp)).padding(16.dp),
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleLarge,
            )
        }
        val stopped = playback.state == PlayState.Paused || playback.state == PlayState.Ended
        if (recent || stopped || ratio == null) {
            PhotoOverlay(model.senderName, model.url)
            if (playback.duration > 0) {
                PlaybackBar(playback, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
            }
        }
    }
}

@Composable
private fun PlaybackBar(playback: Playback, modifier: Modifier) {
    val label = when (playback.state) {
        PlayState.Paused -> R.string.video_paused
        PlayState.Ended -> R.string.video_ended
        else -> R.string.video_playing
    }
    Column(
        modifier
            .fillMaxWidth(0.6f)
            .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row {
            Text(stringResource(label), Modifier.weight(1f), color = Color.White)
            Text("${clock(playback.position)} / ${clock(playback.duration)}", color = Color.White)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f))) {
            val done = (playback.position.toFloat() / playback.duration).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        }
    }
}

private fun clock(millis: Long): String =
    (millis / 1000).let { String.format(Locale.ROOT, "%d:%02d", it / 60, it % 60) }

/** 写真の隅に常に出す、送った人の名前(左下)と QR コード(右下)。 */
@Composable
private fun BoxScope.PhotoOverlay(name: String, url: String?) {
    if (name.isNotEmpty()) {
        Text(
            name,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(OVERLAY_MARGIN)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            color = Color.White,
            maxLines = 1,
            style = MaterialTheme.typography.titleMedium,
        )
    }
    if (url != null) {
        QrCode(
            url,
            stringResource(R.string.qr_description),
            Modifier.align(Alignment.BottomEnd).padding(OVERLAY_MARGIN).size(104.dp),
        )
    }
}

// 4:3 の写真なら、QR コードが左右の黒い余白(120dp)に収まって写真に重ならない。
private val OVERLAY_MARGIN = 8.dp
