package io.github.sudame.horakore

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryTest {
    private fun photo(id: Long, time: String) = Photo(id, Instant.parse(time).toEpochMilli())

    private val newest = photo(3, "2026-12-31T15:00:00Z") // 日本では 2027 年の元日
    private val middle = photo(2, "2026-12-31T14:59:00Z")
    private val oldest = photo(1, "2019-05-01T00:00:00Z")
    private val gallery = Gallery(listOf(middle, oldest, newest), ZoneId.of("Asia/Tokyo"))

    @Test fun `新しい順に並べ、日付の変わり目に見出しを入れる`() {
        assertEquals(
            listOf(
                Entry.Day(LocalDate.of(2027, 1, 1)),
                Entry.Picture(newest, LocalDate.of(2027, 1, 1)),
                Entry.Day(LocalDate.of(2026, 12, 31)),
                Entry.Picture(middle, LocalDate.of(2026, 12, 31)),
                Entry.Day(LocalDate.of(2019, 5, 1)),
                Entry.Picture(oldest, LocalDate.of(2019, 5, 1)),
            ),
            gallery.entries,
        )
        assertEquals(
            mapOf(YearMonth.of(2027, 1) to 0, YearMonth.of(2026, 12) to 2, YearMonth.of(2019, 5) to 4),
            gallery.months,
        )
    }

    @Test fun `同じ月でも日付ごとに区切り、月の位置は最初の見出しにする`() {
        val days = Gallery(
            listOf(photo(1, "2026-12-01T03:00:00Z"), photo(2, "2026-12-05T03:00:00Z"), photo(3, "2026-12-05T04:00:00Z")),
            ZoneId.of("Asia/Tokyo"),
        )
        assertEquals(listOf(5, 5, 5, 1, 1), days.entries.map { it.date.dayOfMonth })
        assertEquals(mapOf(YearMonth.of(2026, 12) to 0), days.months)
    }

    @Test fun `撮影日時がなければ、ファイルの古いほうの日時を使う`() {
        assertEquals(1_000L, fileTime(added = 5, modified = 1))
        assertEquals(5_000L, fileTime(added = 5, modified = 9))
        assertEquals(5_000L, fileTime(added = 5, modified = 0))
    }

    @Test fun `前回見ていた写真の位置に戻る`() {
        assertEquals(3, gallery.indexOf(gallery.timeAt(2)!!))
        // その写真が消えていたら、次に古い写真に戻る。
        assertEquals(5, gallery.indexOf(middle.time - 1))
        assertEquals(5, gallery.indexOf(0))
        assertEquals(0, Gallery(emptyList()).indexOf(0))
    }

    @Test fun `撮影日時がないか、更新日時とほぼ同じなら EXIF で確かめる`() {
        val modified = Instant.parse("2026-12-29T08:02:00Z").epochSecond
        assertTrue(isUnsure(0, modified))
        assertTrue(isUnsure(Instant.parse("2026-12-29T08:00:00Z").toEpochMilli(), modified))
        assertFalse(isUnsure(Instant.parse("2026-12-28T01:00:00Z").toEpochMilli(), modified))
    }

    @Test fun `EXIF の撮影日時を読む`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val expected = Instant.parse("2026-12-29T07:40:00Z").toEpochMilli()
        assertEquals(expected, parseTaken("2026:12:29 16:40:00", null, tokyo))
        assertEquals(expected, parseTaken("2026:12:29 07:40:00", "+00:00", tokyo))
        for (broken in listOf(null, "", "0000:00:00 00:00:00", "    :  :     :  :  ")) {
            assertEquals(null, parseTaken(broken, null, tokyo))
        }
    }
}
