package app.silverlab

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.SplittableRandom
import kotlin.math.*

/**
 * Writes what this engine makes of some invented scenes, for the iPhone version's test (ios/Core/Tests) to compare with. Run it again
 * after changing how pictures look:
 *
 *     JAVA_TOOL_OPTIONS=-Dgolden=ios/Core/Tests/golden/golden.bin ./gradlew testDebugUnitTest --tests '*GoldenTest*' --rerun
 *
 * Each entry is a name, a kind (0 colours, 1 numbers, 2 sensor data, 3 text), how many there are, and every so-manieth of them.
 * With -Dgolden.step=1 nothing is left out, and -Dgolden.speed=1 times full-size photos instead.
 */
class GoldenTest {
    private val bytes = ByteArrayOutputStream(); private val out = DataOutputStream(bytes); private val step = Integer.getInteger("golden.step", 0)
    private fun head(name: String, kind: Int, n: Int, every: Int): IntProgression { out.writeUTF(name); out.writeByte(kind); out.writeInt(n); out.writeInt(every); return 0 until n step every }
    /** An odd step, so that samples wander over rows and columns. */
    private fun every(n: Int, keep: Int) = if (step > 0) step else max(1, n / keep) or 1
    private fun colours(name: String, px: IntArray, keep: Int = 2500) { for (i in head(name, 0, px.size, every(px.size, keep))) { out.writeByte(px[i] shr 16); out.writeByte(px[i] shr 8); out.writeByte(px[i]) } }
    private fun numbers(name: String, v: FloatArray, keep: Int = 1000) { for (i in head(name, 1, v.size, every(v.size, keep))) out.writeFloat(v[i]) }
    private fun sensor(name: String, v: ShortArray, keep: Int = 4000) { for (i in head(name, 2, v.size, every(v.size, keep))) out.writeShort(v[i].toInt()) }
    private fun text(name: String, v: String) { val b = v.toByteArray(); head(name, 3, b.size, 1); out.write(b) }

    // Only sums, products and square roots, which come out the same everywhere.
    private fun wave(v: Int, long: Int) = abs(v % long - long / 2) / (long / 2f)
    private val paint = arrayOf(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, .45f, .3f), floatArrayOf(.35f, .8f, .4f), floatArrayOf(.3f, .5f, 1f), floatArrayOf(.9f, .7f, .55f))
    /** Gradients, coloured squares, fine texture, a light too bright for the sensor, thin dark lines, near-black, and something that moves to [ball]. */
    private fun scene(x: Int, y: Int, w: Int, h: Int, c: Int, ball: Int): Float {
        if (y in h / 2..h / 2 + 30 && x in ball..ball + 30) return .4f * paint[1][c]
        val dx = x - w * 4 / 5; val dy = y - h / 5; if (dx * dx + dy * dy < h * h / 144) return 1.6f
        if (x < w / 6 && y > h * 2 / 3) return .0008f
        val u = x / w.toFloat(); val v = y / h.toFloat(); var l = .004f + u * u * (.9f - .7f * v)
        l *= paint[(x / 48 + y / 40) % 5][c] * (.8f + .2f * wave(x * 3 + y * 7, 58)) * (.7f + .3f * wave(x * 2 - y + 9000, 334)); return if (x % 96 < 3) l * .2f else l
    }
    private val lamp = floatArrayOf(.55f, 1f, .62f)
    private fun mosaic(w: Int, h: Int, cfa: Int, black: Int, white: Int, light: Float, noise: Float, seed: Long, dx: Int = 0, dy: Int = 0, ball: Int = 200): ShortArray {
        val rng = SplittableRandom(seed)
        return ShortArray(w * h) { val x = it % w; val y = it / w; val c = RawFrame.MOSAIC[cfa][(y and 1) * 2 + (x and 1)]; val grain = (rng.nextDouble() + rng.nextDouble() + rng.nextDouble() - 1.5).toFloat()
            val v = scene(x + dx, y + dy, w, h, c, ball + dx) * light * lamp[c]; ((v + noise * (.3f + sqrt(v)) * grain) * (white - black) + black + .5f).toInt().coerceIn(0, white).toShort() }
    }
    private fun <T : Frame> T.seeded(seed: Int) = also { Frame::class.java.getDeclaredField("seed").apply { isAccessible = true }.setInt(it, seed) }
    private val eye = Eye(21, null, floatArrayOf(.7f, .2f, .06f, .3f, .7f, 0f, .02f, .2f, .6f), floatArrayOf(.9f, -.3f, -.1f, -.35f, 1.3f, .1f, -.05f, .2f, .6f), floatArrayOf(1.1f, -.45f, .1f, -.3f, 1.2f, .12f, 0f, .15f, .62f))
    private fun day(w: Int, h: Int, rotation: Int, light: Float = 1f, ev: Float = 9f, noise: Float = .01f) =
        RawFrame.balanced(mosaic(w, h, 2, 64, 1023, light, noise, 5), w, h, 2, FloatArray(4) { 64f }, 1023f, eye, ev, rotation).seeded(-1234567)
    private fun picture(w: Int, h: Int) = PictureFrame(IntArray(w * h) { fun code(c: Int) = (sqrt(min(1f, scene(it % w, it / w, w, h, c, 200))) * 255 + .5f).toInt()
        -0x1000000 or (code(0) shl 16) or (code(1) shl 8) or code(2) }, w, h).seeded(77)

    @Test fun write() {
        val path = System.getProperty("golden"); assumeTrue(path != null && System.getProperty("golden.speed") == null)
        text("films", (LOOKS + ORIGINAL).joinToString("\n") { listOf(it.name, it.like, it.best, it.avoid, it.tip).joinToString("|") })
        text("shots", SHOTS.joinToString("\n") { it.first + "|" + it.second.name }); text("grades", GRADES.joinToString("\n") { it.name + "|" + it.about }); text("scenes", SCENES.joinToString("\n") { it.first + "|" + it.second })
        text("suggest", (-3..14).joinToString("\n") { ev -> listOf(suggest(ev.toFloat()), suggest(ev.toFloat(), 1), suggest(ev.toFloat(), 0, true)).joinToString("|") { l -> l.joinToString(",") { it.name } } })
        text("who", (0..3).joinToString("\n") { n -> scenes(n, false).joinToString(",") { it.first } } + "\n" + scenes(0, true).joinToString(",") { it.first })

        val f = day(640, 480, 90); val dim = day(640, 480, 270, light = .08f, ev = 2f, noise = .03f); val big = day(2304, 896, 0); val p = picture(480, 360)
        // Light
        numbers("eye", FloatArray(39 * 2) { eye.greys[it / 2][it % 2] }); numbers("grid", RawFrame.grid(f.data, 640, 480, 2, f.black, f.white)); numbers("gains", f.gains + dim.gains + big.gains); numbers("matrix", f.matrix + dim.matrix + big.matrix)
        numbers("matrix17", Eye(17, eye.forward2, null, eye.colour2!!, eye.colour1).matrix(floatArrayOf(.7f, 1f, .5f)) + Eye(21, null, null, eye.colour1, null).matrix(floatArrayOf(.7f, 1f, .5f)))
        numbers("change", floatArrayOf(1f, .05f, .01f, 6f).map { k -> Exposure.change(FloatArray(48 * 36 * 3) { i -> min(1f, k * scene(i / 3 % 48 * 13, i / 144 * 13, 640, 480, i % 3, 200)) }) { it % 48 / 48f } }.toFloatArray())
        numbers("shutter", doubleArrayOf(.0005, .005, .3, .6, 4.0, 20.0, 100.0, 5000.0).flatMap { l -> Exposure.shutter(l, 1 / 48.0, 1 / 24.0, .01, 1e-5..0.3, 50..3200).let { listOf(it.first.toFloat(), it.second.toFloat()) } }.toFloatArray())
        // Looks
        for (film in LOOKS) {
            text("numbers ${film.name}", Look.numbers(film).keys.sorted().joinToString(",")); numbers("numbers ${film.name}", Look.numbers(film).toSortedMap().values.flatMap { it.toList() }.toFloatArray())
            colours("ramp ${film.name}", IntArray(300) { val e = .0005f * 1.1f.pow(it / 3); Engine.patch(film, if (it % 3 == 1) 0f else e, e, if (it % 3 == 2) 0f else e) }, 300)
            fun all(name: String, f: Frame, keep: Int) { val s = Engine.fit(f, film); val gain = Engine.meter(s, film); numbers("meter $name ${film.name}", floatArrayOf(gain)); colours("develop $name ${film.name}", Engine.develop(s, film, gain), keep); if (name == "day") colours("proof ${film.name}", Engine.proof(s, film, gain), 500) }
            all("day", f, 2500); all("picture", p, 1000); if (film in listOf(PORTRAIT, NIGHT, STREET, CRISP, REEL, FUZZY)) all("dim", dim, 1500)
        }
        for (film in CAMCORDERS + CHROME + SUNNY) { val s = Engine.fit(big, film); val light = dodge(s); numbers("dodge big ${film.name}", light, 200); colours("develop big ${film.name}", Engine.develop(s, film, Engine.meter(s, film), 42, light), 2000) }
        for (film in listOf(GOLDEN, SUNNY, FAMILY)) Engine.speckles(film, Look.WIDTH).forEachIndexed { i, t -> numbers("speckles ${film.name} $i", t, 300) }
        // Editing
        val light = dodge(p); numbers("dodge day", dodge(f)); numbers("dodge dim", dodge(dim, .7f)); numbers("dodge picture", light)
        colours("original", Engine.develop(p, ORIGINAL, p.gain * 1.3f, light = light)); colours("original proof", Engine.proof(p, ORIGINAL, p.gain, light), 500)
        for ((name, s) in listOf("day" to Scene(Engine.proof(f, GOLDEN, 1f), f, true), "dim" to Scene(Engine.proof(dim, NIGHT, 8f), dim, false), "picture" to Scene(p.pixels, p, false))) {
            numbers("scene $name", floatArrayOf(s.night, s.warm, s.green, s.blue, s.bright, s.range, s.colour, s.vivid, s.low, s.high))
            val picks = recommend(s); text("picks $name", picks.joinToString(",") { it.grade.name }); numbers("picks $name", picks.flatMap { listOf(it.strength, it.score) }.toFloatArray())
            for (g in GRADES) { val lut = edit(s, g, .8f); numbers("lut $name ${g.name}", lut.data, 250); if (name == "picture") colours("edit ${g.name}", p.pixels.clone().also(lut::apply), 700) }
        }
        // Night bursts: hand shake, something moving, and for the second a sensor that cuts off everything below black.
        val shake = listOf(0 to 0, 6 to -4, 14 to 10, -22 to 8, 30 to -26)
        for ((name, black, noise) in listOf(Triple("burst", 64, .03f), Triple("cut", 0, .012f))) {
            val shots = shake.mapIndexed { i, (dx, dy) -> mosaic(768, 640, 1, black, 1023, .06f, noise, i + 1L, dx, dy, 200 + i * 50) }
            val first = RawFrame.balanced(shots[0], 768, 640, 1, FloatArray(4) { black.toFloat() }, 1023f, eye, 1f, 180); val m = Merge(first); m.addAll(shots.drop(1).toMutableList()); val r = m.result().seeded(9)
            sensor("shot $name", shots[1]); numbers("under $name", first.under); numbers("noise $name", first.noise); numbers("depth $name", floatArrayOf(m.depth, r.white, r.black[0])); sensor("merge $name", r.data)
            for (film in listOf(NIGHT, STREET, MELLOW)) colours("develop $name ${film.name}", Engine.develop(r, film, Engine.meter(r, film)), 1500)
        }
        numbers("place", listOf(0, 90, 180, 270).flatMap { r -> (Look.place(r) + Look.place(r, true) + Look.along(r)).toList() }.toFloatArray())
        numbers("ease", listOf(13, 14, 19).flatMap { mm -> listOf(true, false).flatMap { b -> val e = Look.ease(mm, b)!!; e.toList() + Look.bend(e, .1f, .9f, 4000f, 3000f).toList() + Look.bend(e, .5f, .5f, 4000f, 3000f).toList() } }.toFloatArray())
        File(path!!).writeBytes(bytes.toByteArray()); println("golden ${bytes.size()} bytes")
    }

    @Test fun speed() {
        assumeTrue(System.getProperty("golden.speed") != null)
        fun best(name: String, work: () -> Unit) { val t = List(6) { val t = System.nanoTime(); work(); (System.nanoTime() - t) / 1000000 }; println("speed $name: first ${t[0]} ms, best ${t.min()} ms") }
        val f = day(4000, 3000, 90); val dim = day(4000, 3000, 90, light = .08f, ev = 2f, noise = .03f); f.small; dim.small
        for (film in listOf(PORTRAIT, STREET, CRISP, FUZZY)) best("develop ${film.name}") { val s = Engine.fit(f, film); Engine.develop(s, film, 1f) }
        best("develop dim ${NIGHT.name}") { Engine.develop(dim, NIGHT, 8f) }
        best("quarter size") { RawFrame(f.data, 4000, 3000, 2, f.black, f.white, f.gains, f.matrix, 9f, 0).small }
        best("dodge") { dodge(f) }; val s = Scene(Engine.proof(f, PORTRAIT, 1f), f, true); best("proof") { Engine.proof(f, PORTRAIT, 1f) }; best("recommend") { recommend(s) }; val px = Engine.develop(f, PORTRAIT, 1f); best("edit and apply") { edit(s, GRADES[1], .7f).apply(px) }
        val m = Merge(dim); best("merge one frame") { m.add(dim.data) }; best("merge finish") { m.result() }
    }
}
