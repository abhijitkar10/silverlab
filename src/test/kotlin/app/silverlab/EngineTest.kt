package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

private fun r(c: Int) = c shr 16 and 255
private fun g(c: Int) = c shr 8 and 255
private fun b(c: Int) = c and 255
private fun List<Double>.sd(): Double { val m = average(); return sqrt(sumOf { (it - m) * (it - m) } / size) }

/** GBRG frame, like the S26 main camera, already neutral. */
fun frame(w: Int, h: Int, ev: Float = 8f, noise: Float = 0f, seed: Long = 1, light: (Int, Int, Int) -> Float): RawFrame {
    val rng = java.util.Random(seed)
    val d = ShortArray(w * h) { val x = it % w; val y = it / w
        val v = light(x, y, RawFrame.MOSAIC[2][(y and 1) * 2 + (x and 1)])
        ((v + noise * rng.nextGaussian().toFloat()).coerceIn(0f, 1f) * 959 + 64.5f).toInt().toShort() }
    return RawFrame(d, w, h, 2, FloatArray(4) { 64f }, 1023f, floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), ev, 90)
}

class EngineTest {
    @Test fun curvesMatchTheMakersCharts() {
        val films = mapOf("PORTRAIT" to PORTRAIT, "GOLDEN" to GOLDEN, "VIVID" to VIVID, "NIGHT" to NIGHT, "CHROME" to CHROME, "STREET" to STREET)
        val lines = javaClass.getResource("/curves.csv")!!.readText().trim().lines(); assertEquals(160, lines.size)
        for (line in lines) {
            val v = line.split(","); val layer = max(0, "RGB".indexOf(v[1]))
            assertEquals(line, v[3].toDouble(), Engine.stock(films[v[0]]!!).density(layer, v[2].toDouble()), .025)
        }
    }

    /** Light measured in RAW files from the real cameras, and the colour their own JPEGs gave it. */
    @Test fun digicamsMatchTheRealCameras() {
        val cams = mapOf("CRISP" to CRISP, "PUNCHY" to PUNCHY, "SUNNY" to SUNNY, "MELLOW" to MELLOW)
        val off = javaClass.getResource("/digicams.csv")!!.readText().trim().lines().map { it.split(",") }.groupBy({ it[0] }) { v ->
            val c = Engine.patch(cams[v[0]]!!, v[1].toFloat(), v[2].toFloat(), v[3].toFloat()); listOf(r(c) - v[4].toInt(), g(c) - v[5].toInt(), b(c) - v[6].toInt()).map(::abs) }
        assertEquals(cams.keys, off.keys)
        for ((cam, o) in off) { // Very saturated blues and yellows miss by more: one matrix can't copy how the cameras squeezed those in.
            val all = o.flatten().sorted(); println("$cam off by ${all.average()} on average, 19 in 20 within ${all[all.size * 19 / 20]}, over ${o.size} colours")
            assertTrue(cam, all.average() < 4 && all[all.size * 19 / 20] <= 12) }
    }

    @Test fun digicamsBlowOutAndSpeckle() {
        for (cam in DIGICAMS) {
            assertEquals(255, g(Engine.patch(cam, 1.6f, 1.6f, 1.6f))); assertTrue(g(Engine.patch(PORTRAIT, 1.6f, 1.6f, 1.6f)) < 253)
            val sd = Engine.develop(frame(4080, 256) { _, _, _ -> .18f }, cam, 1f).map { g(it).toDouble() }.sd(); println("${cam.name} noise $sd"); assertTrue("${cam.name} $sd", sd in 1.5..9.0)
        }
    }

    @Test fun greyStaysGreyAndBrightnessRises() {
        for (film in LOOKS) {
            val c = Engine.patch(film, .18f / film.balance[0], .18f / film.balance[1], .18f / film.balance[2])
            listOf(r(c), g(c), b(c)).forEach { assertEquals(film.name, 118.0, it.toDouble(), 5.0) }
            val w = Engine.patch(film, 1f / film.balance[0], 1f / film.balance[1], 1f / film.balance[2]); val rgb = listOf(r(w), g(w), b(w))
            assertTrue("${film.name} white $rgb", rgb.max() - rgb.min() <= 13)
            val ramp = (0..40).map { val e = .002f * 1.2f.pow(it); g(Engine.patch(film, e, e, e)) }
            assertEquals("${film.name} must brighten with light", ramp.sorted(), ramp)
            assertTrue("${film.name} $ramp", ramp.first() < 25 && ramp.last() > 235)
        }
    }

    @Test fun mosaicKeepsColours() {
        val patch = floatArrayOf(.4f, .2f, .1f)
        for (film in LOOKS) {
            val f = frame(256, 192) { _, _, c -> patch[c] }; val want = Engine.patch(film, patch[0], patch[1], patch[2])
            for (px in listOf(Engine.develop(f, film, 1f), Engine.proof(f, film, 1f)))
                listOf(r(want) to px.map { r(it) }, g(want) to px.map { g(it) }, b(want) to px.map { b(it) }).forEach { (e, a) -> assertEquals(film.name, e.toDouble(), a.average(), 3.0) }
        }
    }

    @Test fun grainStrengthMatchesTheRating() {
        for (film in FILMS + REEL) {
            val um = film.frameUm / min(4080, film.width); val s = Engine.stock(film); val tiles = Engine.Grain(film, um).tiles
            tiles.forEach { assertEquals(1f, Engine.Grain.aperture(it, um), .01f) }
            for (c in 0 until s.layers) {
                // Find the exposure where this layer sits 1 above clear film, then measure through the aperture.
                val clear = if (film.reversal) (0..2).sumOf { film.curves[c][it * 3].toDouble() } else 0.0
                val slot = (0 until s.table[c].size / 4).minBy { abs(abs(clear - (s.table[c][it * 4] * s.slope[c] + s.grey[c])) - 1) } * 4
                val rms = sqrt((0..2).sumOf { (s.table[c][slot + 1 + it] * s.slope[c]).toDouble().pow(2) }) * 1000
                assertEquals("${film.name} layer $c", film.rms[c].toDouble(), rms, film.rms[c] * .03)
            }
        }
    }

    @Test fun grainClumpsAndFollowsTheFilm() {
        fun grain(film: Film, light: Float) = Engine.develop(frame(4080, 256) { _, _, _ -> light }, film, 1f).map { g(it).toDouble() }
        fun clump(o: List<Double>): Double { val m = o.average(); return (0 until o.size - 1).sumOf { (o[it] - m) * (o[it + 1] - m) } / o.size / o.sd().pow(2) }
        val street = grain(STREET, .18f); val vivid = grain(VIVID, .18f)
        assertTrue("street ${street.sd()} portrait ${grain(PORTRAIT, .18f).sd()} vivid ${vivid.sd()}", street.sd() > grain(PORTRAIT, .18f).sd() && grain(PORTRAIT, .18f).sd() > vivid.sd() && vivid.sd() > 1)
        assertTrue("clumping ${clump(street)} vs ${clump(vivid)}", clump(street) > .25 && clump(street) > clump(vivid))
        // Nothing repeats: a patch must not match the one a tile further along.
        val m = street.average(); val again = (0 until 3000).sumOf { (street[it] - m) * (street[it + 512] - m) } / 3000 / street.sd().pow(2)
        assertTrue("repeat $again", abs(again) < .1)
    }

    /** Across the edge of a dark and a bright half, how far it takes to get from a tenth to nine tenths of the way, in 720ths of the long edge. */
    private fun spread(v: List<Double>, long: Int): Double { val a = v.take(v.size / 8).average(); val b = v.takeLast(v.size / 8).average()
        fun at(k: Double) = v.indices.first { (v[it] - a) / (b - a) > k }.let { it - ((v[it] - a) / (b - a) - k) / ((v[it] - v[it - 1]) / (b - a)) }
        return (at(.9) - at(.1)) * 720 / long }

    @Test fun camcordersSmearAlongTheLines() {
        // Held upright, the sensor is on its side: lines run down its columns, and the edge must smear that way.
        val red = floatArrayOf(.15f, .05f, .04f); val blue = floatArrayOf(.20f, .50f, .60f)
        val f = frame(2880, 2160) { _, y, c -> if (y < 1080) red[c] else blue[c] }
        val edges = CAMCORDERS.associateWith { film ->
            val s = Engine.fit(f, film); val o = Engine.develop(s, film, 1f); assertEquals(film.width, s.width); assertEquals(s.width * s.height, o.size)
            // Upright, x runs from the sensor's last row to its first.
            fun line(v: (Int) -> Double) = (0 until s.height).map { x -> (0 until s.width).sumOf { v(o[(s.height - 1 - x) * s.width + it]) } / s.width }
            spread(line { .299 * r(it) + .587 * g(it) + .114 * b(it) }, s.width) to spread(line { (r(it) - b(it)).toDouble() }, s.width) }
        println(edges.map { (k, v) -> "${k.name}: brightness %.1f, colour %.1f".format(v.first, v.second) })
        for ((film, e) in edges) film.digital?.tape?.let { assertEquals(film.name, it.smear.toDouble(), e.second, it.smear * .25 + 1) }
        assertTrue(edges[TAPE]!!.second < edges[FAMILY]!!.second && edges[FAMILY]!!.second < edges[FUZZY]!!.second)
        assertTrue("small film is softer than 35mm", edges[REEL]!!.first > 3)
    }

    @Test fun tapeNoiseIsStreakyAndSmallFilmIsGrainy() {
        val f = frame(4080, 1024) { _, _, _ -> .18f }.let { RawFrame(it.data, it.width, it.height, it.cfa, it.black, it.white, it.gains, it.matrix, it.ev, 0) }
        fun noise(film: Film): Triple<Double, Double, Double> { val s = Engine.fit(f, film); val v = Engine.develop(s, film, 1f).map { g(it).toDouble() }; val m = v.average()
            fun alike(step: Int) = (0 until v.size - step).sumOf { (v[it] - m) * (v[it + step] - m) } / v.size / v.sd().pow(2)
            return Triple(v.sd(), alike(4), alike(4 * s.width)).also { println("${film.name}: noise %.1f, alike 4 along %.2f, 4 down %.2f".format(it.first, it.second, it.third)) } }
        for (film in CAMCORDERS - REEL) noise(film).let { (sd, along, down) -> assertTrue(film.name, sd in .5..6.0 && along > down + .1) }
        assertTrue(noise(REEL).first in 3.0..6.0)          // as measured in scans of Super 8 film
    }

    @Test fun edgesAreCrisperButFlatAreasAreNot() {
        val f = frame(4080, 256) { x, _, _ -> if (x < 2040) .1f else .3f }
        val rows = Engine.develop(f, VIVID, 1f); fun at(x: Int) = (0 until 256).map { g(rows[it * 4080 + x]).toDouble() }.average()
        val dark = at(1500); val bright = at(2600); val before = (2036..2038).map(::at).average(); val after = (2041..2043).map(::at).average()
        assertTrue("dark $dark -> $before, bright $bright -> $after", before < dark - 2 && after > bright + 2)
        assertTrue("no ugly halo", before > dark - 25 && after < bright + 25)
    }

    @Test fun nightFilmHalosAreRed() {
        val f = frame(1200, 800, 0f) { x, y, _ -> if (x in 590..610 && y in 390..410) 1f else .002f }
        val o = Engine.develop(f, NIGHT, 4f); val c = (390..410).map { o[it * 1200 + 616] }
        assertTrue(c.map { r(it) }.average() > c.map { b(it) }.average() * 1.5)
    }

    @Test fun meterHandlesEveryScene() {
        val flat = { v: Float -> FloatArray(100) { v } }
        assertEquals(1f, Engine.meter(flat(.18f), 12f, PORTRAIT), .02f)
        assertTrue("night stays darker than day", Engine.meter(flat(.02f), -2f, NIGHT) < Engine.meter(flat(.02f), 12f, NIGHT))
        assertTrue("black frame is finite", Engine.meter(flat(0f), 0f, NIGHT) <= 64f)
        val sky = FloatArray(100) { if (it < 20) 1f else .001f }
        assertTrue("slide film protects a bright sky more", Engine.meter(sky, 12f, CHROME) < Engine.meter(sky, 12f, PORTRAIT))
        for (ev in -4..16) for (n in 0..1) assertTrue(suggest(ev.toFloat(), n).isNotEmpty())
        assertEquals(PORTRAIT, suggest(12f, 2).first())
        assertTrue(SHOTS.map { it.second }.containsAll(LOOKS))
    }

    @Test fun ordinaryPicturesWork() {
        val f = PictureFrame(IntArray(320 * 240) { if (it % 320 < 160) -0x7f7f80 else -1 }, 320, 240)
        val o = Engine.develop(f, PORTRAIT, Engine.meter(f, PORTRAIT)); assertEquals(320 * 240, o.size)
        assertTrue(g(o[100 * 320 + 300]) > g(o[100 * 320 + 20]) + 30)
    }

    @Test fun spotsGreensAndBlues() {
        assertTrue(natural(IntArray(100) { if (it < 60) 0x3060A0 else 0x808080 })); assertTrue(natural(IntArray(100) { 0x406020 }))
        assertFalse(natural(IntArray(100) { 0x909090 })); assertFalse(natural(IntArray(100) { 0xB08060 }))
        assertEquals(CHROME, suggest(14f, natural = true).first())
    }

    /** With no forward matrix, one worked out from the colour matrix must still map grey to grey. */
    @Test fun colourMatricesKeepGreyGrey() {
        val camera = floatArrayOf(.9f, -.3f, -.1f, -.4f, 1.3f, .1f, -.05f, .2f, .6f); val warm = floatArrayOf(1.1f, -.5f, 0f, -.4f, 1.2f, .2f, 0f, .2f, .5f)
        val neutral = listOf(.6f, 1f, .7f)
        val one = RawFrame.colour(neutral, 21, null, null, camera, null)
        for (row in 0..2) assertEquals(1f, one[row * 3] + one[row * 3 + 1] + one[row * 3 + 2], .02f)
        // The order the two calibrations are listed in must not matter.
        val f1 = floatArrayOf(.6f, .3f, .06f, .3f, .7f, 0f, .02f, .1f, .7f); val f2 = floatArrayOf(.7f, .2f, .06f, .3f, .7f, 0f, .02f, .2f, .6f)
        assertArrayEquals(RawFrame.colour(neutral, 21, f1, f2, camera, warm), RawFrame.colour(neutral, 17, f2, f1, warm, camera), 1e-5f)
    }

    @Test fun fullSizePhotoSpeed() {
        val f = frame(4080, 3060) { x, y, c -> ((x / 40 + y / 40) % 5 + c * .3f) * .12f }
        repeat(2) { n -> val t = System.nanoTime(); Engine.develop(f, FILMS[n], Engine.meter(f, FILMS[n])); println("12MP ${FILMS[n].name} in ${(System.nanoTime() - t) / 1000000} ms") }
    }
}
