package io.github.sudame.horakore

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.viewModels
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model by viewModels<PhoneViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 背景がいつも暗いので、スマホがライトテーマでも時計やアイコンを明るい色にする。
        val dark = SystemBarStyle.dark(Color.Transparent.toArgb())
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        // 履歴から開き直したときは、前に受け取ったリンクが古い合言葉のまま渡ってくるので読まない。
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) openLink(intent)
        setContent {
            MaterialTheme(colorScheme = COLORS) { App(model) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLink(intent)
    }

    private fun openLink(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(model::pair)
    }
}

private val COLORS = darkColorScheme(
    primary = Color(0xFFFFC857),
    onPrimary = Color(0xFF221A00),
    background = Color(0xFF14161C),
    onBackground = Color(0xFFF4F2EC),
    surface = Color(0xFF14161C),
    onSurface = Color(0xFFF4F2EC),
    surfaceContainer = Color(0xFF232733),
    surfaceContainerLow = Color(0xFF232733),
    surfaceContainerHigh = Color(0xFF232733),
    onSurfaceVariant = Color(0xFFAEB4C2),
    outline = Color(0xFF6B7389),
    outlineVariant = Color(0xFF3A4051),
    error = Color(0xFFFFB3A7),
)

private enum class Access { None, Partial, Full }

private fun access(context: Context): Access {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT < 33 ->
            if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.Full else Access.None
        granted(Manifest.permission.READ_MEDIA_IMAGES) -> Access.Full
        Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.Partial
        else -> Access.None
    }
}

private val PERMISSIONS = when {
    Build.VERSION.SDK_INT >= 34 ->
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

@Composable
private fun App(model: PhoneViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var access by rememberSaveable { mutableStateOf(access(context)) }
    // 選び直した写真を許可し直したときも読み込み直すための番号。
    var asked by rememberSaveable { mutableIntStateOf(0) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = access(context)
        asked++
        // 二度断ると OS は確認を出さなくなるので、設定画面を開く。
        val activity = context as ComponentActivity
        if (access == Access.None && !activity.shouldShowRequestPermissionRationale(PERMISSIONS[0])) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
        }
    }

    LaunchedEffect(lifecycle, asked, model.pickerFailed) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // 設定画面で許可を変えたり、写真を撮ったりして戻ってきたときのために、毎回読み直す。
            access = access(context)
            launch { if (access != Access.None && !usesPicker(model)) model.loadGallery() }
            model.watch()
        }
    }

    Scaffold(
        topBar = { TopBar(model) },
        bottomBar = { BottomBar(model) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (model.connection == Connection.NotPaired) PairingHelp()
            // API レベルの確認は usesPicker にも入っているが、Lint には伝わらないので重ねて書く。
            if (Build.VERSION.SDK_INT >= 34 && usesPicker(model)) {
                CloudPicker(model)
                return@Column
            }
            LocalPhotos(model, access) { askPermission.launch(PERMISSIONS) }
        }
    }
    ZoomScreen(model)
}

@ChecksSdkIntAtLeast(api = 15, extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun usesPicker(model: PhoneViewModel) = canEmbedPicker() && !model.pickerFailed

/** スマホ本体にある写真の一覧。[CloudPicker] が使えないスマホで出す。 */
@Composable
private fun LocalPhotos(model: PhoneViewModel, access: Access, onAsk: () -> Unit) {
    if (access == Access.None) {
        PermissionHelp(onAsk)
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (access == Access.Partial) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.partial),
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onAsk) { Text(stringResource(R.string.partial_button)) }
            }
        }
        val gallery = model.gallery
        if (gallery == null || gallery.entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(stringResource(if (gallery == null) R.string.loading else R.string.no_photos))
            }
        } else {
            GalleryGrid(model, gallery)
        }
    }
}

@Composable
private fun TopBar(model: PhoneViewModel) {
    var editing by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton({ editing = true }) {
            Text(
                if (model.name.isEmpty()) stringResource(R.string.name_unset)
                else stringResource(R.string.name_button, model.name),
                maxLines = 1,
            )
        }
    }
    if (editing) {
        var text by rememberSaveable { mutableStateOf(model.name) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.name_title)) },
            text = { OutlinedTextField(text, { text = it.take(20) }, singleLine = true) },
            confirmButton = {
                TextButton({
                    model.rename(text)
                    editing = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun BottomBar(model: PhoneViewModel) {
    // 本体から消して Google フォトにだけ残っている写真は一覧に出ないので、Android 標準の選択画面から選ぶ。
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let(model::send) }
    val notice = model.notice
    val connection = model.connection
    val message = when {
        notice != null -> stringResource(notice)
        model.sending != null && model.progress != null -> stringResource(R.string.converting_progress, model.progress ?: 0)
        model.sending != null -> stringResource(model.step ?: R.string.sending)
        connection is Connection.Connected && model.playback != null -> stringResource(R.string.showing_video)
        connection is Connection.Connected && model.live != null -> stringResource(R.string.showing)
        connection is Connection.Connected ->
            if (connection.people > 1) stringResource(R.string.connected_people, connection.people)
            else stringResource(R.string.connected)
        connection == Connection.NotPaired -> stringResource(R.string.not_paired)
        connection == Connection.Unreachable -> stringResource(R.string.unreachable)
        else -> stringResource(R.string.connecting)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    message,
                    Modifier.weight(1f),
                    color = if (notice != null || connection == Connection.Unreachable) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (model.canZoom) {
                    OutlinedButton(model::openZoom) { Text(stringResource(R.string.zoom)) }
                    OutlinedButton(model::turnPhoto) { Text(stringResource(R.string.turn)) }
                }
            }
            model.playback?.let { VideoControls(model, it) }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!usesPicker(model)) {
                    OutlinedButton(
                        { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) },
                        Modifier.weight(1f),
                    ) { Text(stringResource(R.string.pick), maxLines = 1) }
                }
                if (model.sending != null && model.step != null) {
                    OutlinedButton(model::cancelSending, Modifier.weight(1f)) {
                        Text(stringResource(R.string.cancel), maxLines = 1)
                    }
                }
                if (model.live != null) {
                    Button(model::clear, Modifier.weight(1f)) { Text(stringResource(R.string.clear), maxLines = 1) }
                }
            }
        }
    }
}

@Composable
private fun VideoControls(model: PhoneViewModel, playback: Playback) {
    // つまみを動かしている間は、TV から届く再生位置で引き戻さない。
    var dragging by remember { mutableStateOf(false) }
    var target by remember { mutableFloatStateOf(0f) }
    val position = if (dragging) target.toLong() else playback.position
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(clock(position), style = MaterialTheme.typography.bodySmall)
        Slider(
            value = position.toFloat(),
            onValueChange = {
                dragging = true
                target = it
            },
            modifier = Modifier.weight(1f),
            enabled = playback.duration > 0,
            valueRange = 0f..playback.duration.coerceAtLeast(1).toFloat(),
            onValueChangeFinished = {
                model.seekTo(target.toLong())
                dragging = false
            },
        )
        Text(clock(playback.duration), style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton({ model.seekTo((playback.position - 10_000).coerceAtLeast(0)) }, Modifier.weight(1f)) {
            Text(stringResource(R.string.back_10), maxLines = 1)
        }
        OutlinedButton({ if (playback.stopped) model.play() else model.pause() }, Modifier.weight(1f)) {
            Text(stringResource(if (playback.stopped) R.string.play else R.string.pause), maxLines = 1)
        }
        OutlinedButton({ model.seekTo(playback.position + 10_000) }, Modifier.weight(1f)) {
            Text(stringResource(R.string.forward_10), maxLines = 1)
        }
    }
}

private fun clock(millis: Long): String =
    (millis / 1000).let { String.format(Locale.ROOT, "%d:%02d", it / 60, it % 60) }

@Composable
private fun PairingHelp() {
    Surface(
        Modifier.fillMaxWidth().padding(16.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.not_paired), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.how_to_pair),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun PermissionHelp(onAsk: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.permission_body),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onAsk) { Text(stringResource(R.string.permission_button)) }
    }
}
