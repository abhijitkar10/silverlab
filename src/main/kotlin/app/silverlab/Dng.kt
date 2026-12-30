package app.silverlab

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.stream.IntStream
import kotlin.math.*

/**
 * Reads RAW photos (DNG files) from any phone: what the sensor saw, or the merged RAW that phones make from several shots; uncompressed or
 * in lossless JPEG or JPEG XL. Big files are averaged down to 16 megapixels or less, which keeps their light and saves the memory.
 */
object Dng {
    /** The longest edge to keep: enough for 16 megapixels, or 12 on phones that give apps less memory. */
    private val LONG = if (Runtime.getRuntime().maxMemory() > 400_000_000) 4700 else 4300
    private val SIZE = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)
    private class Tag(val type: Int, val count: Int, val at: Int)

    /** The photo, or null if it is some other kind of file. Damaged files may throw. */
    fun read(file: ByteBuffer): Frame? {
        val b = file.duplicate().order(if (file.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun u16(at: Int) = b.getShort(at).toInt() and 0xffff
        fun u32(at: Int) = (b.getInt(at).toLong() and 0xffffffffL).toDouble()
        if (b.get(0) != b.get(1) || u16(2) != 42) return null
        fun folder(at: Int) = (0 until u16(at)).associate { val p = at + 2 + it * 12; val type = u16(p + 2).let { t -> if (t == 13) 4 else t.coerceAtMost(12) }; val n = b.getInt(p + 4)
            u16(p) to Tag(type, n, if (SIZE[type].toLong() * n <= 4) p + 8 else b.getInt(p + 8)) }.filterValues { it.count != 0 }      // iPhones write some tags with nothing in them
        fun Tag.value(i: Int = 0): Double { val p = at + i * SIZE[type]; return when (type) {
            3 -> u16(p).toDouble(); 4 -> u32(p); 9 -> b.getInt(p).toDouble()
            5 -> u32(p) / u32(p + 4); 10 -> b.getInt(p).toDouble() / b.getInt(p + 4); 11 -> b.getFloat(p).toDouble(); 12 -> b.getDouble(p); 8 -> b.getShort(p).toDouble()
            else -> (b.get(p).toInt() and 0xff).toDouble() } }
        fun Tag.floats(n: Int = count) = FloatArray(n) { value(it.coerceAtMost(count - 1)).toFloat() }
        fun Tag.text() = String(ByteArray(count.coerceIn(1, 200) - 1) { b.get(at + it) }).trim('\u0000', ' ')
        fun Map<Int, Tag>.int(id: Int, other: Int = 0) = get(id)?.value()?.toInt() ?: other

        val root = folder(b.getInt(4))
        val raw = (listOf(root) + (root[330]?.let { t -> (0 until t.count.coerceAtMost(8)).map { folder(t.value(it).toInt()) } } ?: emptyList()))
            .filter { it.int(262) in CFA..LINEAR && it.int(254) and 1 == 0 }.maxByOrNull { it.int(256).toLong() * it.int(257) } ?: return null
        val w = raw.int(256); val h = raw.int(257); val full = raw.int(262) == LINEAR; val n = raw.int(277, 1); val bits = raw.int(258, 16); val packing = raw.int(259, 1)
        if (w !in 64..20000 || h !in 64..20000 || raw.int(262) != CFA && !full || n != (if (full) 3 else 1) || bits !in 8..16 || packing != 1 && packing != 7 && packing != 52546 || raw.int(339, 1) == 3 || raw.int(284, 1) != 1 || raw.int(50975, 1) != 1 || raw.int(52547, 1) != 1) return null      // the last two are shuffled rows and columns
        val cells = if (full) null else raw[33422] ?: return null; val cfa = if (cells == null) 0 else RawFrame.MOSAIC.indexOfFirst { m -> cells.count == 4 && m.indices.all { m[it] == cells.value(it).toInt() } }
        if (cfa < 0 || 50721 !in root) return null

        // The part meant to be seen, starting on a whole mosaic cell, and how many cells of it make one of ours.
        val seen = raw[50829]?.floats(4) ?: floatArrayOf(0f, 0f, h.toFloat(), w.toFloat()); val from = raw[50719]?.floats(2) ?: FloatArray(2); val size = raw[50720]?.floats(2) ?: floatArrayOf(w.toFloat(), h.toFloat())
        val top = seen[0].toInt() + (from[1].toInt() and -2); val left = seen[1].toInt() + (from[0].toInt() and -2); val cw = min(size[0], seen[3] - left).toInt(); val ch = min(size[1], seen[2] - top).toInt()
        if (cw !in 64..w || ch !in 64..h || top < 0 || left < 0) return null
        val k = (max(cw, ch) + LONG - 1) / LONG; val cell = if (full) 1 else 2; val outW = cw / (k * cell) * cell; val outH = ch / (k * cell) * cell
        val limit = raw[50717]?.value()?.toFloat() ?: ((1 shl bits) - 1).toFloat(); var down = 0; while ((limit.toInt() shr down) * k * k > 65535) down++; val scale = k * k / (1 shl down).toFloat()
        val curve = raw[50712]?.let { t -> ShortArray(t.count.coerceIn(1, 65536)) { t.value(it).toInt().toShort() } }
        val data = ShortArray(outW * outH * n)
        fun put(x0: Int, y: Int, row: ShortArray) {
            if (y - top !in 0 until outH * k) return
            if (curve != null) for (i in row.indices) row[i] = curve[(row[i].toInt() and 0xffff).coerceAtMost(curve.size - 1)]
            val a = max(left, x0); val e = min(left + outW * k, x0 + row.size / n)
            if (k == 1) { if (e > a) System.arraycopy(row, (a - x0) * n, data, ((y - top) * outW + a - left) * n, (e - a) * n); return }
            val v = (y - top) / cell / k * cell + (y - top) % cell
            synchronized(data) { for (x in a until e) { val o = (v * outW + (x - left) / cell / k * cell + (x - left) % cell) * n; val i = (x - x0) * n; for (c in 0 until n) data[o + c] = (data[o + c] + (min(row[i + c].toInt() and 0xffff, limit.toInt()) shr down)).toShort() } }
        }

        val tiled = 322 in raw; val starts = raw[if (tiled) 324 else 273]!!; val sizes = raw[if (tiled) 325 else 279]!!; val tw = if (tiled) raw.int(322) else w; val th = if (tiled) raw.int(323) else raw.int(278, (h + starts.count - 1) / starts.count).coerceIn(1, h); val across = (w + tw - 1) / tw
        if (tw !in 1..20000 || th !in 1..20000) return null
        IntStream.range(0, min(starts.count, across * ((h + th - 1) / th))).parallel().forEach { i ->
            val x0 = i % across * tw; var y = i / across * th; val start = starts.value(i).toInt(); val part = b.duplicate().position(start).limit(min(start + sizes.value(i), b.capacity().toDouble()).toInt()) as ByteBuffer
            if (packing == 7) Ljpeg.read(part, tw * n) { put(x0, y++, it) } else if (packing == 52546) Jxl.read(part, tw, if (tiled) th else min(th, h - y), n) { put(x0, y++, it) } else {
                val row = ShortArray(tw * n); val bytes = ByteArray((row.size * bits + 7) / 8); val little = b.order() == ByteOrder.LITTLE_ENDIAN
                for (r in 0 until min(min(th, h - y), part.remaining() / bytes.size)) { part.get(bytes); var p = 0
                    if (bits == 16) for (x in row.indices) { val one = bytes[p++].toInt() and 255; val two = bytes[p++].toInt() and 255; row[x] = (if (little) two shl 8 or one else one shl 8 or two).toShort() }
                    else { var pool = 0; var have = 0; for (x in row.indices) { while (have < bits) { pool = pool shl 8 or (bytes[p++].toInt() and 255); have += 8 }; have -= bits; row[x] = (pool ushr have and (1 shl bits) - 1).toShort() } }
                    put(x0, y + r, row) }
            }
        }

        var white = limit * scale; val grid = raw[50713]?.floats(2) ?: if (raw[50714]?.count == 4) floatArrayOf(2f, 2f) else floatArrayOf(1f, 1f); val gr = grid[0].toInt().coerceIn(1, 8); val gc = grid[1].toInt().coerceIn(1, 8); val dark = raw[50714]?.floats(gr * gc * n) ?: FloatArray(gr * gc * n)
        val black = if (full) FloatArray(3) { c -> (0 until gr * gc).map { dark[it * 3 + c] }.average().toFloat() * scale } else FloatArray(4) { dark[it / 2 % gr * gc + it % 2 % gc] * scale }
        if (!full) white = clip(data, black[0], white)
        for (id in intArrayOf(51009, 51022)) raw[id]?.let { t -> shade(b.duplicate().position(t.at).limit(t.at + t.count) as ByteBuffer, id == 51009, data, outW, outH, n, black, white, floatArrayOf((left - seen[1]) / (seen[3] - seen[1]), (top - seen[0]) / (seen[2] - seen[0]), k / (seen[3] - seen[1]), k / (seen[2] - seen[0]))) }

        val extra = root[34665]?.let { folder(it.value().toInt()) } ?: emptyMap(); fun find(id: Int) = extra[id] ?: root[id] ?: raw[id]
        fun number(id: Int) = find(id)?.value()?.takeIf { it > 0 && it.isFinite() }
        val seconds = number(33434); val aperture = number(33437); val iso = number(34855)
        // Each camera's own small differences from its model's matrix.
        fun colour(id: Int, own: Int) = root[id]?.floats(9)?.let { m -> val gain = root[50727]?.floats(3); (root[own]?.floats(9)?.let { RawFrame.times(it, m) } ?: m).also { for (i in it.indices) it[i] *= gain?.get(i / 3) ?: 1f } }
        val eye = Eye(if (root.int(50778, 21) in LAMPS) 17 else 21, root[50964]?.floats(9), root[50965]?.floats(9), colour(50721, 50723)!!, colour(50722, 50724), root[50728]?.floats(3)?.takeIf { s -> s.all { it > 0 && it.isFinite() } })
        val ev = if (seconds != null && aperture != null && iso != null) brightness(aperture, seconds, iso) else 8f; val turn = when (root.int(274)) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 }
        val f = if (full) FullFrame.balanced(data, outW, outH, black, white, eye, ev, turn) else RawFrame.balanced(data, outW, outH, cfa, black, white, eye, ev, turn)
        f.exif = buildMap {
            for ((id, name) in mapOf(271 to "Make", 272 to "Model", 306 to "DateTime", 36867 to "DateTimeOriginal")) find(id)?.let { put(name, it.text()) }
            for ((id, name) in mapOf(33434 to "ExposureTime", 33437 to "FNumber")) number(id)?.let { put(name, "$it") }
            iso?.let { put("ISOSpeedRatings", "${it.toInt()}") }; number(37386)?.let { put("FocalLength", "${(it * 1000).toInt()}/1000") }
            number(41989)?.let { put("FocalLengthIn35mmFilm", "${it.toInt()}") }
        }
        return f
    }
    private const val CFA = 32803; private const val LINEAR = 34892
    /** Exif codes for warm lamps. */
    private val LAMPS = setOf(3, 17, 24)

    /**
     * Where the sensor really stops. Some iPhones say 4095 but never get past about 3570, which would turn a white sky pink. It shows as many
     * pixels at one bright number with next to nothing above, so look before the corners are evened out and those numbers spread.
     */
    private fun clip(data: ShortArray, black: Float, white: Float): Float {
        val count = IntArray(65536); for (i in data.indices step 7) count[data[i].toInt() and 0xffff]++
        val end = min(white.toInt(), 65535); val top = ((black + (white - black) * .75f).toInt().coerceIn(0, end)..end).maxBy { count[it] }
        return if (count[top] > data.size / 7 / 2000 && (top + 1..65535).sumOf { count[it] } < count[top] / 4) top.toFloat() else white
    }

    /**
     * Evens out the darker corners every lens has, by the maps many phones keep in the file (DNG opcode 9, GainMap; only for the sensor's own
     * values, so if [mosaic]) or the curve that iPhones do (opcode 3, FixVignetteRadial). [place] is where our first pixel sits in the picture
     * they cover, across and down, and how far apart our pixels are there.
     * ponytail: other opcodes are left out, such as the one that straightens a lens's 1 or 2% of bend. Two would change the colours, so those files are refused.
     */
    private fun shade(o: ByteBuffer, mosaic: Boolean, data: ShortArray, w: Int, h: Int, n: Int, black: FloatArray, white: Float, place: FloatArray) {
        o.order(ByteOrder.BIG_ENDIAN)
        fun lift(x: Int, y: Int, c: Int, g: Float) { val at = (y * w + x) * n + c; val dark = if (n == 1) black[y % 2 * 2 + x % 2] else black[c]; data[at] = (((data[at].toInt() and 0xffff) - dark) * g + dark + .5f).coerceIn(0f, white).toInt().toShort() }
        repeat(o.getInt().coerceIn(0, 64)) {
            val id = o.getInt(); o.getInt(); o.getInt(); val size = o.getInt(); val next = o.position() + size; require(id != 7 && id != 8) { "Values stored on a curve, as Adobe does" }
            if (id == 3) {
                val k = FloatArray(5) { o.getDouble().toFloat() }; val cx = o.getDouble().toFloat(); val cy = o.getDouble().toFloat(); val wide = place[3] / place[2]; val far = hypot(max(cx, 1 - cx) * wide, max(cy, 1 - cy))
                strips(h, 32) { y0, y1 -> for (y in y0 until y1) { val v = (place[1] + (y + .5f) * place[3] - cy) / far
                    for (x in 0 until w) { val u = (place[0] + (x + .5f) * place[2] - cx) * wide / far; val r = u * u + v * v; val g = 1 + r * (k[0] + r * (k[1] + r * (k[2] + r * (k[3] + r * k[4])))); for (c in 0 until n) lift(x, y, c, g) } } }
            } else if (id == 9 && mosaic) {
                val top = o.getInt(); val left = o.getInt(); o.getInt(); o.getInt(); val plane = o.getInt(); val planes = o.getInt(); val down = o.getInt(); val over = o.getInt(); val mv = o.getInt(); val mh = o.getInt()
                val sv = o.getDouble(); val sh = o.getDouble(); val ov = o.getDouble(); val oh = o.getDouble(); val mp = o.getInt(); require(mv in 1..1000 && mh in 1..1000 && mp in 1..4 && down in 1..2 && over in 1..2)
                val map = FloatArray(mv * mh * mp) { o.getFloat() }
                fun near(at: Double, count: Int) = at.coerceIn(0.0, count - 1.0).toFloat()
                strips(h, 32) { y0, y1 -> val line = FloatArray(mh)
                    for (y in y0 until y1) if (down == 1 || y % 2 == top % 2) for (c in plane until min(plane + planes, n)) {
                        val v = near((place[1] + (y + .5) * place[3] - ov) / sv, mv); val a = v.toInt(); val b = min(a + 1, mv - 1); val p = min(c - plane, mp - 1)
                        for (i in 0 until mh) line[i] = map[(a * mh + i) * mp + p] * (1 - v + a) + map[(b * mh + i) * mp + p] * (v - a)
                        for (x in (if (over == 1) 0 else left % 2) until w step over) {
                            val u = near((place[0] + (x + .5) * place[2] - oh) / sh, mh); val l = u.toInt(); val g = line[l] + (line[min(l + 1, mh - 1)] - line[l]) * (u - l)
                            lift(x, y, c, g)
                        }
                    }
                }
            }
            o.position(next)
        }
    }
}
