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
    private var time = 0L
    private val screen = object : Screen {
        override fun show(image: ByteArray, name: String): Boolean {
            if (image.decodeToString() == "broken") return false
            shown = image
            shownName = name
            return true
        }

        override fun rename(name: String) {
            shownName = name
        }

        override fun clear() {
            shown = null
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
        assertEquals(200 to """{"mine":true,"people":1}""", request("POST", "/api/photo", body = "a"))
        assertEquals(200 to """{"mine":true,"people":2}""", request("POST", "/api/photo", client = BOB, body = "b"))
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
        assertEquals("""{"mine":true,"people":2}""", request("GET", "/api/status").second)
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
        const val ALICE = "alice000"
        const val BOB = "bob00000"
    }
}
