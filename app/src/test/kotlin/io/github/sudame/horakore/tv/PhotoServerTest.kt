package io.github.sudame.horakore.tv

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PhotoServerTest {
    private var shown: ByteArray? = null
    private var shownName = ""
    private var videoUrl = ""
    private var time = 0L
    private var zoom = Zoom.Whole
    private var whilePreparing: () -> Unit = {}
    private val screen = object : Screen {
        override fun show(image: ByteArray, name: String): Boolean {
            if (image.decodeToString() == "broken") return false
            shown = image
            shownName = name
            zoom = Zoom.Whole
            return true
        }

        override fun prepareDetail(image: ByteArray): (() -> Unit)? {
            if (image.decodeToString() == "broken") return null
            whilePreparing()
            return { shown = image }
        }

        override fun zoom(zoom: Zoom) {
            this@PhotoServerTest.zoom = zoom
        }

        override fun rename(name: String) {
            shownName = name
        }

        override fun canPlay(video: Video) = video.width <= 1920

        override fun play(url: String, name: String) {
            shown = null
            shownName = name
            videoUrl = url
            playback = Playback(PlayState.Playing, 0, 60_000)
        }

        override var playback: Playback? = null

        override fun resume() {
            playback = playback?.copy(state = PlayState.Playing)
        }

        override fun pause() {
            playback = playback?.copy(state = PlayState.Paused)
        }

        override fun seekTo(position: Long) {
            playback = playback?.copy(position = position)
        }

        override fun clear() {
            shown = null
            playback = null
        }
    }
    private val server = PhotoServer(0, KEY, TOKEN, "<p>page</p>", ::apk, screen) { time }

    private fun apk() = Apk("apk!".byteInputStream(), 4)

    @Before fun start() = server.start()

    @After fun stop() = server.stop()

    @Test fun `合言葉が合うときだけページを返す`() {
        assertEquals(200 to "<p>page</p>", request("GET", "/?key=$KEY", key = null, client = null))
        assertEquals(403, request("GET", "/?key=wrong", key = null, client = null).first)
        assertEquals(403, request("GET", "/", key = null, client = null).first)
    }

    @Test fun `合言葉が違うと写真を送れない`() {
        assertEquals(403, request("POST", "/api/photo", key = "wrong", body = "a").first)
        assertNull(shown)
    }

    @Test fun `QR コードの合言葉を、変わらない合言葉に引き換えて使える`() {
        assertEquals(200 to """{"token":"$TOKEN"}""", request("POST", "/api/pair", body = ""))
        assertEquals(200, request("POST", "/api/photo", key = TOKEN, body = "a").first)
        assertArrayEquals("a".toByteArray(), shown)
        assertEquals(403, request("POST", "/api/pair", key = "wrong", body = "").first)
    }

    @Test fun `合言葉が合うときだけスマホ用アプリを配る`() {
        assertEquals(200 to "apk!", request("GET", "/app.apk?key=$KEY", key = null, client = null))
        assertEquals(403, request("GET", "/app.apk", key = null, client = null).first)
    }

    @Test fun `最後に送られた写真を映す`() {
        assertEquals(200 to """{"mine":true,"people":1,"photo":1}""", request("POST", "/api/photo", body = "a"))
        assertEquals(200 to """{"mine":true,"people":2,"photo":2}""", request("POST", "/api/photo", client = BOB, body = "b"))
        assertArrayEquals("b".toByteArray(), shown)
        assertEquals("""{"mine":false,"people":2}""", request("GET", "/api/status").second)
    }

    @Test fun `消せるのは自分の写真だけ`() {
        request("POST", "/api/photo", body = "a")
        request("DELETE", "/api/photo", client = BOB)
        assertArrayEquals("a".toByteArray(), shown)
        assertEquals("""{"mine":false,"people":2}""", request("DELETE", "/api/photo").second)
        assertNull(shown)
    }

    @Test fun `読めない画像では映っている写真を変えない`() {
        request("POST", "/api/photo", body = "a")
        assertEquals(415, request("POST", "/api/photo", client = BOB, body = "broken").first)
        assertArrayEquals("a".toByteArray(), shown)
        assertEquals("""{"mine":true,"people":2,"photo":1}""", request("GET", "/api/status").second)
    }

    @Test fun `送った人の名前を出し、あとから変えられる`() {
        request("POST", "/api/photo", body = "a", name = "%E3%81%BF%E3%81%8D")
        assertEquals("みき", shownName)
        request("GET", "/api/status", client = BOB, name = "Bob")
        assertEquals("みき", shownName)
        request("GET", "/api/status", name = "Miki")
        assertEquals("Miki", shownName)
    }

    @Test fun `名前は 1 行に直して長さを抑え、壊れていれば空にする`() {
        request("POST", "/api/photo", body = "a", name = "%20a%0A%09b%20")
        assertEquals("a b", shownName)
        request("POST", "/api/photo", body = "a", name = "%F0%9F%98%80".repeat(30))
        assertEquals("😀".repeat(PhotoServer.MAX_NAME), shownName)
        request("POST", "/api/photo", body = "a", name = "%zz")
        assertEquals("", shownName)
    }

    @Test fun `写真を取り出す口はない`() {
        request("POST", "/api/photo", body = "a")
        assertEquals(405, request("GET", "/api/photo").first)
    }

    @Test fun `拡大できるのは、映っている写真を送ったスマホだけ`() {
        request("POST", "/api/photo", body = "a")
        request("POST", "$VIEW&photo=1", client = BOB, body = "")
        assertEquals(Zoom.Whole, zoom)
        assertEquals(200, request("POST", "$VIEW&photo=1", body = "").first)
        assertEquals(Zoom(2f, 0.25f, 0.75f), zoom)
    }

    @Test fun `向きを付けて知らせると回る`() {
        request("POST", "/api/photo", body = "a")
        assertEquals(200, request("POST", "$VIEW&photo=1&turn=3", body = "").first)
        assertEquals(Zoom(2f, 0.25f, 0.75f, 3), zoom)
    }

    @Test fun `写真が替わったら、前の写真への拡大や細かい画像は無視する`() {
        request("POST", "/api/photo", body = "a")
        request("POST", "/api/photo", body = "b")
        request("POST", "$VIEW&photo=1", body = "")
        request("POST", "/api/photo/detail?photo=1", body = "a, large")
        assertEquals(Zoom.Whole, zoom)
        assertArrayEquals("b".toByteArray(), shown)
        // 細かい画像を展開している間に替わったとき。
        whilePreparing = { request("POST", "/api/photo", client = BOB, body = "c") }
        request("POST", "/api/photo/detail?photo=2", body = "b, large")
        assertArrayEquals("c".toByteArray(), shown)
    }

    @Test fun `細かい画像に差し替えても、拡大はそのまま`() {
        request("POST", "/api/photo", body = "a")
        request("POST", "$VIEW&photo=1", body = "")
        assertEquals(
            200 to """{"mine":true,"people":1,"photo":1}""",
            request("POST", "/api/photo/detail?photo=1", body = "a, large"),
        )
        assertArrayEquals("a, large".toByteArray(), shown)
        assertEquals(Zoom(2f, 0.25f, 0.75f), zoom)
        assertEquals(415, request("POST", "/api/photo/detail?photo=1", body = "broken").first)
        assertArrayEquals("a, large".toByteArray(), shown)
    }

    @Test fun `拡大の知らせが欠けていたり範囲の外だったりしたら断る`() {
        request("POST", "/api/photo", body = "a")
        for (bad in listOf("scale=2" to "scale=0.5", "scale=2" to "scale=99", "x=0.25" to "x=NaN", "y=0.75" to "y=2", "y=0.75" to "y=0.75&turn=4")) {
            assertEquals(bad.second, 400, request("POST", "$VIEW&photo=1".replace(bad.first, bad.second), body = "").first)
        }
        assertEquals(400, request("POST", VIEW, body = "").first)
        assertEquals(403, request("POST", "$VIEW&photo=1", key = "wrong", body = "").first)
        assertEquals(Zoom.Whole, zoom)
    }

    @Test fun `動画は、送ったスマホ自身から受け取る`() {
        val (code, body) = request("POST", "$VIDEO&host=8.8.8.8", body = "", name = "Miki")
        assertEquals(200, code)
        assertEquals(
            """{"mine":true,"people":1,"video":{"state":"playing","position":0,"duration":60000}}""",
            body,
        )
        assertEquals("http://127.0.0.1:5000/abcdefgh12345678", videoUrl)
        assertEquals("Miki", shownName)
        assertEquals("""{"mine":false,"people":2}""", request("GET", "/api/status", client = BOB).second)
    }

    @Test fun `再生できない動画では映っている写真を変えない`() {
        request("POST", "/api/photo", body = "a")
        assertEquals(415, request("POST", VIDEO.replace("1920", "3840"), client = BOB, body = "").first)
        assertArrayEquals("a".toByteArray(), shown)
        assertEquals("""{"mine":true,"people":2,"photo":1}""", request("GET", "/api/status").second)
    }

    @Test fun `動画の知らせが欠けていたり壊れていたりしたら断る`() {
        for (bad in listOf("5000" to "0", "abcdefgh12345678" to "../photo", "video/avc" to "text/html", "1080" to "x")) {
            assertEquals(bad.second, 400, request("POST", VIDEO.replace(bad.first, bad.second), body = "").first)
        }
        assertEquals(403, request("POST", VIDEO, key = "wrong", body = "").first)
        assertEquals("", videoUrl)
    }

    @Test fun `動画を操作できるのは送ったスマホだけ`() {
        request("POST", VIDEO, body = "")
        request("POST", "/api/video/control?action=pause", client = BOB, body = "")
        assertEquals(PlayState.Playing, screen.playback?.state)
        request("POST", "/api/video/control?action=pause", body = "")
        request("POST", "/api/video/control?action=seek&position=5000", body = "")
        assertEquals(Playback(PlayState.Paused, 5_000, 60_000), screen.playback)
        request("POST", "/api/video/control?action=play", body = "")
        assertEquals(PlayState.Playing, screen.playback?.state)
        assertEquals(400, request("POST", "/api/video/control?action=seek", body = "").first)
    }

    @Test fun `しばらく来ないスマホは数えない`() {
        request("GET", "/api/status")
        assertEquals(1, server.people())
        time += PhotoServer.PRESENCE_MS + 1
        assertEquals(0, server.people())
    }

    private fun request(
        method: String,
        path: String,
        key: String? = KEY,
        client: String? = ALICE,
        body: String? = null,
        name: String? = null,
    ): Pair<Int, String> {
        val url = URI("http://127.0.0.1:${server.listeningPort}$path").toURL()
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.requestMethod = method
        key?.let { connection.setRequestProperty("X-Key", it) }
        client?.let { connection.setRequestProperty("X-Client", it) }
        name?.let { connection.setRequestProperty("X-Name", it) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        return code to stream.use { it.readBytes().decodeToString() }
    }

    private companion object {
        const val KEY = "testkey"
        const val TOKEN = "testtoken"
        const val VIDEO =
            "/api/video?port=5000&path=abcdefgh12345678&mime=video/avc&width=1920&height=1080&rate=30&profile=8"
        const val VIEW = "/api/photo/view?scale=2&x=0.25&y=0.75"
        const val ALICE = "alice000"
        const val BOB = "bob00000"
    }
}
