package app.silverlab

import org.junit.Assert.*
import org.junit.Test

class CameraTest {
    private fun zooms(vararg all: Seen) = choose(all.toList()).map { (s, z) -> if (s.front) "Front" else "$z" }

    @Test fun lensesAreNamedByHowFarTheyReach() {
        val wide = Seen(false, .8f, true); val main = Seen(false, 1.4f, true); val tele = Seen(false, 4.2f, true); val selfie = Seen(true, .9f, true)
        assertEquals(listOf("1.0", "0.6", "3.0", "Front"), zooms(main, selfie, wide, tele, Seen(true, .7f, true), Seen(false, 1.41f, true)))
        assertEquals(listOf("Front"), zooms(selfie)); assertEquals(emptyList<String>(), zooms())
        assertEquals(listOf("1.0"), zooms(Seen(false, 0f, false), Seen(false, 0f, false)))              // a phone that says nothing about its lenses
    }

    /** RAW wins, wherever on the phone it is hidden, and a helper camera that sees the same as another isn't offered twice. */
    @Test fun rawIsChosenOverTheSameLensWithoutIt() {
        val logical = Seen(false, 1.4f, false); val inside = Seen(false, 1.4f, true); val macro = Seen(false, 1.6f, false); val wide = Seen(false, .8f, false)
        val all = choose(listOf(logical, macro, inside, wide)); assertEquals(listOf(inside, wide), all.map { it.first })
        assertEquals(listOf(logical, wide), choose(listOf(logical, macro, wide)).map { it.first })        // no RAW at all still leaves every useful lens
        val far = Seen(false, 4.2f, true); assertEquals(listOf(logical, far), choose(listOf(logical, far)).map { it.first })     // the main camera comes first even if only another has RAW
    }

    @Test fun picturesKeepTheirShape() {
        assertEquals(4080 to 3060, fit(listOf(4080 to 3060, 4080 to 2296, 1920 to 1080), 4080))
        assertEquals(4096 to 3072, fit(listOf(8192 to 6144, 4096 to 3072), 4080)); assertEquals(8192 to 6144, fit(listOf(8192 to 6144), 4080))       // no more pixels than needed
        assertEquals(960 to 720, fit(listOf(1920 to 1080, 1280 to 720, 960 to 720, 640 to 480), 960))
        assertEquals(1920 to 1440, fit(listOf(2688 to 1512, 1920 to 1440), 2016))                          // 4:3 sees more, so a slightly smaller one is better
        assertEquals(1920 to 1080, fit(listOf(1920 to 1080, 640 to 480), 4080)); assertNull(fit(emptyList(), 960))        // but not a tiny one
    }

    @Test fun coveredPixelsAndOtherShapesAreCutOff() {
        assertArrayEquals(intArrayOf(0, 0, 4080, 3060), area(4080, 3060, null)); assertArrayEquals(intArrayOf(0, 0, 4080, 3072), area(4080, 3072, intArrayOf(0, 0, 4080, 3072)))
        assertArrayEquals(intArrayOf(8, 12, 4032, 3024), area(4048, 3044, intArrayOf(7, 12, 4041, 3036)))  // starts on an even pixel, so red stays red
        assertArrayEquals(intArrayOf(480, 0, 2880, 2160), area(3840, 2160, null)); assertArrayEquals(intArrayOf(0, 380, 3040, 2280), area(3040, 3040, null))
        assertArrayEquals(intArrayOf(0, 0, 4000, 3000), area(4000, 3000, intArrayOf(0, 0, 0, 0)))          // a nonsense answer is ignored
    }

    @Test fun burstsFitInMemory() {
        assertEquals(8, room(8, 12_500_000, 512L shl 20)); assertEquals(1, room(1, 12_500_000, 512L shl 20))
        assertEquals(1, room(8, 12_500_000, 256L shl 20)); assertEquals(1, room(8, 50_000_000, 512L shl 20)); assertTrue(room(8, 8_000_000, 256L shl 20) in 2..8)
    }

    /** A grey card through a lens that darkens the corners, each colour differently, comes out even: also in a frame with covered pixels round the edge, for each order of the mosaic. */
    @Test fun darkCornersAreEvenedOut() {
        val over = 5; val down = 4; val map = FloatArray(over * down * 4) { i -> val x = i / 4 % over - 2f; val y = i / 4 / over - 1.5f; 1 + (x * x + y * y) * (.1f + .05f * (i % 4)) }
        val lit = intArrayOf(8, 12, 408, 312); val area = area(416, 320, lit); val (left, top, w, h) = area; val black = floatArrayOf(60f, 64f, 66f, 70f)
        for (mosaic in RawFrame.MOSAIC) {
            val data = ShortArray(w * h) { i -> val x = i % w + left; val y = i / w + top; val c = mosaic[y % 2 * 2 + x % 2].let { if (it == 1) 1 + y % 2 else if (it == 2) 3 else 0 }
                val u = (x - 8f) / 399 * 4; val v = (y - 12f) / 299 * 3; val l = minOf(u.toInt(), 3); val t = minOf(v.toInt(), 2); fun g(a: Int, b: Int) = map[(b * over + a) * 4 + c]
                val gain = (g(l, t) * (1 - u + l) + g(l + 1, t) * (u - l)) * (1 - v + t) + (g(l, t + 1) * (1 - u + l) + g(l + 1, t + 1) * (u - l)) * (v - t)
                Math.round(black[y % 2 * 2 + x % 2] + 8000 / gain).toShort() }
            val s = Shade.of(over, down, map, mosaic, area, lit)!!; data[5] = 16000; s.even(data, w, h, black, 16000f); assertEquals(16000, data[5].toInt())       // white stays white
            for (i in data.indices) if (i != 5) assertEquals(8000 + black[i / w % 2 * 2 + i % w % 2], data[i].toFloat(), 3f)
        }
        assertNull(Shade.of(1, 1, FloatArray(4) { 1f }, RawFrame.MOSAIC[0], area, lit)); assertNull(Shade.of(over, down, FloatArray(80) { 1f }, RawFrame.MOSAIC[0], area, lit))       // Samsung's say nothing is left to do
    }

    /** A phone that describes its colours wrongly: the clip takes the phone's word for grey, as photos do, and other phones' clips stay as they were. */
    @Test fun clipsCheckTheirWhiteToo() {
        val eye = Eye(21, null, null, floatArrayOf(.9f, -.3f, -.1f, -.4f, 1.3f, .1f, -.05f, .2f, .6f), null); val ours = White.estimate(FloatArray(48 * 36 * 3) { .2f }, 8f, eye); val far = floatArrayOf(ours[0] * 3, 1f, ours[2] / 2)
        fun white(grey: FloatArray?) = Print(List(3) { Print.Moment(it * 100_000_000L, 1f, 8f, 0, FloatArray(48 * 36 * 3) { .2f }, grey) }, listOf(eye), FILMS[0]).at(0).first
        assertArrayEquals(ours, white(null), 1e-4f); assertArrayEquals(ours, white(floatArrayOf(ours[0] * 1.1f, 1f, ours[2])), 1e-4f); assertArrayEquals(far, white(far), 1e-4f)
        assertSame(eye, eye.with(null)); assertNull(Eye.of(eye.toString()).shot)
    }

    /** However a phone turns or mirrors its picture for the screen, the sensor's own view comes out. Shapes that aren't 4:3 lose their ends, not their proportions. */
    @Test fun processedPicturesAreSeenAsTheSensorSawThem() {
        for (turn in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val m = spread(Look.place(turn, mirror), 960, 720)
            for ((x, y) in listOf(0f to 0f, .2f to .7f, 1f to 1f)) { val (a, b) = Look.move(m, x, y); assertEquals(x, a, 1e-6f); assertEquals(y, b, 1e-6f) }
        }
        val m = spread(Look.place(90), 1920, 1080); assertEquals(.125f to 0f, Look.move(m, 0f, 0f)); assertEquals(.875f to 1f, Look.move(m, 1f, 1f))
    }
}
