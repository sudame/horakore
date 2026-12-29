package io.github.sudame.horakore

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.sqrt

/** [time] は撮影日時(エポックミリ秒)。 */
data class Photo(val id: Long, val time: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
}

/** 一覧に並ぶもの。日付の見出しか、写真 1 枚。 */
sealed interface Entry {
    val date: LocalDate

    data class Day(override val date: LocalDate) : Entry
    data class Picture(val photo: Photo, override val date: LocalDate) : Entry
}

/** 新しい順の一覧。日付が変わるところに見出しが入る。 */
class Gallery(photos: List<Photo>, zone: ZoneId = ZoneId.systemDefault()) {
    val entries: List<Entry>

    /** 月と、その月で最初の見出しの位置。新しい順。 */
    val months: Map<YearMonth, Int>

    init {
        val entries = ArrayList<Entry>(photos.size + 64)
        val months = LinkedHashMap<YearMonth, Int>()
        for (photo in photos.sortedWith(compareByDescending(Photo::time).thenByDescending(Photo::id))) {
            val date = Instant.ofEpochMilli(photo.time).atZone(zone).toLocalDate()
            if (date != entries.lastOrNull()?.date) {
                months.putIfAbsent(YearMonth.from(date), entries.size)
                entries += Entry.Day(date)
            }
            entries += Entry.Picture(photo, date)
        }
        this.entries = entries
        this.months = months
    }

    /** [time] に見ていた写真の位置。消えていれば、その次に古い写真の位置。 */
    fun indexOf(time: Long): Int {
        val index = entries.indexOfFirst { it is Entry.Picture && it.photo.time <= time }
        return if (index >= 0) index else entries.lastIndex.coerceAtLeast(0)
    }

    /** [index] 以降で最初の写真の撮影日時。 */
    fun timeAt(index: Int): Long? =
        (index..entries.lastIndex).firstNotNullOfOrNull { (entries[it] as? Entry.Picture)?.photo?.time }
}

/** [unsure] は、[photos] のうち撮影日時が分からないか疑わしく、EXIF を読んで確かめたいものの ID。新しい順。 */
class Loaded(val photos: List<Photo>, val unsure: List<Long>)

/** [known] は、[readTaken] で調べてあった撮影日時。撮影日時がないと分かっている写真は 0。 */
fun loadPhotos(resolver: ContentResolver, known: Map<Long, Long>): Loaded {
    val media = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.MIME_TYPE,
    )
    val photos = ArrayList<Photo>()
    val unsure = ArrayList<Photo>()
    resolver.query(media, columns, null, null, null)?.use { cursor ->
        while (cursor.moveToNext()) {
            val id = cursor.getLong(0)
            val taken = if (cursor.isNull(1)) 0 else cursor.getLong(1)
            val modified = cursor.getLong(3)
            val exif = known[id]
            val photo = Photo(id, exif?.takeIf { it > 0 } ?: taken.takeIf { it > 0 } ?: fileTime(cursor.getLong(2), modified))
            photos += photo
            if (exif == null && isUnsure(taken, modified) && cursor.getString(4) in EXIF_TYPES) unsure += photo
        }
    }
    return Loaded(photos, unsure.sortedByDescending(Photo::time).map(Photo::id))
}

/**
 * Android の撮影日時 [taken](ミリ秒、なければ 0)を、そのまま信じられないか。[modified] は更新日時(秒)。
 * EXIF に時差の情報がなく、更新が撮影から 1 日以内だと、Android は 2 つの差を時差とみなすので、
 * 撮影日時が更新日時とほぼ同じ値になる。撮ってすぐ保存した写真とは見分けられないので、近ければ疑う。
 */
fun isUnsure(taken: Long, modified: Long): Boolean = taken <= 0 || abs(taken - modified * 1000) <= 15 * 60 * 1000

/**
 * 撮影日時がないスクリーンショットや受け取った画像を並べる日時(引数は秒、戻り値はミリ秒)。
 * 機種変更で移すと [added] は移した日になるが、[modified] には元の日時が残ることが多いので、古いほうを使う。
 */
fun fileTime(added: Long, modified: Long): Long = (if (modified > 0) minOf(added, modified) else added) * 1000

private val EXIF_TYPES = setOf("image/jpeg", "image/heic", "image/heif")

/**
 * 写真の EXIF から撮影日時を読む。なければ 0、写真を開けなければ null。
 * 時差の情報がない写真では、Android の撮影日時が空だったり、ずれていたりするので、自分で読む。
 */
fun readTaken(resolver: ContentResolver, id: Long): Long? = try {
    resolver.openInputStream(Photo(id, 0).uri)?.use { stream ->
        val exif = ExifInterface(stream)
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        parseTaken(text, exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL), ZoneId.systemDefault()) ?: 0
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/** EXIF の `2026:12:29 16:40:00` を読む。時差 [offset] がなければ [zone] の時刻とみなす。 */
fun parseTaken(text: String?, offset: String?, zone: ZoneId): Long? = try {
    val local = LocalDateTime.parse(text.orEmpty().trim(), EXIF_TIME)
    val exact = if (offset.isNullOrBlank()) zone else ZoneOffset.of(offset.trim())
    local.atZone(exact).toInstant().toEpochMilli().takeIf { it > 0 }
} catch (_: DateTimeException) {
    null
}

private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

/** 画像ファイルの中身 [image] を、TV の画面に収まる大きさで開く。 */
fun decodeForScreen(image: ByteArray): Bitmap =
    decode(image) { width, height -> minOf(1920f / width, 1080f / height) }

/** 拡大しても粗くならない大きさで開く。TV のメモリは小さいので、約 800 万画素までにする。 */
fun decodeDetail(image: ByteArray): Bitmap =
    decode(image) { width, height -> minOf(4096f / maxOf(width, height), sqrt(8_000_000f / (width.toFloat() * height))) }

/** [scale] は、画像の幅と高さから縮小の割合を決める。1 を超えても拡大はしない。 */
private fun decode(image: ByteArray, scale: (Int, Int) -> Float): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(image))) { decoder, info, _ ->
        val ratio = scale(info.size.width, info.size.height).coerceAtMost(1f)
        decoder.setTargetSize(
            (info.size.width * ratio).toInt().coerceAtLeast(1),
            (info.size.height * ratio).toInt().coerceAtLeast(1),
        )
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

/** TV に送る JPEG にする。位置情報などの付加情報は入らない。 */
fun Bitmap.toJpeg(): ByteArray =
    ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
