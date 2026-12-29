package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngTest {
    /** A minimal DNG with the tags Android writes, in two strips. */
    private fun dng(order: ByteOrder, compression: Int = 1): ByteBuffer {
        val w = 80; val h = 64; val b = ByteBuffer.allocate(40000).order(order); var free = 1000
        b.put(if (order == ByteOrder.LITTLE_ENDIAN) "II".toByteArray() else "MM".toByteArray()).putShort(42).putInt(8)
        val tags = sortedMapOf<Int, (Int) -> Unit>()
        fun int(id: Int, vararg v: Int) { tags[id] = { p -> b.putShort(p + 2, 4).putInt(p + 4, v.size); var at = p + 8; if (v.size > 1) { b.putInt(p + 8, free); at = free; free += v.size * 4 }; v.forEachIndexed { i, x -> b.putInt(at + i * 4, x) } } }
        fun ratio(id: Int, vararg v: Double) { tags[id] = { p -> b.putShort(p + 2, 10).putInt(p + 4, v.size).putInt(p + 8, free); v.forEach { b.putInt(free, (it * 10000).toInt()).putInt(free + 4, 10000); free += 8 } } }
        int(256, w); int(257, h); int(258, 16); int(259, compression); int(262, 32803); int(273, 20000, 20000 + w * 32 * 2); int(279, w * 32 * 2, w * 32 * 2); int(274, 6); int(50714, 64, 64, 64, 64); int(50717, 1023); int(34855, 100)
        tags[33422] = { p -> b.putShort(p + 2, 1).putInt(p + 4, 4); intArrayOf(1, 2, 0, 1).forEachIndexed { i, x -> b.put(p + 8 + i, x.toByte()) } }
        tags[272] = { p -> b.putShort(p + 2, 2).putInt(p + 4, 4); "Cam\u0000".forEachIndexed { i, c -> b.put(p + 8 + i, c.code.toByte()) } }
        ratio(33437, 1.8)
        tags[33434] = { p -> b.putShort(p + 2, 5).putInt(p + 4, 1).putInt(p + 8, free); b.putInt(free, 42949673).putInt(free + 4, -1); free += 8 }     // 1/100 s over 2^32 - 1, as some phones write it
         ratio(50728, .5, 1.0, .6)
        ratio(50721, .9, -.3, -.1, -.4, 1.3, .1, -.05, .2, .6); ratio(50964, .6, .3, .06, .3, .7, 0.0, .02, .1, .7)
        b.putShort(8, tags.size.toShort()); tags.entries.forEachIndexed { i, (id, put) -> val p = 10 + i * 12; b.putShort(p, id.toShort()); put(p) }
        for (i in 0 until w * h) b.putShort(20000 + i * 2, (i % 960).toShort())
        return b
    }

    @Test fun readsBothByteOrders() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val f = Dng.read(dng(order))!!
            assertEquals(listOf(80, 64, 2, 90), listOf(f.width, f.height, f.cfa, f.rotation))
            assertEquals(1023f, f.white); assertEquals(64f, f.black[3]); assertEquals(1f, f.gains.min(), 1e-4f); assertTrue(f.gains.all { it < 4 })
            assertTrue(f.data.indices.all { f.data[it].toInt() == it % 960 })
            assertEquals(brightness(1.8, .01, 100.0), f.ev, .01f); assertEquals("Cam", f.exif["Model"])
        }
    }

    @Test fun refusesWhatItCannotRead() {
        assertNull(Dng.read(dng(ByteOrder.LITTLE_ENDIAN, compression = 7)))
        assertNull(Dng.read(ByteBuffer.wrap(ByteArray(64) { 0xff.toByte() })))
        // Damaged files must fail cleanly: an exception the app catches, never a hang or a huge allocation.
        val rng = java.util.Random(4); val good = dng(ByteOrder.LITTLE_ENDIAN)
        repeat(3000) { val bad = ByteBuffer.wrap(good.array().copyOf(if (it % 3 == 0) 1 + rng.nextInt(39999) else 40000)); repeat(5) { bad.put(rng.nextInt(minOf(1500, bad.capacity())), rng.nextInt(256).toByte()) }
            try { Dng.read(bad) } catch (_: RuntimeException) { } }
    }
}
