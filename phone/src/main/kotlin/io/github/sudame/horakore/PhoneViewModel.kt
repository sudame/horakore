package io.github.sudame.horakore

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.UUID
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

    /** TV に映っている、このスマホの写真。 */
    var live by mutableStateOf<Uri?>(null)
        private set
    var sending by mutableStateOf<Uri?>(null)
        private set

    /** 最後に選ばれた写真。映すのに失敗したり、TV から消えたりしたら null に戻る。 */
    var selected by mutableStateOf<Uri?>(null)
        private set

    /** 失敗のお知らせ。次の操作まで出しておく。 */
    @get:StringRes
    var notice by mutableStateOf<Int?>(null)
        private set

    /** 送信中にタップされた、次に送る写真(最後の 1 枚だけ)。 */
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
        if (sending != null) return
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
        if (!status.mine) {
            live = null
            if (sending == null) selected = null
        }
    }

    private fun disconnected(error: IOException) {
        connection = if (error is HttpException && error.code == 403) Connection.NotPaired else Connection.Unreachable
    }

    /** 写真を TV に映す。続けて呼ばれたら、まだ送り始めていない写真はやめて、最後の写真だけを映す。 */
    fun send(uri: Uri) {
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
        sendJob = viewModelScope.launch {
            val jpeg = coroutineScope {
                // なぞって何枚も選ばれたときに、途中の写真を映さない。読み込みと並行して待つので、ほとんど遅れない。
                launch { delay(SETTLE_MILLIS) }
                prepare(uri)
            }
            uploading = true
            if (jpeg == null) {
                notice = R.string.error_unreadable
            } else {
                try {
                    val status = withContext(Dispatchers.IO) { client.show(tv, token, name, jpeg) }
                    live = uri
                    apply(status)
                } catch (e: IOException) {
                    if (e is HttpException && e.code == 415) {
                        notice = R.string.error_format
                    } else {
                        notice = R.string.error_connection
                        disconnected(e)
                    }
                }
            }
            version++
            sending = null
            uploading = false
            val next = queued
            queued = null
            if (next != null) send(next) else if (selected != live) selected = null
        }
    }

    /** 写真を読んで、TV に送る JPEG にする。読めなければ null。 */
    private suspend fun prepare(uri: Uri): ByteArray? {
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
                image?.let(::toJpeg)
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
    }
}
