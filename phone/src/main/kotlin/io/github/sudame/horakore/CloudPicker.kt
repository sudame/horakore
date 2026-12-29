package io.github.sudame.horakore

import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import android.widget.photopicker.EmbeddedPhotoPickerFeatureInfo
import android.widget.photopicker.EmbeddedPhotoPickerUiCustomizationParams
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.photopicker.embedded.compose.EmbeddedPhotoPicker
import androidx.photopicker.embedded.compose.rememberEmbeddedPhotoPickerState

/** Android の写真選択画面をアプリの中に埋め込めるか。Android 14 以上でも、システムの更新が古いと使えない。 */
@ChecksSdkIntAtLeast(api = 15, extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
fun canEmbedPicker(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 15

/**
 * Android の写真選択画面。Google フォトとつながっていれば、本体から消した写真も並ぶ。
 * 本来は何枚も選ぶための画面なので、TV に映っている 1 枚だけに印が残るように、ほかの印を外していく。
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@RequiresExtension(extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, version = 15)
@Composable
fun CloudPicker(model: PhoneViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var attempt by remember { mutableIntStateOf(1) }
    key(attempt) {
        PickerSession(model) { error ->
            when {
                // 画面を回転させると、片付けた古い画面の終了がエラーとして届く。新しい画面には関係ない。
                lifecycle.currentState == Lifecycle.State.DESTROYED -> Unit
                // 選択画面は別のプロセスで動いていて、途中で落ちることもあるので、何度か開き直す。
                attempt < MAX_ATTEMPTS -> {
                    Log.w(TAG, "写真選択画面を開き直す", error)
                    attempt++
                }
                else -> {
                    Log.w(TAG, "写真選択画面を開けない", error)
                    model.pickerUnavailable()
                }
            }
        }
    }
}

private const val TAG = "CloudPicker"
private const val MAX_ATTEMPTS = 3

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@RequiresExtension(extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, version = 15)
@Composable
private fun PickerSession(model: PhoneViewModel, onError: (Throwable) -> Unit) {
    // 「Done」で印だけを外した写真。TV には映したままにする。
    var unmarked by remember { mutableStateOf<Uri?>(null) }
    val state = rememberEmbeddedPhotoPickerState(
        initialExpandedValue = true,
        initialMediaSelection = remember { setOfNotNull(model.live) },
        onError = onError,
        onUriPermissionGranted = { uris ->
            uris.lastOrNull()?.let {
                unmarked = null
                model.send(it)
            }
        },
        onSelectionComplete = { unmarked = model.live },
        // 印の付いた写真をもう一度タップすると印が外れるので、TV からも消す。
        onUriPermissionRevoked = { uris -> if (model.live in uris) model.clear() },
    )

    // 印を外すと写真を読めなくなるので、送り終わるまでは外さない。
    val inUse = setOfNotNull(model.live.takeIf { it != unmarked }, model.sending, model.queued)
    LaunchedEffect(inUse, state.selectedMedia, state.surfacePackage) {
        val stale = state.selectedMedia - inUse
        if (state.surfacePackage != null && stale.isNotEmpty()) {
            try {
                state.deselectUris(stale.toList())
            } catch (e: IllegalStateException) {
                Log.w(TAG, "印を外す前に写真選択画面が閉じた", e)
            }
        }
    }

    val info = remember {
        EmbeddedPhotoPickerFeatureInfo.Builder()
            .setMimeTypes(listOf("image/*"))
            .setThemeNightMode(Configuration.UI_MODE_NIGHT_YES)
            .setAccentColor(0xFFFFC857)
            .apply { if (canHideSelectionBar()) hideSelectionBar() }
            .build()
    }
    EmbeddedPhotoPicker(state, Modifier.fillMaxSize(), embeddedPhotoPickerFeatureInfo = info)
}

@ChecksSdkIntAtLeast(api = 23, extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun canHideSelectionBar(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 23

/** 選んだ枚数と「Done」の帯を隠す。タップしただけで送るので要らない。 */
@RequiresExtension(extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, version = 23)
private fun EmbeddedPhotoPickerFeatureInfo.Builder.hideSelectionBar() {
    setEmbeddedUiCustomizationParams(
        EmbeddedPhotoPickerUiCustomizationParams.Builder().setSelectionBarVisibleInExpandedMode(false).build(),
    )
}
