package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngTest {
    /** A minimal DNG with the tags Android writes, in two strips. [ratios], [ints] and [bytes] add tags or replace them. */
    private fun dng(order: ByteOrder = ByteOrder.LITTLE_ENDIAN, compression: Int = 1, ratios: Map<Int, DoubleArray> = emptyMap(), ints: Map<Int, IntArray> = emptyMap(), bytes: Map<Int, ByteArray> = emptyMap(), pixel: (Int) -> Int = { it % 960 }): ByteBuffer {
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
        ratios.forEach { (id, v) -> ratio(id, *v) }; ints.forEach { (id, v) -> int(id, *v) }; bytes.forEach { (id, v) -> tags[id] = { p -> b.putShort(p + 2, 7).putInt(p + 4, v.size).putInt(p + 8, free); v.forEach { b.put(free++, it) } } }
        b.putShort(8, tags.size.toShort()); tags.entries.forEachIndexed { i, (id, put) -> val p = 10 + i * 12; b.putShort(p, id.toShort()); put(p) }
        for (i in 0 until w * h) b.putShort(20000 + i * 2, pixel(i).toShort())
        return b
    }

    @Test fun readsBothByteOrders() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val f = Dng.read(dng(order)) as RawFrame
            assertEquals(listOf(80, 64, 2, 90), listOf(f.width, f.height, f.cfa, f.rotation))
            assertEquals(1023f, f.white); assertEquals(64f, f.black[3]); assertEquals(1f, f.gains.min(), 1e-4f); assertTrue(f.gains.all { it < 4 })
            assertTrue(f.data.indices.all { f.data[it].toInt() == it % 960 })
            assertEquals(brightness(1.8, .01, 100.0), f.ev, .01f); assertEquals("Cam", f.exif["Model"])
        }
    }

    @Test fun ignoresTagsWithNothingInThem() { val f = Dng.read(dng(ints = mapOf(50712 to IntArray(0)))) as RawFrame; assertTrue(f.data.indices.all { f.data[it].toInt() == it % 960 }) }

    @Test fun refusesShuffledRows() = assertNull(Dng.read(dng(ints = mapOf(50975 to intArrayOf(2)))))

    /** New iPhones say how they balanced the sensor's colours, but not how this phone differs from its model. */
    @Test fun balancesColoursTheCameraAlreadyScaled() {
        val plain = doubleArrayOf(.9, -.3, -.1, -.4, 1.3, .1, -.05, .2, .6); val by = doubleArrayOf(1.2, 1.0, .8)
        val told = Dng.read(dng(ratios = mapOf(50727 to by))) as RawFrame; val done = Dng.read(dng(ratios = mapOf(50721 to DoubleArray(9) { plain[it] * by[it / 3] }))) as RawFrame; val off = Dng.read(dng()) as RawFrame
        assertArrayEquals(done.gains, told.gains, 2e-3f); assertFalse(off.gains.contentEquals(told.gains))
    }

    @Test fun trustsThePhoneOnlyWhenOursIsFarOff() {
        val colour = floatArrayOf(.9f, -.3f, -.1f, -.4f, 1.3f, .1f, -.05f, .2f, .6f); fun eye(shot: FloatArray?) = Eye(21, null, null, colour, null, shot)
        val ours = White.estimate(FloatArray(300) { floatArrayOf(.2f, .4f, .25f)[it % 3] }, 12f, eye(null)); fun with(k: Float) = White.estimate(FloatArray(300) { floatArrayOf(.2f, .4f, .25f)[it % 3] }, 12f, eye(floatArrayOf(ours[0] * k * 2, 2f, ours[2] * 2)))
        assertArrayEquals(ours, with(1.3f), 0f); assertArrayEquals(floatArrayOf(ours[0] * 2, 1f, ours[2]), with(2f), 1e-5f)
    }

    @Test(expected = IllegalArgumentException::class) fun refusesValuesOnACurve() { Dng.read(dng(bytes = mapOf(51009 to ByteBuffer.allocate(20).putInt(1).putInt(8).array()))) }

    /** A sensor that stops before the white level it claims: a third of the picture sits at one number, with a little noise above it or a lot. */
    @Test fun findsWhereTheSensorStops() {
        fun white(top: Int, over: Int = 0) = (Dng.read(dng(pixel = { if (it % 3 == 0) top else if (it < over) 1000 else it % 700 })) as RawFrame).white
        assertEquals(900f, white(900)); assertEquals(900f, white(900, 40)); assertEquals(1023f, white(900, 2000)); assertEquals(1023f, white(1023)); assertEquals(1023f, white(500))
    }

    /** Opcode 3: the corners get twice the light, and the middle keeps its own. */
    @Test fun evensOutCornersByCurve() {
        val o = ByteBuffer.allocate(4 + 16 + 56).putInt(1).putInt(3).putInt(0x01030000).putInt(0).putInt(56); for (v in listOf(1.0, 0.0, 0.0, 0.0, 0.0, .5, .5)) o.putDouble(v)
        val f = Dng.read(dng(bytes = mapOf(51022 to o.array()))) as RawFrame; fun gain(x: Int, y: Int) = ((f.data[y * 80 + x].toInt() and 0xffff) - 64f) / ((y * 80 + x) % 960 - 64)
        assertEquals(1f, gain(40, 32), .01f); assertEquals(2f, gain(79, 1), .15f); assertEquals(1 + 20.5f * 20.5f / (40 * 40 + 32 * 32), gain(60, 32), .02f)
    }

    /** Lossless JPEG as phones write it: [n] values side by side, each guessed from its left and upper neighbours by rule [guess]. */
    private fun ljpeg(v: IntArray, w: Int, n: Int, guess: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val h = v.size / w / n; fun put(vararg x: Int) = x.forEach { out.write(it) }
        put(0xff, 0xd8, 0xff, 0xc3, 0, 8 + 3 * n, 14, h shr 8, h and 255, w shr 8, w and 255, n); repeat(n) { put(it, 0x11, 0) }
        put(0xff, 0xc4, 0, 19 + 16, 0); put(0, 0, 0, 0, 15, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0); repeat(16) { put(it) }     // sizes 0 to 14 take 5 bits, 15 takes 13
        put(0xff, 0xda, 0, 6 + 2 * n, n); repeat(n) { put(it, 0) }; put(guess, 0, 0)
        var pool = 0L; var have = 0; fun bits(x: Int, count: Int) { pool = pool shl count or (x.toLong() and (1L shl count) - 1); have += count; while (have >= 8) { have -= 8; val b = (pool shr have).toInt() and 255; put(b); if (b == 255) put(0) } }
        for (y in 0 until h) for (x in 0 until w) for (c in 0 until n) { fun at(dx: Int, dy: Int) = v[((y - dy) * w + x - dx) * n + c]
            val g = if (x == 0 && y == 0) 1 shl 13 else if (y == 0) at(1, 0) else if (x == 0) at(0, 1) else when (guess) { 1 -> at(1, 0); 2 -> at(0, 1); 3 -> at(1, 1); 4 -> at(1, 0) + at(0, 1) - at(1, 1)
                5 -> at(1, 0) + (at(0, 1) - at(1, 1) shr 1); 6 -> at(0, 1) + (at(1, 0) - at(1, 1) shr 1); else -> at(1, 0) + at(0, 1) shr 1 }
            val d = v[(y * w + x) * n + c] - g; val size = 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(d)); if (size < 15) bits(size, 5) else bits(15 shl 8, 13); if (size > 0) bits(if (d < 0) d - 1 else d, size) }
        bits(-1, 7); put(0xff, 0xd9); return out.toByteArray()
    }

    @Test fun undoesLosslessJpeg() {
        val rng = java.util.Random(2); val v = IntArray(48 * 40 * 3) { if (it % 7 == 0) rng.nextInt(16384) else 3000 + it / 9 + rng.nextInt(90) }
        for (guess in 1..7) for (n in 1..3) { val got = ArrayList<Int>(); Ljpeg.read(ByteBuffer.wrap(ljpeg(v, v.size / 40 / n, n, guess)), 48 * 3) { r -> r.forEach { got += it.toInt() } }; assertEquals("rule $guess, $n side by side", v.toList(), got) }
    }

    @Test fun refusesWhatItCannotRead() {
        assertNull(Dng.read(dng(ByteOrder.LITTLE_ENDIAN, compression = 8)))
        assertNull(Dng.read(ByteBuffer.wrap(ByteArray(64) { 0xff.toByte() })))
        // Damaged files must fail cleanly: an exception the app catches, never a hang or a huge allocation.
        val rng = java.util.Random(4); val good = dng(ByteOrder.LITTLE_ENDIAN)
        repeat(3000) { val bad = ByteBuffer.wrap(good.array().copyOf(if (it % 3 == 0) 1 + rng.nextInt(39999) else 40000)); repeat(5) { bad.put(rng.nextInt(minOf(1500, bad.capacity())), rng.nextInt(256).toByte()) }
            try { Dng.read(bad) } catch (_: RuntimeException) { } }
    }
}
