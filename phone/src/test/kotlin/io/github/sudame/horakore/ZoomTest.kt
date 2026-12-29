package io.github.sudame.horakore

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    // 16:9 の枠に 4:3 の写真を収めた大きさ。
    private val frame = 1600f to 900f
    private val photo = 1200f to 900f

    private fun Zoom.move(fromX: Float, fromY: Float, toX: Float, toY: Float, times: Float) =
        move(Pinch(fromX, fromY, toX, toY, times), photo, frame)

    /** 枠の中央から ([x], [y]) のところに見えている、写真の中の位置。 */
    private fun Zoom.at(x: Float, y: Float) = Pair(this.x + x / (photo.first * scale), this.y + y / (photo.second * scale))

    @Test fun `指の間にあったところは、拡大しても指の間にある`() {
        val before = Zoom(3f, 0.4f, 0.6f)
        val after = before.move(100f, -50f, 130f, -20f, 1.5f)
        assertEquals(4.5f, after.scale, 1e-4f)
        assertEquals(before.at(100f, -50f).first, after.at(130f, -20f).first, 1e-4f)
        assertEquals(before.at(100f, -50f).second, after.at(130f, -20f).second, 1e-4f)
    }

    @Test fun `端までずらしても、写真の外は見せない`() {
        val moved = Zoom(4f, 0.5f, 0.5f).move(0f, 0f, 1e6f, -1e6f, 1f)
        assertEquals(0f, moved.at(-800f, 0f).first, 1e-4f)
        assertEquals(1f, moved.at(0f, 450f).second, 1e-4f)
    }

    @Test fun `枠より狭い向きには、ずらさない`() {
        assertEquals(0.5f, Zoom(1.2f, 0.5f, 0.5f).move(0f, 0f, 300f, 0f, 1f).x, 0f)
        assertEquals(Zoom.Whole, Zoom(2f, 0.4f, 0.6f).move(0f, 0f, 0f, 0f, 0.1f))
    }

    @Test fun `回すと全体を見せ、4 回で元の向きに戻る`() {
        assertEquals(Zoom(1f, 0.5f, 0.5f, 1), Zoom(3f, 0.4f, 0.6f).turned())
        assertEquals(Zoom.Whole, Zoom(3f, 0.4f, 0.6f, 3).turned())
    }

    @Test fun `拡大しても全体に戻しても、向きは変わらない`() {
        val moved = Zoom(1f, 0.5f, 0.5f, 3).move(0f, 0f, 0f, 0f, 2f)
        assertEquals(3, moved.turn)
        assertEquals(Zoom(1f, 0.5f, 0.5f, 3), moved.whole())
    }

    @Test fun `倍率には上限がある`() {
        assertEquals(Zoom.MAX_SCALE, Zoom(6f, 0.5f, 0.5f).move(0f, 0f, 0f, 0f, 9f).scale, 0f)
    }
}
