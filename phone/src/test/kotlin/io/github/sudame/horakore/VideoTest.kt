package io.github.sudame.horakore

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTest {
    private val data = ByteArray(100_000) { (it % 251).toByte() }
    private val source = object : Source {
        override val size = data.size.toLong()

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, data.size - position.toInt(), 1000)
            data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }

        override fun close() = Unit
    }

    @Test fun `動画の頼まれた部分だけを返す`() = serving("127.0.0.1") { stream ->
        val whole = get(stream, "/${stream.path}")
        assertEquals(200, whole.code)
        assertTrue(data.contentEquals(whole.body))
        val part = get(stream, "/${stream.path}", "bytes=5000-")
        assertEquals(206, part.code)
        assertEquals("bytes 5000-99999/100000", part.range)
        assertTrue(data.copyOfRange(5000, 100_000).contentEquals(part.body))
        assertEquals(416, get(stream, "/${stream.path}", "bytes=100000-").code)
    }

    @Test fun `住所が違うか、つないでいる TV でなければ渡さない`() {
        serving("127.0.0.1") { stream ->
            assertEquals(404, get(stream, "/").code)
            assertEquals(404, get(stream, "/${stream.path}x").code)
        }
        serving("192.168.1.5") { stream -> assertEquals(404, get(stream, "/${stream.path}").code) }
    }

    @Test fun `読み出す範囲を読む`() {
        assertEquals(0L..9L, parseRange("bytes=0-", 10))
        assertEquals(3L..5L, parseRange("bytes=3-5", 10))
        assertEquals(3L..9L, parseRange("bytes=3-500", 10))
        for (bad in listOf("bytes=10-", "bytes=5-3", "bytes=-5", "bytes=0-1,3-4", "items=0-", "")) {
            assertNull(bad, parseRange(bad, 10))
        }
    }

    @Test fun `変換後の高さは TV の画面に収まる`() {
        assertEquals(1080, fittingHeight(info(3840, 2160)))
        assertEquals(1080, fittingHeight(info(3840, 2160, rotation = 90)))
        assertEquals(1080, fittingHeight(info(1080, 1920)))
        assertEquals(822, fittingHeight(info(3840, 1644)))
        assertEquals(720, fittingHeight(info(1280, 720)))
    }

    private fun info(width: Int, height: Int, rotation: Int = 0) =
        VideoInfo("video/hevc", width, height, rotation, 30, null, true)

    private fun serving(viewer: String, test: (VideoStream) -> Unit) {
        val stream = VideoStream(source, "video/mp4", viewer)
        stream.start()
        try {
            test(stream)
        } finally {
            stream.close()
        }
    }

    private class Reply(val code: Int, val range: String?, val body: ByteArray)

    private fun get(stream: VideoStream, path: String, range: String? = null): Reply {
        val url = URI("http://127.0.0.1:${stream.listeningPort}$path").toURL()
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        range?.let { connection.setRequestProperty("Range", it) }
        val code = connection.responseCode
        val body = (if (code < 400) connection.inputStream else connection.errorStream)?.use { it.readBytes() }
        return Reply(code, connection.getHeaderField("Content-Range"), body ?: ByteArray(0))
    }
}
