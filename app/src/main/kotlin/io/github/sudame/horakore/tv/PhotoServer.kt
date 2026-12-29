package io.github.sudame.horakore.tv

import fi.iki.elonen.NanoHTTPD
import java.io.DataInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/** スマホが配っている動画。[rate] は 1 秒のコマ数、[profile] は `MediaCodecInfo.CodecProfileLevel` の値で、分からなければ null。 */
data class Video(val mime: String, val width: Int, val height: Int, val rate: Int?, val profile: Int?)

/** [Waiting] はスマホとの接続が切れてつなぎ直しているとき、[Failed] は形式のせいで再生できないとき。 */
enum class PlayState { Loading, Playing, Paused, Ended, Waiting, Failed }

/** 再生の様子。[position] と [duration] はミリ秒で、長さが分かるまで [duration] は 0。 */
data class Playback(val state: PlayState, val position: Long, val duration: Long)

/** 写真や動画を映す側。HTTP のスレッドから呼ばれる。 */
interface Screen {
    /** 映せたら true。画像として読めなければ false を返し、映っているものは変えない。 */
    fun show(image: ByteArray, name: String): Boolean

    /** そのまま再生できそうな形式か。 */
    fun canPlay(video: Video): Boolean

    /** [url] の動画の再生を始める。 */
    fun play(url: String, name: String)

    /** 動画が映っていなければ null。 */
    val playback: Playback?

    fun resume()

    fun pause()

    fun seekTo(position: Long)

    /** 映っている写真はそのままで、送った人の名前だけを変える。 */
    fun rename(name: String)

    fun clear()
}

/** スマホに配るアプリの中身。 */
class Apk(val stream: InputStream, val length: Long)

/**
 * スマホに Web ページを配り、送られた写真を [screen] に映す小さな Web サーバー。
 *
 * `/api/` への要求には次のヘッダーを付ける。
 * - `X-Key`: 合言葉
 * - `X-Client`: スマホごとに決めた英小文字と数字の ID(8〜40 文字)
 * - `X-Name`: TV に出す名前(省略可)。UTF-8 をパーセントエンコードしたもの
 *
 * 動画は受け取らず、`POST /api/video` で知らされたスマホの配信口から、再生しながら取りに行く。
 * 再生できない形式なら 415 を返すので、スマホが変換してからもう一度知らせる。
 *
 * 写真を返す口は持たない。[key] は QR コードに入れる合言葉で、知らない相手の要求はすべて断る。
 *
 * スマホ用アプリは QR コードの合言葉で `POST /api/pair` を呼び、変わらない合言葉 [token] を受け取る。
 * 次からは [token] を `X-Key` に付けるので、[key] が変わっても QR コードを読み直さずに済む。
 */
class PhotoServer(
    port: Int,
    private val key: String,
    private val token: String,
    private val page: String,
    private val apk: () -> Apk,
    private val screen: Screen,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : NanoHTTPD(port) {
    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val lock = Any()

    /** いま映っている写真や動画を送ったスマホ。何も映っていなければ null。 */
    private var owner: String? = null
    private var closed = false

    /** 最近ページを開いていたスマホの数。 */
    fun people(): Int {
        val limit = now() - PRESENCE_MS
        lastSeen.values.removeIf { it < limit }
        return lastSeen.size
    }

    /** TV 側の操作で写真を消す。 */
    fun clear() = synchronized(lock) {
        owner = null
        screen.clear()
    }

    /** 待ち受けをやめて写真を消す。受け取り途中だった写真も、このあと映ることはない。 */
    fun close() {
        stop()
        synchronized(lock) {
            closed = true
            clear()
        }
    }

    /** 応答は小さいので圧縮しない。NanoHTTPD の gzip は Deflater を閉じ忘れ、スマホの定期確認のたびに漏れる。 */
    override fun useGzipWhenAccepted(r: Response) = false

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri
        if (path == "/" && session.method == Method.GET) {
            return if (session.parameters["key"]?.firstOrNull() == key) {
                respond(Response.Status.OK, "text/html; charset=utf-8", page)
            } else {
                respond(Response.Status.FORBIDDEN, "text/html; charset=utf-8", EXPIRED_PAGE)
            }
        }
        if (path == "/app.apk" && session.method == Method.GET) {
            if (session.parameters["key"]?.firstOrNull() != key) return error(Response.Status.FORBIDDEN)
            val file = apk()
            return newFixedLengthResponse(Response.Status.OK, APK_TYPE, file.stream, file.length).apply {
                addHeader("Content-Disposition", "attachment; filename=\"horakore.apk\"")
                addHeader("Cache-Control", "no-store")
                addHeader("X-Content-Type-Options", "nosniff")
            }
        }
        if (path !in API_PATHS) return error(Response.Status.NOT_FOUND)
        val given = session.headers["x-key"]
        if (given != key && given != token) return error(Response.Status.FORBIDDEN)
        val client = session.headers["x-client"]
        if (client == null || !CLIENT_ID.matches(client)) return error(Response.Status.BAD_REQUEST)
        if (lastSeen.size < MAX_CLIENTS || lastSeen.containsKey(client)) lastSeen[client] = now()
        val name = displayName(session.headers["x-name"])
        // 映したあとで名前を変えても、次の要求が来たときに TV の表示へ反映する。
        synchronized(lock) { if (owner == client) screen.rename(name) }

        return when {
            path == "/api/status" && session.method == Method.GET -> status(client)
            path == "/api/pair" && session.method == Method.POST ->
                respond(Response.Status.OK, "application/json", """{"token":"$token"}""")
            path == "/api/photo" && session.method == Method.POST -> receive(session, client, name)
            path == "/api/photo" && session.method == Method.DELETE -> {
                // 消せるのは自分が送った写真だけ。ほかの人の写真に替わっていたら何もしない。
                synchronized(lock) { if (owner == client) clear() }
                status(client)
            }
            path == "/api/video" && session.method == Method.POST -> play(session, client, name)
            path == "/api/video/control" && session.method == Method.POST -> control(session, client)
            else -> error(Response.Status.METHOD_NOT_ALLOWED)
        }
    }

    /** 取りに行く先は、頼んできたスマホ自身に限る。ほかの宛先を指定されても従わない。 */
    private fun play(session: IHTTPSession, client: String, name: String): Response {
        fun text(name: String) = session.parameters[name]?.firstOrNull()
        fun number(name: String) = text(name)?.toIntOrNull()
        val port = number("port")?.takeIf { it in 1..65535 }
        val path = text("path")?.takeIf(VIDEO_PATH::matches)
        val mime = text("mime")?.takeIf(VIDEO_TYPE::matches)
        val width = number("width")?.takeIf { it > 0 }
        val height = number("height")?.takeIf { it > 0 }
        if (port == null || path == null || mime == null || width == null || height == null) {
            return error(Response.Status.BAD_REQUEST)
        }
        val video = Video(mime, width, height, number("rate")?.takeIf { it > 0 }, number("profile"))
        if (!screen.canPlay(video)) return error(Response.Status.UNSUPPORTED_MEDIA_TYPE)
        synchronized(lock) {
            if (closed) return error(Response.Status.SERVICE_UNAVAILABLE)
            screen.play("http://${session.remoteIpAddress}:$port/$path", name)
            owner = client
        }
        return status(client)
    }

    /** 操作できるのは、映っている動画を送ったスマホだけ。ほかの人の動画に替わっていたら何もしない。 */
    private fun control(session: IHTTPSession, client: String): Response {
        val position = session.parameters["position"]?.firstOrNull()?.toLongOrNull()
        val action: () -> Unit = when (session.parameters["action"]?.firstOrNull()) {
            "play" -> screen::resume
            "pause" -> screen::pause
            "seek" -> if (position != null) ({ screen.seekTo(position) }) else return error(Response.Status.BAD_REQUEST)
            else -> return error(Response.Status.BAD_REQUEST)
        }
        synchronized(lock) { if (owner == client && screen.playback != null) action() }
        return status(client)
    }

    private fun receive(session: IHTTPSession, client: String, name: String): Response {
        val length = session.headers["content-length"]?.toIntOrNull()
        if (length == null || length <= 0) return error(Response.Status.BAD_REQUEST)
        if (length > MAX_BYTES) return error(Response.Status.PAYLOAD_TOO_LARGE)
        val image = ByteArray(length)
        DataInputStream(session.inputStream).readFully(image)
        // 展開はメモリを使うので 1 枚ずつ行う。
        val shown = synchronized(lock) {
            if (closed) return error(Response.Status.SERVICE_UNAVAILABLE)
            screen.show(image, name).also { if (it) owner = client }
        }
        return if (shown) status(client) else error(Response.Status.UNSUPPORTED_MEDIA_TYPE)
    }

    private fun status(client: String): Response {
        val (mine, playback) = synchronized(lock) { (owner == client) to screen.playback }
        val video = if (!mine || playback == null) "" else playback.run {
            ""","video":{"state":"${state.name.lowercase()}","position":$position,"duration":$duration}"""
        }
        return respond(Response.Status.OK, "application/json", """{"mine":$mine,"people":${people()}$video}""")
    }

    private fun displayName(header: String?): String {
        val name = try {
            URLDecoder.decode(header.orEmpty(), "UTF-8")
        } catch (_: IllegalArgumentException) {
            return ""
        }
        val oneLine = name.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim()
        val end = oneLine.offsetByCodePoints(0, minOf(MAX_NAME, oneLine.codePointCount(0, oneLine.length)))
        return oneLine.substring(0, end)
    }

    private fun respond(status: Response.Status, type: String, body: String) =
        newFixedLengthResponse(status, type, body).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("X-Content-Type-Options", "nosniff")
        }

    /** 本文を読まずに断ることがあるので、続きを次の要求と取り違えないように接続を切る。 */
    private fun error(status: Response.Status) =
        respond(status, "text/plain", status.description).apply { closeConnection(true) }

    companion object {
        const val MAX_BYTES = 20 * 1024 * 1024
        const val PRESENCE_MS = 10_000L
        const val MAX_NAME = 20
        private const val MAX_CLIENTS = 100
        private const val APK_TYPE = "application/vnd.android.package-archive"
        private val API_PATHS = setOf("/api/status", "/api/photo", "/api/pair", "/api/video", "/api/video/control")
        private val VIDEO_PATH = Regex("[a-z0-9]{16,64}")
        private val VIDEO_TYPE = Regex("video/[a-zA-Z0-9.+-]{1,40}")
        private val CLIENT_ID = Regex("[a-z0-9]{8,40}")
        private const val EXPIRED_PAGE =
            "<!doctype html><html lang=\"ja\"><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width\"><title>ほらこれ</title>" +
                "<p style=\"font:18px sans-serif;margin:3em 1.5em\">TV に出ている QR コードを読み直してください。</p>"
    }
}
