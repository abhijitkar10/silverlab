package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.*

class LightTest {
    // Invented, but typical of a phone camera: colour matrices for daylight and tungsten.
    private val eye = Eye(21, null, null, floatArrayOf(.9f, -.3f, -.1f, -.35f, 1.3f, .1f, -.05f, .2f, .6f), floatArrayOf(1.1f, -.45f, .1f, -.3f, 1.2f, .12f, 0f, .15f, .62f))
    private fun grey(kelvin: Float): FloatArray { val k = ((1e6f / kelvin - 100) / 10).roundToInt(); return eye.greys[k].let { floatArrayOf(exp(it[0]), 1f, exp(it[1])) } }
    private fun off(a: FloatArray, b: FloatArray) = maxOf(abs(log2(a[0] / b[0])), abs(log2(a[2] / b[2])))
    /** A room or street of mostly dull colours, some strong ones, lit by [lamp]. */
    private fun scene(lamp: FloatArray, strong: Float = .3f) = java.util.Random(3).let { r -> FloatArray(48 * 36 * 3).also { g -> for (i in 0 until 48 * 36) {
        val spread = if (r.nextFloat() < strong) .5f else .08f; val y = .05f + .3f * r.nextFloat(); for (c in 0..2) g[i * 3 + c] = y * lamp[c] * exp(spread * r.nextGaussian().toFloat()) } } }

    @Test fun findsTheLamp() {
        assertTrue(off(White.estimate(scene(grey(5500f)), 13f, eye), grey(5500f)) < .2f)
        assertTrue(off(White.estimate(scene(grey(2900f)), 4f, eye), grey(2900f)) < .2f)
        assertTrue(off(White.estimate(scene(grey(7000f)), 10f, eye), grey(7000f)) < .25f)
    }

    /** With one colour in view, the answer has to come from the brightness, not the colour. */
    @Test fun oneColourStaysThatColour() {
        for (paint in listOf(floatArrayOf(1f, .25f, .2f), floatArrayOf(.2f, 1f, .15f), floatArrayOf(.1f, .4f, 1f))) {
            val day = grey(5400f); val n = White.estimate(FloatArray(48 * 36 * 3) { .3f * paint[it % 3] * day[it % 3] }, 13f, eye)
            assertTrue("${n.toList()}", off(n, day) < .5f)
        }
        assertTrue(White.estimate(FloatArray(300), 0f, eye).all { it.isFinite() && it > 0 })       // lens cap on
    }

    @Test fun cameraDescriptionSurvivesTheFile() { val e = Eye.of(eye.toString()); assertArrayEquals(eye.colour2, e.colour2, 0f); assertNull(e.forward1); assertEquals(21, e.light1) }

    @Test fun exposureKeepsHighlightsButNotAtAnyCost() {
        fun grid(y: Float, share: Float = 0f, bright: Float = 0f) = FloatArray(1000 * 3) { if (it / 3 < share * 1000) bright else y }
        assertEquals(1f, Exposure.change(grid(.12f)), .01f); assertEquals(4f, Exposure.change(grid(.03f)), .05f)
        assertEquals(.5f, Exposure.change(grid(.08f, .05f, 1f)), .01f)                              // sky already white: come down a stop
        assertTrue(Exposure.change(grid(.02f, .05f, .9f)) in .99f..1.2f)                            // bright sky kept
        assertTrue(Exposure.change(grid(.001f, .05f, .94f)) > .5f)                                  // a lamp at night doesn't black out the room
    }

    @Test fun shutterAvoidsFlickerAndReachesTheLight() {
        fun s(light: Double) = Exposure.shutter(light, 1 / 48.0, 1 / 24.0, .01, 1e-5..0.3, 50..3200)
        assertEquals(.02, s(4.0).first, 1e-9); assertEquals(200, s(4.0).second)
        assertEquals(.04, s(100.0).first, 1e-9); assertEquals(2500, s(100.0).second)
        assertEquals(.01, s(.6).first, 1e-9); assertEquals(.0001, s(.005).first, 1e-9)
        for (l in listOf(.001, .1, 1.0, 10.0, 60.0)) s(l).let { assertEquals(l, it.first * it.second, l * .02) }
    }

    @Test fun minutesLeftAndStops() {
        assertEquals(0, Strain.seconds(900_000_000, 15_000_000)); assertEquals(600, Strain.seconds(10_000_000_000, 15_000_000))
        fun state(free: Long = 50_000_000_000, battery: Int = 60, charging: Boolean = false, heat: Int = 0, soon: Float = .3f) = Strain(free, battery, charging, heat, soon)
        assertNull(state().stop()); assertNull(state().warning(15_000_000))
        assertNotNull(state(free = 900_000_000).stop()); assertNotNull(state(heat = 3).stop()); assertNotNull(state(soon = 1.01f).stop())
        assertNotNull(state(battery = 4).stop()); assertNull(state(battery = 4, charging = true).stop()); assertNull(state(soon = Float.NaN).stop())
        assertEquals("Phone is getting hot", state(heat = 2).warning(15_000_000)); assertNotNull(state(free = 2_000_000_000).warning(15_000_000)); assertNotNull(state(battery = 12).warning(15_000_000))
    }

    @Test fun aCutOffNegativeKeepsWhatArrived() {
        val folder = File.createTempFile("neg", "").let { it.delete(); it.mkdirs(); it }
        val n = Negative.at(folder, "SL_1"); n.set("film" to "Night 800T", "fps" to 24)
        n.Writer().use { w -> for (i in 0..9) { w.put(Negative.FRAME, i * 40L, ByteBuffer.wrap(ByteArray(1000) { b -> (b + i).toByte() })); w.put(Negative.SOUND, i * 40L, ByteBuffer.wrap(ByteArray(10))) } }
        assertEquals(10, n.all(Negative.FRAME).size); assertEquals(7.toByte(), n.all(Negative.FRAME)[7].data[0])
        RandomAccessFile(n.file, "rw").use { it.setLength(it.length() - 500) }                      // power cut in the middle of the last frame
        assertEquals(9, n.all(Negative.FRAME).size); assertEquals(360L - 40, n.all(Negative.FRAME).last().time)
        assertEquals("Night 800T", Negative.list(folder).single()["film"]); n.delete(); assertEquals(0, Negative.list(folder).size); folder.deleteRecursively()
    }

    @Test fun noticesACameraThatSlowsDown() {
        // Three seconds at full speed, then every third frame, as measured on a Galaxy S26.
        fun first(rate: Int, seconds: Int, real: (Double) -> Double): Double? { val p = Pace(rate); var t = 1.0; while (t < 1 + seconds) { if (p.slow((t * 1e9).toLong())) return t - 1; t += 1 / real(t - 1) }; return null }
        val slow = first(24, 30) { if (it < 3) 24.0 else 14.0 }!!; assertTrue("$slow", slow in 6.0..10.0)
        assertNull(first(24, 60) { 24.0 }); assertNull(first(12, 60) { 12.0 }); assertNull(first(24, 60) { if (it in 10.0..12.0) 10.0 else 24.0 })     // one hiccup is fine
    }
}
