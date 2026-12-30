package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class GradeTest {
    private fun rgb(r: Int, g: Int, b: Int) = -0x1000000 or (r shl 16) or (g shl 8) or b
    private fun parts(p: Int) = intArrayOf(p shr 16 and 255, p shr 8 and 255, p and 255)
    private val day = frame(64, 64) { _, _, _ -> .2f }
    /** A picture whose brightness runs from dark to light, with a share of it in one colour. */
    private fun scene(r: Float, g: Float, b: Float, share: Float = .6f, people: Boolean = false, f: Frame = day, dim: Float = 1f) = Scene(IntArray(4000) {
        val v = (30 + 200 * (it % 100) / 99f) * dim; if (it / 4000f < share) rgb((v * r).toInt(), (v * g).toInt(), (v * b).toInt()) else rgb(v.toInt(), v.toInt(), v.toInt()) }, f, people)
    private fun cube(size: Int, rows: Int = size * size * size, head: String = "") = sequence {
        yield("\uFEFFTITLE \"Test\""); yield("# a note"); yield("LUT_3D_SIZE $size"); if (head.isNotEmpty()) yield(head); yield("")
        for (i in 0 until rows) yield("${i % size / (size - 1f)}\t${i / size % size / (size - 1f)}  ${i / size / size / (size - 1f)}")
    }
    private fun refuses(why: String, lines: Sequence<String>) = assertTrue(assertThrows(IllegalArgumentException::class.java) { Lut.read(lines) }.message!!.contains(why))

    @Test fun aLutThatChangesNothingChangesNothing() {
        val px = IntArray(5000) { rgb(it * 7 % 256, it * 13 % 256, it * 29 % 256) }
        for (lut in listOf(Lut.bake {}, Lut.read(cube(2)), Lut.read(cube(17)))) assertArrayEquals(px, px.clone().also(lut::apply))
    }
    @Test fun lutKeepsRedGreenAndBlueApart() {
        val swap = Lut.bake(9) { c -> val r = c[0]; c[0] = c[2]; c[2] = r }; val px = intArrayOf(rgb(200, 90, 10)).also(swap::apply)
        assertEquals(rgb(10, 90, 200), px[0])
    }
    @Test fun refusesBadLutFilesWithAReason() {
        refuses("3D", sequenceOf("LUT_1D_SIZE 16", "0 0 0")); refuses("incomplete", cube(5, rows = 100)); refuses("damaged", cube(2, rows = 7) + "0.1 nan 0.2")
        refuses("isn't a LUT", sequenceOf("hello")); refuses("isn't a LUT", emptySequence()); refuses("isn't a LUT", cube(2, rows = 9))
        refuses("size", sequenceOf("LUT_3D_SIZE 100000")); refuses("video", cube(2, head = "DOMAIN_MAX 4 4 4"))
    }

    @Test fun cleanKeepsGreyGreyAndEveryGradeKeepsOrder() {
        val s = scene(1f, .7f, .4f)
        for (g in GRADES) {
            val lut = edit(s, g, 1f); val px = IntArray(256) { rgb(it, it, it) }.also(lut::apply); val y = px.map { p -> parts(p).let { .2126 * it[0] + .7152 * it[1] + .0722 * it[2] } }
            for (i in 1..255) assertTrue("${g.name} turns brighter greys darker at $i", y[i] >= y[i - 1] - 1.0)
            assertTrue("${g.name} is flat", y[255] - y[0] > 150)
            if (g.name in listOf("Clean", "Noir")) px.forEach { p -> assertTrue("${g.name} tints grey", parts(p).let { it.max() - it.min() } <= 2) }
        }
    }
    @Test fun strengthZeroIsJustTheBasics() {
        val s = scene(1f, .7f, .4f); val a = edit(s, GRADES[0], 1f).data; for (g in GRADES) assertArrayEquals(a, edit(s, g, 0f).data, 1e-5f)
    }

    @Test fun suggestionsFollowTheScene() {
        val night = frame(64, 64, ev = -1f) { _, _, _ -> .2f }
        fun top(s: Scene) = recommend(s).take(3).map { it.grade.name }
        assertEquals("Golden", top(scene(1f, .65f, .3f))[0]); assertEquals("Moody", top(scene(.55f, 1f, .4f))[0]); assertEquals("Alpine", top(scene(.45f, .7f, 1f))[0])
        assertEquals("Neon", top(scene(1f, .25f, .7f, f = night, dim = .6f))[0]); assertTrue("Noir" in top(scene(1f, 1f, 1f)))
        assertTrue("Clean" in top(scene(1f, .75f, .6f, share = .3f, people = true)))
        for (s in listOf(scene(1f, .65f, .3f), scene(1f, 1f, 1f), Scene(IntArray(4000) { -0x1000000 }, day, false), Scene(IntArray(50) { -1 }, day, true)))
            recommend(s).forEach { assertTrue("${it.grade.name} ${it.score} ${it.strength}", it.score.isFinite() && it.strength in .4f..1f) }
    }

    @Test fun dodgingOpensShadowsAndHoldsSkies() {
        val f = frame(512, 512) { _, y, _ -> if (y < 256) .8f else .01f }; val w = f.width / Q; val h = f.height / Q
        dodge(f, 0f).forEach { assertEquals(1f, it, 0f) }
        val m = dodge(f); val sky = m[h / 4 * w + w / 2]; val ground = m[h * 3 / 4 * w + w / 2]
        assertTrue("sky $sky ground $ground", sky < .9f && ground > 1.1f)
        // No halo: the sky doesn't get darker, or the ground lighter, just beside the edge, and the change is over within three steps.
        for (y in h / 2 - 12 until h / 2) assertTrue(m[y * w + w / 2] > sky * .95f); for (y in h / 2 until h / 2 + 12) assertTrue(m[y * w + w / 2] < ground * 1.05f)
        assertEquals(1f, m[(h / 2 - 4) * w + w / 2] / sky, .08f); assertEquals(1f, m[(h / 2 + 3) * w + w / 2] / ground, .08f)
        val flat = dodge(frame(512, 512) { _, _, _ -> .2f }); assertEquals(1f, flat[h / 2 * w + w / 2], .02f); assertTrue(flat.all { it in .8f..1.05f })
    }
    @Test fun lightMapReachesThePhoto() {
        val f = frame(512, 512) { _, _, _ -> .1f }; val n = f.width / Q * (f.height / Q); fun mean(l: FloatArray?) = Engine.develop(f, FILMS[0], 1f, light = l).map { parts(it)[1] }.average()
        val plain = mean(null); assertEquals(plain, mean(FloatArray(n) { 1f }), .01); assertTrue(mean(FloatArray(n) { 2f }) > plain + 15); assertTrue(mean(FloatArray(n) { .5f }) < plain - 15)
    }
    @Test fun originalAddsNoFilm() {
        val px = IntArray(128 * 128) { rgb(it * 7 % 256, it * 13 % 256, it * 29 % 256) }; val f = PictureFrame(px, 128, 128); fun lit(l: Float) = Engine.develop(f, ORIGINAL, f.gain, light = FloatArray(32 * 32) { l })
        assertArrayEquals(px, Engine.develop(f, ORIGINAL, f.gain)); assertEquals(32 * 32, Engine.proof(f, ORIGINAL, f.gain).size)
        val up = lit(2f); val down = lit(.5f)
        for (i in px.indices) for (c in 0..2) { val v = parts(px[i])[c]; val a = parts(up[i])[c]; val b = parts(down[i])[c]; assertTrue("$v became $a and $b", if (v == 0 || v == 255) a == v && b == v else a >= v && b <= v) }
    }
    @Test fun peopleInDimPlacesGetLightButNightStaysDark() {
        // Black sky on the left, someone in the shade in the middle, a lit sign on the right.
        val f = PictureFrame(IntArray(768 * 512) { val v = intArrayOf(12, 65, 250)[it % 768 / 256]; rgb(v, v, v) }, 768, 512); val m = dodge(f); fun at(x: Int) = m[f.height / Q / 2 * (f.width / Q) + x / Q]
        assertTrue("person ${at(384)}", at(384) > 1.5f); assertTrue("sky ${at(128)}", at(128) < 1.3f); assertTrue("sign ${at(640)}", at(640) <= 1f)
    }
    /** Small film and camcorders shrink the photo first, so the light map has to be made for the smaller one. */
    @Test fun camcorderPhotosCanBeEditedToo() {
        val f = frame(2560, 1920) { _, y, _ -> if (y < 960) .8f else .01f }
        for (film in CAMCORDERS) {
            val s = Engine.fit(f, film); assertEquals(film.width, s.width); assertTrue("${film.name} forgets it came from the sensor", s.raw)
            fun ground(l: FloatArray?) = Engine.develop(s, film, 1f, light = l).drop(s.width * s.height * 3 / 4).map { parts(it)[1] }.average()
            val light = dodge(s); assertEquals(s.width / Q * (s.height / Q), light.size); assertTrue(film.name, ground(light) > ground(null) + 1)
        }
    }
}
