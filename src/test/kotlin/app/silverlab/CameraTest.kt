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

    /** However a phone turns or mirrors its picture for the screen, the sensor's own view comes out. Shapes that aren't 4:3 lose their ends, not their proportions. */
    @Test fun processedPicturesAreSeenAsTheSensorSawThem() {
        for (turn in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val m = spread(Look.place(turn, mirror), 960, 720)
            for ((x, y) in listOf(0f to 0f, .2f to .7f, 1f to 1f)) { val (a, b) = Look.move(m, x, y); assertEquals(x, a, 1e-6f); assertEquals(y, b, 1e-6f) }
        }
        val m = spread(Look.place(90), 1920, 1080); assertEquals(.125f to 0f, Look.move(m, 0f, 0f)); assertEquals(.875f to 1f, Look.move(m, 1f, 1f))
    }
}
