package io.github.sudame.horakore

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Connection {
    /** まだ QR コードを読んでいないか、TV が合言葉を忘れた。 */
    data object NotPaired : Connection
    data object Connecting : Connection
    data class Connected(val people: Int) : Connection
    data object Unreachable : Connection
}

class PhoneViewModel(app: Application) : AndroidViewModel(app) {
    private val saved = app.getSharedPreferences("phone", Context.MODE_PRIVATE)

    /** 写真の ID ごとの、EXIF から読んだ撮影日時。 */
    private val takenTimes = app.getSharedPreferences("taken", Context.MODE_PRIVATE)
    private val client = TvClient(
        saved.getString("client", null)
            ?: UUID.randomUUID().toString().replace("-", "").also { saved.edit { putString("client", it) } },
    )
    private var tv: Tv? = saved.getString("host", null)?.let { Tv(it, saved.getInt("port", 8080)) }
    private var token: String? = saved.getString("token", null)

    var name by mutableStateOf(saved.getString("name", null).orEmpty())
        private set
    var connection by mutableStateOf(if (token == null) Connection.NotPaired else Connection.Connecting)
        private set

    /** null は読み込み中。 */
    var gallery by mutableStateOf<Gallery?>(null)
        private set

    /** TV に映っている、このスマホの写真か動画。 */
    var live by mutableStateOf<Uri?>(null)
        private set
    var sending by mutableStateOf<Uri?>(null)
        private set

    /** 送る前にしていること。[progress] は変換の進み具合(0〜100)で、変換中でなければ null。 */
    @get:StringRes
    var step by mutableStateOf<Int?>(null)
        private set
    var progress by mutableStateOf<Int?>(null)
        private set

    /** TV に映っている、このスマホの動画の様子。 */
    var playback by mutableStateOf<Playback?>(null)
        private set

    /** TV に映っている、このスマホの写真の番号。拡大を知らない古い TV アプリでは、写真が映っていても null。 */
    private var photo by mutableStateOf<Int?>(null)
    val canZoom get() = photo != null && live != null && connection is Connection.Connected

    /** 拡大の様子。拡大の画面を開いていなければ null。 */
    var zoom by mutableStateOf<Zoom?>(null)
        private set

    /** 拡大の画面に出す写真。読み込み中は null。 */
    var preview by mutableStateOf<Bitmap?>(null)
        private set

    /** 映っている写真を回した回数。拡大の画面を閉じても、写真が替わるまで向きは残る。 */
    private var turn = 0
    private var previewJob: Job? = null

    /** 細かい画像を送り終えた写真の番号。 */
    private var refined: Int? = null

    /** 次に TV に知らせる写真の番号と拡大。古いものは送らず、最後のものだけを送る。 */
    private var wantedZoom: Pair<Int, Zoom>? = null
    private var telling = false

    /** TV に配っている動画。 */
    private var stream: VideoStream? = null

    /** [stream] は、変換したあとのものか。 */
    private var converted = false
    private var videoWatch: Job? = null

    /** 準備している動画の数。乗り換えた瞬間は、やめた分の片付けと重なって 2 になる。 */
    private var preparing = 0
    private var keeping = false
    private var lastPlaying = 0L

    /** 最後に選ばれた写真か動画。映すのに失敗したり、TV から消えたりしたら null に戻る。 */
    var selected by mutableStateOf<Uri?>(null)
        private set

    /** 失敗のお知らせ。次の操作まで出しておく。 */
    @get:StringRes
    var notice by mutableStateOf<Int?>(null)
        private set

    /** 送信中にタップされた、次に送る写真か動画(最後の 1 枚だけ)。 */
    private var queued: Uri? = null
    private var sendJob: Job? = null

    /** TV への送信が始まったか。始まる前なら、ほかの写真に乗り換えられる。 */
    private var uploading = false

    /** Android の写真選択画面を開けなかったか。次にアプリを起動するまで、本体の一覧で代わりをする。 */
    var pickerFailed by mutableStateOf(false)
        private set

    /** 送信や消去をまたいだ古い返事で、表示を巻き戻さないための番号。 */
    private var version = 0

    /** 前回見ていたところの写真の撮影日時。一番上を見ていたら null。 */
    var lastSeen: Long?
        get() = saved.getLong("lastSeen", 0).takeIf { it != 0L }
        set(value) = saved.edit { putLong("lastSeen", value ?: 0) }

    fun pickerUnavailable() {
        pickerFailed = true
    }

    fun rename(value: String) {
        name = value.trim()
        saved.edit { putString("name", name) }
    }

    /** 一覧を先に出し、撮影日時の疑わしい写真があれば、EXIF で確かめてから並べ直す。 */
    suspend fun loadGallery() {
        val unsure = refreshGallery()
        if (unsure.isEmpty()) return
        // 1 枚ずつファイルを開くので、初回は時間がかかる。すぐ目に入る新しい写真を先に直す。
        readTimes(unsure.take(FIRST_BATCH))
        refreshGallery()
        if (unsure.size <= FIRST_BATCH) return
        // 途中でアプリを離れても続きから始められるように、区切って保存する。
        for (ids in unsure.drop(FIRST_BATCH).chunked(500)) readTimes(ids)
        refreshGallery()
    }

    /** 一覧を読み直す。EXIF で確かめたい写真の ID を返す。 */
    private suspend fun refreshGallery(): List<Long> {
        val (next, unsure) = withContext(Dispatchers.IO) {
            val loaded = loadPhotos(getApplication<Application>().contentResolver, knownTaken())
            Gallery(loaded.photos) to loaded.unsure
        }
        gallery = next
        return unsure
    }

    private suspend fun readTimes(ids: List<Long>) = withContext(Dispatchers.IO.limitedParallelism(4)) {
        val resolver = getApplication<Application>().contentResolver
        val found = ids.map { id -> async { readTaken(resolver, id)?.let { id to it } } }.awaitAll().filterNotNull()
        takenTimes.edit { for ((id, time) in found) putLong(id.toString(), time) }
    }

    private fun knownTaken(): Map<Long, Long> =
        takenTimes.all.entries.associate { (id, time) -> id.toLong() to time as Long }

    fun pair(link: String) {
        val pairing = Pairing.parse(link)
        if (pairing == null) {
            notice = R.string.error_pairing
            return
        }
        notice = null
        version++
        connection = Connection.Connecting
        viewModelScope.launch {
            try {
                val issued = withContext(Dispatchers.IO) { client.pair(pairing.tv, pairing.key, name) }
                token = issued
                saved.edit { putString("token", issued) }
                moveTo(pairing.tv)
                refresh()
            } catch (_: IOException) {
                notice = R.string.error_pairing
                connection = if (token == null) Connection.NotPaired else Connection.Unreachable
            }
        }
    }

    /** 画面が見えている間、TV とのつながりを確かめ続ける。 */
    suspend fun watch() = coroutineScope {
        var finder: Job? = null
        while (true) {
            refresh()
            if (connection == Connection.Unreachable) {
                // TV の IP アドレスが変わったのかもしれないので探す。見つかった住所は次の確認で試す。
                if (finder?.isActive != true) finder = launch { findTvs(getApplication()).collect(::moveTo) }
            } else {
                finder?.cancel()
                finder = null
            }
            delay(2_000)
        }
    }

    private suspend fun refresh() {
        val tv = tv ?: return
        val token = token ?: return
        if (uploading) return
        val started = version
        try {
            val status = withContext(Dispatchers.IO) { client.status(tv, token, name) }
            if (started == version) apply(status)
        } catch (e: IOException) {
            if (started == version) disconnected(e)
        }
    }

    private fun moveTo(found: Tv) {
        tv = found
        saved.edit { putString("host", found.host).putInt("port", found.port) }
    }

    private fun apply(status: Status) {
        connection = Connection.Connected(status.people)
        playback = status.video
        // 別の写真に替わったり、消えたりしたら、TV の拡大も終わっている。
        if (photo != status.photo) {
            leaveZoom()
            turn = 0
        }
        photo = status.photo
        if (!status.mine) {
            live = null
            closeVideo()
            if (sending == null) selected = null
        }
        if (status.video?.failed == true && sending == null) retryFailed()
    }

    /** TV が再生を始めてから、形式のせいで止まったとき。変換していなければ、変換してやり直す。 */
    private fun retryFailed() {
        val uri = live ?: return
        if (converted) {
            clear()
            notice = R.string.error_video_format
        } else {
            send(uri, convertFirst = true)
        }
    }

    private fun disconnected(error: IOException) {
        connection = if (error is HttpException && error.code == 403) Connection.NotPaired else Connection.Unreachable
    }

    /** 写真か動画を TV に映す。続けて呼ばれたら、まだ送り始めていないものはやめて、最後のものだけを映す。 */
    fun send(uri: Uri) = send(uri, convertFirst = false)

    private fun send(uri: Uri, convertFirst: Boolean) {
        notice = null
        val tv = tv
        val token = token
        if (tv == null || token == null) {
            selected = null
            notice = R.string.not_paired
            return
        }
        selected = uri
        if (uploading) {
            queued = uri
            return
        }
        sendJob?.cancel()
        version++
        sending = uri
        step = null
        progress = null
        sendJob = viewModelScope.launch {
            val problem = if (isVideo(uri)) sendVideo(tv, token, uri, convertFirst) else sendPhoto(tv, token, uri)
            if (problem != null) notice = problem
            step = null
            progress = null
            version++
            sending = null
            uploading = false
            val next = queued
            queued = null
            if (next != null) send(next) else if (selected != live) selected = null
        }
    }

    private suspend fun isVideo(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        getApplication<Application>().contentResolver.getType(uri)?.startsWith("video/") == true
    }

    /** 失敗したら、お知らせの文を返す。 */
    private suspend fun sendPhoto(tv: Tv, token: String, uri: Uri): Int? {
        val jpeg = coroutineScope {
            // なぞって何枚も選ばれたときに、途中の写真を映さない。読み込みと並行して待つので、ほとんど遅れない。
            launch { delay(SETTLE_MILLIS) }
            open(uri, ::decodeForScreen)?.let { withContext(Dispatchers.Default) { it.toJpeg() } }
        }
        startUpload()
        if (jpeg == null) return R.string.error_unreadable
        return try {
            val status = withContext(Dispatchers.IO) { client.show(tv, token, name, jpeg) }
            closeVideo()
            live = uri
            apply(status)
            null
        } catch (e: IOException) {
            if (e is HttpException && e.code == 415) return R.string.error_format
            disconnected(e)
            R.string.error_connection
        }
    }

    private fun startUpload() {
        version++
        uploading = true
    }

    /**
     * 動画を配り始めて、TV に再生を頼む。TV が再生できない形式なら、変換してから頼み直す。
     * [convertFirst] は、一度頼んでだめだった動画のとき。失敗したら、お知らせの文を返す。
     */
    private suspend fun sendVideo(tv: Tv, token: String, uri: Uri, convertFirst: Boolean): Int? {
        val app = getApplication<Application>()
        val folder = File(app.cacheDir, "video")
        val copy = File(folder, "${UUID.randomUUID()}.copy")
        val unfinished = File(folder, "${UUID.randomUUID()}.part")
        preparing++
        try {
            delay(SETTLE_MILLIS)
            step = R.string.preparing_video
            updateKeeper()
            withContext(Dispatchers.IO) { folder.mkdirs() }
            val source = openVideo(app.contentResolver, uri, copy)
            val size = source.size
            val info = try {
                withContext(Dispatchers.IO) { inspect(source) }
            } catch (e: Exception) {
                source.close()
                throw e
            }
            if (convertFirst) source.close() else if (offer(tv, token, uri, source, info, false)) return null
            // 頼んでいる間に、消されたり、別のものが選ばれたりした。
            if (selected != uri) return null

            step = R.string.converting
            val result = File(folder, "${UUID.nameUUIDFromBytes("$uri $size".toByteArray())}.mp4")
            if (!result.exists()) {
                val input = if (copy.exists()) Uri.fromFile(copy) else uri
                try {
                    convert(app, input, info, unfinished) { progress = it }
                } catch (e: IOException) {
                    Log.w(TAG, "$info を変換できない", e)
                    return R.string.error_convert
                }
                withContext(Dispatchers.IO) {
                    unfinished.renameTo(result)
                    trim(folder)
                }
            }
            progress = null
            step = R.string.preparing_video
            val (ready, readyInfo) = withContext(Dispatchers.IO) { openFile(result).let { it to inspect(it) } }
            return if (offer(tv, token, uri, ready, readyInfo, true)) null else R.string.error_video_format
        } catch (e: HttpException) {
            // 動画を知らない古い TV アプリは 404 を返す。
            if (e.code == 404) return R.string.error_old_tv
            disconnected(e)
            return R.string.error_connection
        } catch (e: ConnectionException) {
            disconnected(e)
            return R.string.error_connection
        } catch (e: IOException) {
            Log.w(TAG, "動画を開けない", e)
            return R.string.error_unreadable
        } catch (e: SecurityException) {
            Log.w(TAG, "動画を開けない", e)
            return R.string.error_unreadable
        } finally {
            // 配っている途中でも、開いてあるファイルは消しても読める。
            copy.delete()
            unfinished.delete()
            preparing--
            updateKeeper()
        }
    }

    private class ConnectionException(cause: IOException) : IOException(cause)

    /** [source] を配って再生を頼む。形式を理由に断られたら false。 */
    private suspend fun offer(
        tv: Tv,
        token: String,
        uri: Uri,
        source: FileSource,
        info: VideoInfo,
        converted: Boolean,
    ): Boolean {
        val next = VideoStream(source, info.mime, tv.host)
        var accepted = false
        try {
            startUpload()
            val status = withContext(Dispatchers.IO) {
                next.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                client.play(tv, token, name, next, info)
            }
            accepted = true
            closeVideo()
            stream = next
            this.converted = converted
            live = uri
            lastPlaying = SystemClock.elapsedRealtime()
            apply(status)
            watchVideo()
            return true
        } catch (e: HttpException) {
            if (e.code != 415) throw e
            uploading = false
            return false
        } catch (e: IOException) {
            throw ConnectionException(e)
        } finally {
            if (!accepted) thread { next.close() }
        }
    }

    /** 変換した動画は、もう一度映すときのために、新しいものだけ残す。 */
    private fun trim(folder: File) {
        val files = folder.listFiles { file -> file.extension == "mp4" }.orEmpty()
        files.sortedByDescending(File::lastModified).drop(KEPT_VIDEOS).forEach(File::delete)
    }

    /** 動画を配っている間は、画面が見えていなくても TV の様子を確かめる。 */
    private fun watchVideo() {
        videoWatch?.cancel()
        videoWatch = viewModelScope.launch {
            while (stream != null) {
                delay(1_000)
                refresh()
                if (connection is Connection.Connected && playback?.stopped == false) {
                    lastPlaying = SystemClock.elapsedRealtime()
                }
                updateKeeper()
            }
        }
    }

    private fun closeVideo() {
        val old = stream ?: return
        stream = null
        playback = null
        thread { old.close() }
        updateKeeper()
    }

    /** 止めたまま忘れられた動画のために、電池を使い続けない。 */
    private fun updateKeeper() {
        val idle = SystemClock.elapsedRealtime() - lastPlaying > IDLE_MILLIS
        val needed = preparing > 0 || (stream != null && !idle)
        if (needed && !keeping) {
            keeping = VideoKeeper.start(getApplication())
        } else if (!needed && keeping) {
            VideoKeeper.stop(getApplication())
            keeping = false
        }
    }

    /** 拡大の画面を開く。画面用の画像を広げると粗いので、細かい画像を TV に送り足す。 */
    fun openZoom() {
        val uri = live ?: return
        val number = photo ?: return
        val tv = tv ?: return
        val token = token ?: return
        notice = null
        zoom = Zoom.Whole.copy(turn = turn)
        previewJob = viewModelScope.launch {
            val bitmap = open(uri, ::decodeDetail)
            if (bitmap == null) {
                leaveZoom()
                notice = R.string.error_unreadable
                return@launch
            }
            preview = bitmap
            if (refined == number) return@launch
            try {
                val jpeg = withContext(Dispatchers.Default) { bitmap.toJpeg() }
                withContext(Dispatchers.IO) { client.refine(tv, token, name, number, jpeg) }
                refined = number
            } catch (e: IOException) {
                // 粗いままでも拡大はできる。次に開いたときに送り直す。
                Log.w(TAG, "細かい画像を送れない", e)
            }
        }
    }

    fun moveZoom(pinch: Pinch, photo: Size, frame: Size) {
        val now = zoom ?: return
        showZoom(now.move(pinch, photo.width to photo.height, frame.width to frame.height))
    }

    fun resetZoom() {
        zoom?.let { showZoom(it.whole()) }
    }

    /** 時計回りに 90 度回す。拡大の画面を開いていなくても使える。 */
    fun turnPhoto() = showZoom(Zoom.Whole.copy(turn = turn).turned())

    /** 拡大の画面を閉じて、TV を全体の表示に戻す。向きは残す。 */
    fun closeZoom() {
        if (zoom?.scale != 1f) resetZoom()
        leaveZoom()
    }

    private fun leaveZoom() {
        previewJob?.cancel()
        zoom = null
        preview = null
    }

    private fun showZoom(next: Zoom) {
        val number = photo ?: return
        if (zoom != null) zoom = next
        turn = next.turn
        wantedZoom = number to next
        if (telling) return
        telling = true
        viewModelScope.launch {
            while (true) {
                val (target, view) = wantedZoom ?: break
                wantedZoom = null
                val tv = tv ?: break
                val token = token ?: break
                val started = version
                try {
                    val status = withContext(Dispatchers.IO) { client.zoom(tv, token, name, target, view) }
                    if (started == version) apply(status)
                } catch (e: IOException) {
                    if (started == version) disconnected(e)
                }
            }
            telling = false
        }
    }

    fun play() = control("play")

    fun pause() = control("pause")

    fun seekTo(position: Long) = control("seek", position)

    private fun control(action: String, position: Long = 0) {
        val tv = tv ?: return
        val token = token ?: return
        version++
        val started = version
        viewModelScope.launch {
            try {
                val status = withContext(Dispatchers.IO) { client.control(tv, token, name, action, position) }
                if (started == version) apply(status)
            } catch (e: IOException) {
                if (started == version) disconnected(e)
            }
        }
    }

    /** 準備や変換をやめる。TV に映っているものは変えない。 */
    fun cancelSending() {
        if (sending == null || uploading) return
        sendJob?.cancel()
        version++
        sending = null
        selected = live
    }

    override fun onCleared() {
        val tv = tv
        val token = token
        val old = stream ?: return
        stream = null
        VideoKeeper.stop(getApplication())
        thread {
            try {
                if (tv != null && token != null) client.clear(tv, token, name)
            } catch (e: IOException) {
                Log.w(TAG, "TV から消せない", e)
            }
            old.close()
        }
    }

    /** 写真を読んで [decode] で開く。読めなければ null。 */
    private suspend fun open(uri: Uri, decode: (ByteArray) -> Bitmap): Bitmap? {
        val image = withContext(Dispatchers.IO) {
            try {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
        return withContext(Dispatchers.Default) {
            try {
                image?.let(decode)
            } catch (_: IOException) {
                null
            }
        }
    }

    fun clear() {
        val tv = tv ?: return
        val token = token ?: return
        notice = null
        selected = null
        queued = null
        version++
        val upload = sendJob?.takeIf { uploading }
        if (upload == null) {
            sendJob?.cancel()
            sending = null
        }
        viewModelScope.launch {
            // 送っている途中の写真は、映ってから消す。
            upload?.join()
            // 待っている間に次の写真が選ばれたら、そちらに置き換わる。
            if (sending != null) return@launch
            val started = version
            try {
                val status = withContext(Dispatchers.IO) { client.clear(tv, token, name) }
                if (started == version) {
                    version++
                    apply(status)
                }
            } catch (e: IOException) {
                if (started == version) {
                    notice = R.string.error_clear
                    disconnected(e)
                }
            }
        }
    }

    private companion object {
        const val FIRST_BATCH = 100
        const val SETTLE_MILLIS = 250L
        const val KEPT_VIDEOS = 3
        const val IDLE_MILLIS = 10 * 60 * 1000L
        const val TAG = "PhoneViewModel"
    }
}
