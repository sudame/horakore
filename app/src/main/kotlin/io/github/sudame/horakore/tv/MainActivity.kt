package io.github.sudame.horakore.tv

import android.graphics.Bitmap
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val model by viewModels<PhotoViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // リモコンを触らずに眺めるアプリなので、スクリーンセーバーに切り替わらないようにする。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), shape = RectangleShape) {
                    App(model)
                }
            }
        }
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
}

@Composable
private fun App(model: PhotoViewModel) {
    BackHandler(enabled = model.photo != null) { model.clearPhoto() }
    Crossfade(model.photo, animationSpec = tween(400), label = "photo") { photo ->
        if (photo == null) WaitingScreen(model) else PhotoScreen(photo)
    }
    // 写真の切り替え中に重なって薄くならないように、Crossfade の外に置く。
    if (model.photo != null) {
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
private fun PhotoScreen(photo: Bitmap) {
    Image(
        photo.asImageBitmap(),
        contentDescription = stringResource(R.string.photo_description),
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentScale = ContentScale.Fit,
    )
}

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
