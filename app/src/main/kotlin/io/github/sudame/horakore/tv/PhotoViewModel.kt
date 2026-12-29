package io.github.sudame.horakore.tv

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.net.Inet4Address
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlin.math.sqrt

/** 映っている写真。拡大の様子は写真ごとに持つので、別の写真に替わると全体の表示から始まる。 */
class ShownPhoto(bitmap: Bitmap) {
    var bitmap by mutableStateOf(bitmap)
    var zoom by mutableStateOf(Zoom.Whole)
        private set

    /** これまでに回した回数。270 度から 0 度へも、逆に戻らず時計回りに続けて回して見せるために、4 で戻さずに数える。 */
    var turns by mutableIntStateOf(0)
        private set

    fun show(next: Zoom) {
        turns += (next.turn - zoom.turn).mod(4)
        zoom = next
    }
}

/** 写真も動画の先読みも、ここ(メモリ)にだけ置く。画面を離れると [stop] で消える。 */
class PhotoViewModel(app: Application) : AndroidViewModel(app), Screen {
    var photo by mutableStateOf<ShownPhoto?>(null)
        private set

    /** 映っている動画の様子。動画が映っていなければ null。写真とは同時に映さない。 */
    override var playback by mutableStateOf<Playback?>(null)
        private set
    private val playbackLock = Any()
    val video = VideoPlayer(app, viewModelScope, onChange = ::report, onLost = ::clearPhoto)

    /** HTTP のスレッドから、プレーヤーを頼んだ順に動かす。 */
    private val main = Handler(Looper.getMainLooper())

    /** 映っている写真を送った人の名前。設定していなければ空。 */
    var senderName by mutableStateOf("")
        private set
    var serverFailed by mutableStateOf(false)
        private set
    private var address by mutableStateOf<String?>(null)
    private var port by mutableStateOf<Int?>(null)

    /** スマホで開く URL。Wi-Fi やサーバーの準備ができていなければ null。 */
    val url: String?
        get() = address?.let { a -> port?.let { p -> "http://$a:$p/?key=$key" } }

    // 手で打てる長さにしつつ、紛らわしい文字(0 と o、1 と l など)は使わない。
    private val key = randomKey(10)

    /** 一度つないだスマホ用アプリに渡す合言葉。次からの自動接続に使うので、保存して使い続ける。 */
    private val token = app.getSharedPreferences("server", Context.MODE_PRIVATE).let { saved ->
        saved.getString("token", null) ?: randomKey(32).also { saved.edit { putString("token", it) } }
    }
    private val page by lazy { app.assets.open("index.html").bufferedReader().use { it.readText() } }
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val nsd = app.getSystemService(NsdManager::class.java)
    private var server: PhotoServer? = null

    /** 知らせに失敗しても、スマホは前回の住所か QR コードでつながる。 */
    private val nsdListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
            Log.w(TAG, "ネットワークに TV を知らせられない: $code")
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            address = properties.linkAddresses.map { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }

        override fun onLost(network: Network) {
            address = null
        }
    }

    fun start() {
        if (server != null) return
        connectivity.registerDefaultNetworkCallback(networkCallback)
        // いつものポートがふさがっていたら、空いているところ(0)を使う。
        server = listOf(8080, 8081, 0).firstNotNullOfOrNull { candidate ->
            val next = PhotoServer(candidate, key, token, page, ::openApk, this)
            try {
                next.start()
                next
            } catch (e: IOException) {
                Log.w(TAG, "ポート $candidate で待ち受けられない", e)
                next.stop()
                null
            }
        }
        port = server?.listeningPort
        serverFailed = server == null
        val running = server
        if (running == null) {
            connectivity.unregisterNetworkCallback(networkCallback)
            return
        }
        // IP アドレスが変わっても、スマホ用アプリが TV を見つけられるようにする。
        val info = NsdServiceInfo().apply {
            serviceName = "horakore"
            serviceType = "_horakore._tcp"
            port = running.listeningPort
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener)
    }

    fun stop() {
        val running = server ?: return
        server = null
        port = null
        address = null
        connectivity.unregisterNetworkCallback(networkCallback)
        nsd.unregisterService(nsdListener)
        running.close()
    }

    private fun openApk(): Apk {
        val file = getApplication<Application>().assets.openFd("phone.apk")
        return Apk(file.createInputStream(), file.length)
    }

    private fun randomKey(length: Int): String {
        val random = SecureRandom()
        return String(CharArray(length) { KEY_CHARS[random.nextInt(KEY_CHARS.length)] })
    }

    fun people(): Int = server?.people() ?: 0

    fun clearPhoto() {
        server?.clear()
    }

    override fun show(image: ByteArray, name: String): Boolean {
        val decoded = decode(image) { width, height -> minOf(MAX_WIDTH / width, MAX_HEIGHT / height) } ?: return false
        closeVideo()
        photo = ShownPhoto(decoded)
        senderName = name
        return true
    }

    override fun prepareDetail(image: ByteArray): (() -> Unit)? {
        val decoded = decode(image) { width, height ->
            minOf(DETAIL_SIDE / maxOf(width, height), sqrt(DETAIL_PIXELS / (width.toFloat() * height)))
        } ?: return null
        return { photo?.bitmap = decoded }
    }

    override fun zoom(zoom: Zoom) {
        photo?.show(zoom)
    }

    /** [scale] は、画像の幅と高さから縮小の割合を決める。1 を超えても拡大はしない。画像として読めなければ null。 */
    private fun decode(image: ByteArray, scale: (Int, Int) -> Float): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(image))) { decoder, info, _ ->
            val (width, height) = info.size.run { width to height }
            val ratio = scale(width, height).coerceAtMost(1f)
            decoder.setTargetSize(
                (width * ratio).toInt().coerceAtLeast(1),
                (height * ratio).toInt().coerceAtLeast(1),
            )
        }
    } catch (e: IOException) {
        Log.w(TAG, "画像として読めない", e)
        null
    }

    override fun canPlay(video: Video) = canDecode(video).also { Log.i(TAG, "$video をそのまま再生: $it") }

    override fun play(url: String, name: String) {
        synchronized(playbackLock) { playback = Playback(PlayState.Loading, 0, 0) }
        photo = null
        senderName = name
        main.post { video.open(url) }
    }

    private fun closeVideo() {
        synchronized(playbackLock) { playback = null }
        main.post(video::close)
    }

    /** HTTP のスレッドが消したあと、プレーヤーが閉じる前に届いた様子で、動画を映し直さない。 */
    private fun report(next: Playback) = synchronized(playbackLock) { if (playback != null) playback = next }

    override fun resume() {
        main.post(video::play)
    }

    override fun pause() {
        main.post(video::pause)
    }

    override fun seekTo(position: Long) {
        main.post { video.seekTo(position) }
    }

    override fun rename(name: String) {
        senderName = name
    }

    override fun clear() {
        closeVideo()
        photo = null
        senderName = ""
    }

    override fun onCleared() = stop()

    private companion object {
        const val TAG = "PhotoViewModel"
        const val KEY_CHARS = "abcdefghjkmnpqrstuvwxyz23456789"
        const val MAX_WIDTH = 1920f
        const val MAX_HEIGHT = 1080f

        // 拡大用の画像の上限。TV のメモリは小さいので、1 枚で約 32MB に抑える。
        const val DETAIL_PIXELS = 8_000_000f
        const val DETAIL_SIDE = 4096f
    }
}
