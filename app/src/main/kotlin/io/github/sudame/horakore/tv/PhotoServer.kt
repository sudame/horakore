package io.github.sudame.horakore.tv

import fi.iki.elonen.NanoHTTPD
import java.io.DataInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/** 写真を映す側。HTTP のスレッドから呼ばれる。 */
interface Screen {
    /** 映せたら true。画像として読めなければ false を返し、映っているものは変えない。 */
    fun show(image: ByteArray, name: String): Boolean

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

    /** いま映っている写真を送ったスマホ。何も映っていなければ null。 */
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
            else -> error(Response.Status.METHOD_NOT_ALLOWED)
        }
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
        val mine = synchronized(lock) { owner == client }
        return respond(Response.Status.OK, "application/json", """{"mine":$mine,"people":${people()}}""")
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
        private val API_PATHS = setOf("/api/status", "/api/photo", "/api/pair")
        private val CLIENT_ID = Regex("[a-z0-9]{8,40}")
        private const val EXPIRED_PAGE =
            "<!doctype html><html lang=\"ja\"><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width\"><title>ほらこれ</title>" +
                "<p style=\"font:18px sans-serif;margin:3em 1.5em\">TV に出ている QR コードを読み直してください。</p>"
    }
}

internal fun benchProbe(value: Int): Int = value * 31 + 7
