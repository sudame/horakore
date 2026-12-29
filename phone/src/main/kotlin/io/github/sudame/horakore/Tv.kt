package io.github.sudame.horakore

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
import org.json.JSONException
import org.json.JSONObject

/** 家のネットワークにいる TV の住所。 */
data class Tv(val host: String, val port: Int)

/** TV のページの「アプリで開く」が渡す、TV の住所と QR コードの合言葉。 */
data class Pairing(val tv: Tv, val key: String) {
    companion object {
        /**
         * `horakore://pair?host=192.168.1.5&port=8080&key=…` を読む。
         * リンクはどの Web ページからでも開けるので、写真を家の外へ送らせないように、家の中の住所だけを受け付ける。
         */
        fun parse(link: String): Pairing? {
            val uri = try {
                URI(link)
            } catch (_: URISyntaxException) {
                return null
            }
            if (uri.scheme != "horakore" || uri.host != "pair") return null
            val query = uri.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val host = query["host"]?.takeIf(::isPrivateIpv4) ?: return null
            val port = query["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val key = query["key"]?.takeIf { KEY.matches(it) } ?: return null
            return Pairing(Tv(host, port), key)
        }

        private val KEY = Regex("[a-z0-9]{1,64}")
    }
}

fun isPrivateIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { part -> part.length !in 1..3 || part.any { it !in '0'..'9' } }) return false
    val (a, b) = parts.map { it.toInt() }.also { numbers -> if (numbers.any { it > 255 }) return false }
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
}

/** TV での動画の再生の様子。[position] と [duration] はミリ秒。[state] は TV アプリの PlayState を小文字にしたもの。 */
data class Playback(val state: String, val position: Long, val duration: Long) {
    val stopped get() = state == "paused" || state == "ended"
    val failed get() = state == "failed"
}

/** [photo] は TV が付けた写真の番号、[video] は再生の様子。それぞれ、このスマホの写真か動画が映っているときだけ入る。 */
data class Status(val mine: Boolean, val people: Int, val photo: Int? = null, val video: Playback? = null)

class HttpException(val code: Int) : IOException("HTTP $code")

/** TV アプリの受け口(PhotoServer.kt)を呼ぶ。通信が終わるまで戻らないので、メインスレッドからは呼ばない。 */
class TvClient(private val clientId: String) {
    /** QR コードの合言葉を、次からも使える合言葉に引き換える。 */
    fun pair(tv: Tv, key: String, name: String): String =
        json(request(tv, key, name, "POST", "/api/pair", ByteArray(0))) { getString("token") }

    fun status(tv: Tv, key: String, name: String): Status = status(request(tv, key, name, "GET", "/api/status"))

    fun show(tv: Tv, key: String, name: String, jpeg: ByteArray): Status =
        status(request(tv, key, name, "POST", "/api/photo", jpeg))

    /** 映っている写真 [photo] を、拡大しても粗くならない細かい画像に差し替える。 */
    fun refine(tv: Tv, key: String, name: String, photo: Int, jpeg: ByteArray): Status =
        status(request(tv, key, name, "POST", "/api/photo/detail?photo=$photo", jpeg))

    fun zoom(tv: Tv, key: String, name: String, photo: Int, zoom: Zoom): Status = status(
        request(
            tv, key, name, "POST",
            "/api/photo/view?photo=$photo&scale=${zoom.scale}&x=${zoom.x}&y=${zoom.y}&turn=${zoom.turn}",
            ByteArray(0),
        ),
    )

    fun clear(tv: Tv, key: String, name: String): Status = status(request(tv, key, name, "DELETE", "/api/photo"))

    /** [stream] の動画を取りに来て再生するよう頼む。TV が再生できない形式なら 415 の [HttpException]。 */
    fun play(tv: Tv, key: String, name: String, stream: VideoStream, info: VideoInfo): Status {
        val query = buildString {
            append("port=${stream.listeningPort}&path=${stream.path}")
            append("&mime=${URLEncoder.encode(info.mime, "UTF-8")}&width=${info.width}&height=${info.height}")
            info.rate?.let { append("&rate=$it") }
            info.profile?.let { append("&profile=$it") }
        }
        return status(request(tv, key, name, "POST", "/api/video?$query", ByteArray(0)))
    }

    /** [action] は play、pause、seek のどれか。seek には [position] が要る。 */
    fun control(tv: Tv, key: String, name: String, action: String, position: Long): Status =
        status(request(tv, key, name, "POST", "/api/video/control?action=$action&position=$position", ByteArray(0)))

    private fun status(body: String) = json(body) {
        val video = optJSONObject("video")?.run { Playback(getString("state"), getLong("position"), getLong("duration")) }
        Status(getBoolean("mine"), getInt("people"), if (has("photo")) getInt("photo") else null, video)
    }

    private fun <T> json(body: String, read: JSONObject.() -> T): T = try {
        JSONObject(body).read()
    } catch (e: JSONException) {
        throw IOException("TV の返事を読めない", e)
    }

    private fun request(
        tv: Tv,
        key: String,
        name: String,
        method: String,
        path: String,
        body: ByteArray? = null,
    ): String {
        val connection = URL("http", tv.host, tv.port, path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 3_000
            connection.readTimeout = if (body == null) 5_000 else 30_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("X-Key", key)
            connection.setRequestProperty("X-Client", clientId)
            connection.setRequestProperty("X-Name", URLEncoder.encode(name, "UTF-8"))
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            if (connection.responseCode != 200) throw HttpException(connection.responseCode)
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }
}
