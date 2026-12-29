package app.silverlab

import kotlin.math.*

/**
 * Averages a burst of RAW frames into one cleaner frame. Each later frame is lined up with the first in
 * tiles, then blended pixel by pixel, leaving out anything that moved. Shifts are whole 2x2 mosaic cells,
 * so colours stay on their own pixels.
 */
class Merge(private val first: RawFrame) {
    private val w = first.width / 2; private val h = first.height / 2       // in mosaic cells
    private val base = pyramid(first.data)
    private val sum = FloatArray(first.data.size); private val weight = FloatArray(w * h)
    private val raw = FloatArray(w * h); private val diff = FloatArray(w * h)      // reused, as phones are short of memory
    private val top = first.white
    private val under = first.under
    private fun value(d: ShortArray, i: Int, s: Int) = (d[i].toInt() and 0xffff).let { if (it == 0) under[s] else it.toFloat() }
    private fun bin(v: Float) = (sqrt(max(0f, v) / top) * 15.99f).toInt().coerceIn(0, 15)
    /** Noise by brightness, judged from the first frame's finest detail: a bad later frame can't talk its way in. */
    private val limit = medians { i -> val x = i % w; if (x == 0 || x == w - 1) Float.NaN else base[0].a.let { abs(it[i] - (it[i - 1] + it[i + 1]) / 2) } }
    private fun medians(value: (Int) -> Float): FloatArray {
        val s = Array(16) { ArrayList<Float>() }
        for (i in 0 until w * h step 37) value(i).let { if (!it.isNaN()) s[bin(base[0].a[i])] += it }
        var last = top / 400
        return FloatArray(16) { k -> s[k].let { if (it.size > 50) { it.sort(); last = it[it.size / 2] }; last } }
    }

    /** Average frames used per pixel, for tests and logs. */
    val depth get() = 1 + weight.average().toFloat()

    private class Level(val a: FloatArray, val w: Int, val h: Int)

    private fun pyramid(d: ShortArray): List<Level> {
        val a = FloatArray(w * h); val fw = first.width
        strips(h, 32) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) { val i = y * 2 * fw + x * 2
            a[y * w + x] = ((d[i].toInt() and 0xffff) + (d[i + 1].toInt() and 0xffff) + (d[i + fw].toInt() and 0xffff) + (d[i + fw + 1].toInt() and 0xffff)) / 4f } }
        val out = mutableListOf(Level(a, w, h))
        while (out.size < 5 && min(out.last().w, out.last().h) >= 64) {
            val s = out.last(); val nw = s.w / 2; val nh = s.h / 2
            out += Level(FloatArray(nw * nh) { val y = it / nw * 2; val x = it % nw * 2; (s.a[y * s.w + x] + s.a[y * s.w + x + 1] + s.a[(y + 1) * s.w + x] + s.a[(y + 1) * s.w + x + 1]) / 4 }, nw, nh)
        }
        return out
    }

    /** Best shift for a block, searching [r] either way around ([dx], [dy]). */
    private fun search(a: Level, b: Level, x0: Int, y0: Int, x1: Int, y1: Int, dx: Int, dy: Int, r: Int, step: Int): Long {
        var best = Float.MAX_VALUE; var at = 0L
        for (sy in dy - r..dy + r) for (sx in dx - r..dx + r) {
            var s = 0f; var n = 0
            var y = y0
            while (y < y1) { if (y + sy in 0 until b.h) { var x = max(x0, -sx); val e = min(x1, b.w - sx)
                while (x < e) { s += abs(a.a[y * a.w + x] - b.a[(y + sy) * b.w + x + sx]); n++; x += step } }; y += step }
            // A tiny pull towards the starting guess stops flat areas wandering.
            val cost = if (n * step * step < (x1 - x0) * (y1 - y0) / 2) Float.MAX_VALUE else s / n * (1 + .002f * (abs(sx - dx) + abs(sy - dy)))
            if (cost < best) { best = cost; at = pack(sx, sy) }
        }
        return at
    }
    private fun pack(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    /** Merges every frame in [frames], letting go of each one as it goes. */
    fun addAll(frames: MutableList<ShortArray>) { while (frames.isNotEmpty()) add(frames.removeAt(frames.lastIndex)) }

    fun add(data: ShortArray) {
        val next = pyramid(data); val coarse = base.lastIndex
        val g = search(base[coarse], next[coarse], 0, 0, base[coarse].w, base[coarse].h, 0, 0, 8, 1)
        val tw = (w + TILE - 1) / TILE; val th = (h + TILE - 1) / TILE; val shift = LongArray(tw * th)
        strips(th, 1) { t0, _ -> for (tx in 0 until tw) {
            var sx = (g shr 32).toInt(); var sy = g.toInt()
            for (l in coarse - 1 downTo 0) {
                val a = base[l]; val size = max(TILE shr l, 16); val cx = (tx * TILE + TILE / 2) shr l; val cy = (t0 * TILE + TILE / 2) shr l
                val s = search(a, next[l], max(0, cx - size / 2), max(0, cy - size / 2), min(a.w, cx + size / 2), min(a.h, cy + size / 2), sx * 2, sy * 2, 2, if (l == 0) 2 else 1)
                sx = (s shr 32).toInt(); sy = s.toInt()
            }
            shift[t0 * tw + tx] = pack(sx, sy)
        } }

        // How far apart the frames are, smoothed over 3x3 cells; what's normal for noise is learnt per brightness.
        val a = base[0].a; val b = next[0].a
        strips(h, 32) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) {
            val s = shift[y / TILE * tw + x / TILE]; val yy = y + s.toInt(); val xx = x + (s shr 32).toInt()
            raw[y * w + x] = if (yy in 0 until h && xx in 0 until w) b[yy * w + xx] - a[y * w + x] else Float.NaN } }
        strips(h, 32) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) { var s = 0f; var n = 0
            for (j in max(0, y - 1)..min(h - 1, y + 1)) for (i in max(0, x - 1)..min(w - 1, x + 1)) { s += raw[j * w + i]; n++ }
            diff[y * w + x] = abs(s / n) } }
        val noise = medians { diff[it] }.let { m -> FloatArray(16) { min(m[it] * 1.48f, limit[it] * 1.7f).coerceAtLeast(top / 4000) } }

        val fw = first.width
        strips(h, 32) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x; val d = diff[i]; if (d.isNaN()) continue
            val k = (2 - d / noise[bin(a[i])] / 2).coerceIn(0f, 1f); if (k == 0f) continue   // full weight to 2 sigma, none past 4
            val s = shift[y / TILE * tw + x / TILE]; val from = (y + s.toInt()) * 2 * fw + (x + (s shr 32).toInt()) * 2; val to = y * 2 * fw + x * 2
            sum[to] += k * value(data, from, 0); sum[to + 1] += k * value(data, from + 1, 1)
            sum[to + fw] += k * value(data, from + fw, 2); sum[to + fw + 1] += k * value(data, from + fw + 1, 3)
            weight[i] += k
        } }
    }

    /** The merged frame, stored with extra bits so the smoother tones survive. */
    fun result(): RawFrame {
        // Capped, because some sensors read past their own "white". Raised by [up], so averages below black survive.
        val up = ceil(-under.min()); val scale = floor(65535 / (first.white + up)).coerceAtMost(16f); val fw = first.width; val d = first.data; val out = ShortArray(d.size)
        strips(h, 32) { y0, y1 -> for (y in y0 * 2 until y1 * 2) for (x in 0 until w * 2) { val i = y * fw + x
            out[i] = (((value(d, i, y % 2 * 2 + x % 2) + sum[i]) / (1 + weight[y / 2 * w + x / 2]) + up) * scale + .5f).toInt().coerceIn(1, 65535).toShort() } }
        return RawFrame(out, fw, first.height, first.cfa, FloatArray(4) { (first.black[it] + up) * scale }, (first.white + up) * scale, first.gains, first.matrix, first.ev, first.rotation)
    }

    companion object {
        private const val TILE = 64
        /** How many frames to take for a scene this bright. */
        fun frames(ev: Float) = when { ev < 1.5f -> 8; ev < 4 -> 6; ev < 7 -> 4; else -> 1 }
    }
}
