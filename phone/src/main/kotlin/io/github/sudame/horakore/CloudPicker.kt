package io.github.sudame.horakore

import android.content.res.Configuration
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
 * 印は、最後に選んだ 1 枚だけに残す。選べる枚数を 1 枚にすると、新しい版では別の写真のタップで印が入れ替わるが、
 * 古い版ではタップが断られる。古い版では枚数を限らず、別の写真が選ばれたら前の印をアプリから外す。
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
    // 外した印が state.selectedMedia に残っていても、同じ写真がまた選ばれたことに気づくための番号。
    var taps by remember { mutableIntStateOf(0) }
    val state = rememberEmbeddedPhotoPickerState(
        initialExpandedValue = true,
        initialMediaSelection = setOfNotNull(model.selected),
        onError = onError,
        onUriPermissionGranted = { uris ->
            taps++
            // なぞって選ぶと、何枚もまとめて届くことがある。
            uris.lastOrNull()?.takeIf { it != model.selected }?.let(model::send)
        },
        // アプリから前の印を外したときにも届くので、いまの写真の印が外されたときだけ TV から消す。
        onUriPermissionRevoked = { uris -> if (model.selected in uris) model.clear() },
    )

    LaunchedEffect(taps, model.selected, state.selectedMedia, state.surfacePackage) {
        val others = state.selectedMedia - setOfNotNull(model.selected)
        if (state.surfacePackage != null && others.isNotEmpty()) {
            try {
                state.deselectUris(others.toList())
            } catch (e: IllegalStateException) {
                Log.w(TAG, "印を外す前に写真選択画面が閉じた", e)
            }
        }
    }

    val info = remember {
        EmbeddedPhotoPickerFeatureInfo.Builder()
            .setMimeTypes(listOf("image/*", "video/*"))
            .setThemeNightMode(Configuration.UI_MODE_NIGHT_YES)
            .setAccentColor(0xFFFFC857)
            .apply { if (canSelectSingle()) selectSingle() }
            .build()
    }
    EmbeddedPhotoPicker(state, Modifier.fillMaxSize(), embeddedPhotoPickerFeatureInfo = info)
}

@ChecksSdkIntAtLeast(api = 23, extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun canSelectSingle(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 23

/** 1 枚だけ選べるようにして、印が付いている間に出る「Done」の帯を出さない。古い版には、帯を消す方法がない。 */
@RequiresExtension(extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, version = 23)
private fun EmbeddedPhotoPickerFeatureInfo.Builder.selectSingle() {
    setMaxSelectionLimit(1)
    setEmbeddedUiCustomizationParams(
        EmbeddedPhotoPickerUiCustomizationParams.Builder().setSelectionBarVisibleInExpandedMode(false).build(),
    )
}
