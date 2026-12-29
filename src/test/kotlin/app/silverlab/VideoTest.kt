package app.silverlab

import org.junit.Assert.*
import org.junit.Test

class VideoTest {
    @Test fun picturesComeFromTheRightCornerOfTheSensor() {
        fun corner(turn: Int, mirror: Boolean = false) = Look.move(Look.place(turn, mirror), 0f, 0f)       // of the upright picture: its top left
        assertEquals(0f to 0f, corner(0)); assertEquals(0f to 1f, corner(90)); assertEquals(1f to 1f, corner(180)); assertEquals(1f to 0f, corner(270)); assertEquals(1f to 1f, corner(270, mirror = true))
        for (turn in listOf(0, 90, 180, 270)) { val (x, y) = Look.move(Look.place(turn), .2f, .7f); val back = Look.move(Look.place((360 - turn) % 360), x, y); assertEquals(.2f, back.first, 1e-6f); assertEquals(.7f, back.second, 1e-6f) }
    }

    @Test fun logCurveKeepsLightAndNoise() {
        for (x in listOf(-.007f, 0f, .0005f, .01f, .18f, .9f, 1f)) assertEquals(x, Curve.light(Curve.code(x)), 1e-4f)
        assertTrue(Curve.code(1f) <= 1f && Curve.code(-.008f) >= 0f); val step = 1 / 876f          // one step of 10-bit video
        assertTrue(Curve.light(Curve.code(.001f) + step) - .001f < 1e-4f); assertTrue(Curve.light(Curve.code(.5f) + step) / .5f < 1.01f)
    }

    /** Colours written by one video standard and read by another, a little too dark, come back right. */
    @Test fun chartUndoesWhatVideoDid() {
        val wrong = floatArrayOf(1.09f, -.09f, 0f, .07f, .84f, .09f, 0f, -.02f, 1.02f); fun spoil(c: FloatArray) = FloatArray(3) { r -> .97f * (0..2).sumOf { (wrong[r * 3 + it] * c[it]).toDouble() }.toFloat() - .01f }
        val m = Chart.mend(Array(12) { spoil(Chart.SPOTS[it]) }); val c = floatArrayOf(.62f, .4f, .33f); val s = spoil(c)
        for (r in 0..2) assertEquals(c[r], (0..2).sumOf { (m[r * 3 + it] * s[it]).toDouble() }.toFloat() + m[9 + r], 1e-4f)
        assertEquals(1f, Chart.mend(Array(12) { floatArrayOf(.5f, .5f, .5f) })[0], 0f)                // nothing to go by: leave it alone
    }

    /** Exposure changes in the middle of a clip mustn't show, and film keeps one white balance. */
    @Test fun clipsKeepASteadyBrightness() {
        val eye = Eye(21, null, null, floatArrayOf(.9f, -.3f, -.1f, -.35f, 1.3f, .1f, -.05f, .2f, .6f), null)
        fun clip(film: Film) = Print(List(60) { i -> val light = if (i < 30) 1f else 3f; Print.Moment(i * 160_000_000L, light, 9f, 0, FloatArray(48 * 36 * 3) { k -> .05f * light * (1 + .3f * kotlin.math.sin(k / 3 * .1f)) * floatArrayOf(.55f, 1f, .6f + i * .001f)[k % 3] }) }, listOf(eye), film)
        for (film in listOf(PORTRAIT, FAMILY)) { val p = clip(film); val (a, b) = listOf(29, 31).map { p.at(it * 160_000_000L).second }; assertEquals(1f, a / b, .03f) }
        val p = clip(PORTRAIT); assertArrayEquals(p.at(0).first, p.at(9_000_000_000).first, 0f)
    }

    /** The live look must be sent every number it declares, or it would quietly use another film's. */
    @Test fun liveLookGetsEveryNumber() {
        val asked = Regex("uniform \\w+ ([^;]+);").findAll(Look.MATHS).flatMap { it.groupValues[1].split(", ") }.toSet()
        for (film in LOOKS) assertEquals(film.name, asked, Look.numbers(film).keys + listOf("bits", "gain", "unit", "along", "phase", "shake", "at0", "at1", "at2"))
    }
}
