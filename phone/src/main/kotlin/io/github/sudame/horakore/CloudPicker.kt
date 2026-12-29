package io.github.sudame.horakore

import android.content.res.Configuration
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import android.widget.photopicker.EmbeddedPhotoPickerFeatureInfo
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
    val state = rememberEmbeddedPhotoPickerState(
        initialExpandedValue = true,
        initialMediaSelection = remember { setOfNotNull(model.live) },
        onError = {
            Log.w("CloudPicker", "写真選択画面を開けない", it)
            model.pickerUnavailable()
        },
        onUriPermissionGranted = { uris -> uris.lastOrNull()?.let(model::send) },
        // 印の付いた写真をもう一度タップすると印が外れるので、TV からも消す。
        onUriPermissionRevoked = { uris -> if (model.live in uris) model.clear() },
    )

    // 印を外すと写真を読めなくなるので、送り終わるまでは外さない。
    val inUse = setOfNotNull(model.live, model.sending, model.queued)
    LaunchedEffect(inUse, state.selectedMedia, state.surfacePackage) {
        val stale = state.selectedMedia - inUse
        if (state.surfacePackage != null && stale.isNotEmpty()) {
            try {
                state.deselectUris(stale.toList())
            } catch (e: IllegalStateException) {
                Log.w("CloudPicker", "印を外す前に写真選択画面が閉じた", e)
            }
        }
    }

    val info = remember {
        EmbeddedPhotoPickerFeatureInfo.Builder()
            .setMimeTypes(listOf("image/*"))
            .setThemeNightMode(Configuration.UI_MODE_NIGHT_YES)
            .setAccentColor(0xFFFFC857)
            .build()
    }
    EmbeddedPhotoPicker(state, Modifier.fillMaxSize(), embeddedPhotoPickerFeatureInfo = info)
}
