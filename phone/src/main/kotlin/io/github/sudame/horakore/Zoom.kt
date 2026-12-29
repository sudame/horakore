package io.github.sudame.horakore

/** 写真の見せ方。[scale] は全体が収まる大きさの何倍か、[x] と [y] は枠の中央に置くところ(写真の左上が 0、右下が 1)。 */
data class Zoom(val scale: Float, val x: Float, val y: Float) {
    /**
     * 指の動きを反映する。[pinch] の座標は枠の中央が原点。
     * [photo] は枠に収めたときの写真の大きさ、[frame] は枠の大きさ。写真の外の余白は見せない。
     */
    fun move(pinch: Pinch, photo: Pair<Float, Float>, frame: Pair<Float, Float>): Zoom {
        val next = (scale * pinch.times).coerceIn(1f, MAX_SCALE)
        fun center(now: Float, from: Float, to: Float, size: Float, visible: Float): Float {
            val half = (visible / (2 * size * next)).coerceAtMost(0.5f)
            return (now + from / (size * scale) - to / (size * next)).coerceIn(half, 1 - half)
        }
        return Zoom(
            next,
            center(x, pinch.fromX, pinch.toX, photo.first, frame.first),
            center(y, pinch.fromY, pinch.toY, photo.second, frame.second),
        )
    }

    companion object {
        /** TV アプリが受け付ける上限(PhotoServer.kt)と同じ。 */
        const val MAX_SCALE = 8f
        val Whole = Zoom(1f, 0.5f, 0.5f)
    }
}

/** 指の中心が from から to に動き、指の間が [times] 倍に開いた。 */
data class Pinch(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float, val times: Float)
