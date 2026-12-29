package io.github.sudame.horakore

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import fi.iki.elonen.NanoHTTPD
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** 途中からでも読めるファイル。何本もの読み出しが重なってもよい。 */
interface Source : Closeable {
    val size: Long

    /** 終わりまで来たら 0 以下を返す。 */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/** 開いたまま持っておくので、選択画面で印が外れて読む許可がなくなっても、再生を続けられる。 */
class FileSource(val descriptor: AssetFileDescriptor) : Source {
    override val size = if (descriptor.length >= 0) descriptor.length else descriptor.parcelFileDescriptor.statSize

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = try {
        Os.pread(descriptor.fileDescriptor, buffer, offset, length, descriptor.startOffset + position)
    } catch (e: ErrnoException) {
        throw IOException("動画を読めない", e)
    }

    override fun close() = descriptor.close()
}

fun openFile(file: File) =
    FileSource(AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length()))

/**
 * 動画を開く。Google フォトにだけある動画では、ダウンロードが終わるまで待たされることがある。
 * 途中から読めない形で渡されたら、[copy] に写してから開く。
 */
suspend fun openVideo(resolver: ContentResolver, uri: Uri, copy: File): FileSource = withContext(Dispatchers.IO) {
    val signal = CancellationSignal()
    val opened = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { signal.cancel() }
        val result = runCatching {
            resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException("動画を開けない")
        }
        result.fold(
            onSuccess = { file -> waiting.resume(file) { _, unused, _ -> unused.close() } },
            onFailure = { waiting.resumeWith(Result.failure(it)) },
        )
    }
    if (canSeek(opened)) return@withContext FileSource(opened)
    opened.use { file ->
        file.createInputStream().use { input ->
            copy.outputStream().use { output -> copyWhileActive(input, output::write) }
        }
    }
    openFile(copy)
}

private suspend fun copyWhileActive(input: InputStream, write: (ByteArray, Int, Int) -> Unit) {
    val buffer = ByteArray(256 * 1024)
    while (true) {
        yield()
        val count = input.read(buffer)
        if (count < 0) return
        write(buffer, 0, count)
    }
}

private fun canSeek(file: AssetFileDescriptor): Boolean = try {
    Os.lseek(file.fileDescriptor, 0, OsConstants.SEEK_CUR)
    file.length > 0 || file.parcelFileDescriptor.statSize > 0
} catch (_: ErrnoException) {
    false
}

/** 選ばれた動画 1 本だけを、[viewer] の IP アドレスにいる TV にだけ配る小さな Web サーバー。住所は 1 本ごとに変える。 */
class VideoStream(private val source: Source, private val mime: String, private val viewer: String) : NanoHTTPD(0) {
    val path = randomPath()

    override fun useGzipWhenAccepted(r: Response) = false

    override fun serve(session: IHTTPSession): Response {
        if (session.remoteIpAddress != viewer || session.uri != "/$path") return empty(Response.Status.NOT_FOUND)
        if (session.method != Method.GET) return empty(Response.Status.METHOD_NOT_ALLOWED)
        val size = source.size
        val header = session.headers["range"]
        val range = if (header == null) 0 until size else parseRange(header, size)
        if (range == null) {
            return empty(Response.Status.RANGE_NOT_SATISFIABLE).apply { addHeader("Content-Range", "bytes */$size") }
        }
        val length = range.last - range.first + 1
        val status = if (header == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
        return newFixedLengthResponse(status, mime, SourceStream(source, range.first, length), length).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Cache-Control", "no-store")
            if (header != null) addHeader("Content-Range", "bytes ${range.first}-${range.last}/$size")
        }
    }

    private fun empty(status: Response.Status) = newFixedLengthResponse(status, MIME_PLAINTEXT, "")

    /** 配るのをやめる。終わるまで待つので、メインスレッドからは呼ばない。 */
    fun close() {
        stop()
        source.close()
    }

    private companion object {
        fun randomPath(): String {
            val random = SecureRandom()
            return String(CharArray(32) { "abcdefghijklmnopqrstuvwxyz0123456789"[random.nextInt(36)] })
        }
    }
}

/** `bytes=100-199` や `bytes=100-` を読む。TV が使わない書き方や、終わりを過ぎた位置なら null。 */
fun parseRange(header: String, size: Long): LongRange? {
    val match = Regex("bytes=(\\d{1,18})-(\\d{0,18})").matchEntire(header.trim()) ?: return null
    val first = match.groupValues[1].toLong()
    val last = match.groupValues[2].toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
    return if (first <= last) first..last else null
}

private class SourceStream(private val source: Source, private var position: Long, private var left: Long) : InputStream() {
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (left <= 0) return -1
        if (length == 0) return 0
        val count = source.read(position, buffer, offset, minOf(length.toLong(), left).toInt())
        if (count <= 0) throw IOException("動画が途中で終わっている")
        position += count
        left -= count
        return count
    }

    override fun available() = left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
