package app.silverlab

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads plain DNGs: one uncompressed 16-bit Bayer image, which is what this app and Android's camera API write. */
object Dng {
    private val SIZE = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)
    private class Tag(val type: Int, val count: Int, val at: Int)

    /** The photo, or null if it is some other kind of file. Damaged files may throw. */
    fun read(file: ByteBuffer): RawFrame? {
        val b = file.duplicate().order(if (file.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun u16(at: Int) = b.getShort(at).toInt() and 0xffff
        fun u32(at: Int) = (b.getInt(at).toLong() and 0xffffffffL).toDouble()
        if (b.get(0) != b.get(1) || u16(2) != 42) return null
        fun folder(at: Int) = (0 until u16(at)).associate { val p = at + 2 + it * 12; val type = u16(p + 2).coerceAtMost(12); val n = b.getInt(p + 4)
            u16(p) to Tag(type, n, if (SIZE[type].toLong() * n <= 4) p + 8 else b.getInt(p + 8)) }
        fun Tag.value(i: Int = 0): Double { val p = at + i * SIZE[type]; return when (type) {
            3 -> u16(p).toDouble(); 4 -> u32(p); 9 -> b.getInt(p).toDouble()
            5 -> u32(p) / u32(p + 4); 10 -> b.getInt(p).toDouble() / b.getInt(p + 4); 11 -> b.getFloat(p).toDouble(); 12 -> b.getDouble(p); 8 -> b.getShort(p).toDouble()
            else -> (b.get(p).toInt() and 0xff).toDouble() } }
        fun Tag.floats(n: Int = count) = FloatArray(n) { value(it.coerceAtMost(count - 1)).toFloat() }
        fun Tag.text() = String(ByteArray(count.coerceIn(1, 200) - 1) { b.get(at + it) }).trim('\u0000', ' ')

        val root = folder(b.getInt(4))
        val raw = (listOf(root) + (root[330]?.let { t -> (0 until t.count.coerceAtMost(8)).map { folder(t.value(it).toInt()) } } ?: emptyList()))
            .find { it[262]?.value() == 32803.0 && it[259]?.value() == 1.0 && it[258]?.value() == 16.0 && 273 in it } ?: return null
        val w = raw[256]!!.value().toInt(); val h = raw[257]!!.value().toInt()
        if (w !in 64..20000 || h !in 64..20000 || w.toLong() * h * 2 > b.capacity()) return null
        val data = ShortArray(w * h); var o = 0
        val starts = raw[273]!!; val sizes = raw[279]!!
        for (i in 0 until starts.count) {
            val n = (sizes.value(i).toInt() / 2).coerceAtMost(data.size - o)
            b.duplicate().order(b.order()).position(starts.value(i).toInt()).let { (it as ByteBuffer).order(b.order()).asShortBuffer().get(data, o, n) }; o += n
        }
        val cells = raw[33422]!!; val cfa = RawFrame.MOSAIC.indexOfFirst { m -> m.indices.all { m[it] == cells.value(it).toInt() } }
        if (cfa < 0 || o < data.size) return null

        val extra = root[34665]?.let { folder(it.value().toInt()) } ?: emptyMap(); fun find(id: Int) = extra[id] ?: root[id] ?: raw[id]
        fun number(id: Int) = find(id)?.value()?.takeIf { it > 0 && it.isFinite() }
        val seconds = number(33434); val aperture = number(33437); val iso = number(34855)
        // Each camera's own small differences from its model's matrix.
        fun colour(id: Int, own: Int) = root[id]?.floats(9)?.let { m -> val by = root[own]?.floats(9) ?: return@let m; val gain = root[50727]?.floats(3); RawFrame.times(by, m).also { for (i in it.indices) it[i] *= gain?.get(i / 3) ?: 1f } }
        val eye = Eye(root[50778]?.value()?.toInt() ?: 21, root[50964]?.floats(9), root[50965]?.floats(9), colour(50721, 50723)!!, colour(50722, 50724))
        val f = RawFrame.balanced(data, w, h, cfa, raw[50714]?.floats(4) ?: FloatArray(4), raw[50717]?.value()?.toFloat() ?: 65535f, eye,
            if (seconds != null && aperture != null && iso != null) brightness(aperture, seconds, iso) else 8f,
            when (root[274]?.value()?.toInt()) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 })
        f.exif = buildMap {
            for ((id, name) in mapOf(271 to "Make", 272 to "Model", 306 to "DateTime", 36867 to "DateTimeOriginal")) find(id)?.let { put(name, it.text()) }
            for ((id, name) in mapOf(33434 to "ExposureTime", 33437 to "FNumber")) find(id)?.let { put(name, "${it.value()}") }
            iso?.let { put("ISOSpeedRatings", "${it.toInt()}") }; find(37386)?.let { put("FocalLength", "${(it.value() * 1000).toInt()}/1000") }
        }
        return f
    }
}
