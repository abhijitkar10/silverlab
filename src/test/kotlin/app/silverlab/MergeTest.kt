package app.silverlab

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MergeTest {
    // A textured night-ish scene; [dx],[dy] is hand shake in pixels, [ball] an object that moves.
    private fun scene(dx: Int, dy: Int, ball: Int): (Int, Int, Int) -> Float = { px, py, c ->
        val x = px + dx; val y = py + dy
        val t = .05f + .03f * sin(x * .05f + c) * cos(y * .043f) + (if ((x / 37 + y / 53) % 3 == 0) .04f else 0f)
        if (hypot((px - ball).toFloat(), py - 300f) < 40) .3f else t
    }
    private fun error(a: RawFrame, ideal: RawFrame, where: (Int, Int) -> Boolean): Double {
        var s = 0.0; var n = 0
        for (y in 100 until a.height - 100) for (x in 100 until a.width - 100) if (where(x, y)) { val i = y * a.width + x
            val d = ((a.data[i].toInt() and 0xffff) - a.black[0]) / (a.white - a.black[0]) - ((ideal.data[i].toInt() and 0xffff) - 64f) / 959f; s += d * d; n++ }
        return sqrt(s / n)
    }

    @Test fun burstIsCleanerDespiteShakeAndMovement() {
        val shake = listOf(0 to 0, 6 to -4, 14 to 10, -22 to 8, 30 to -26, -8 to 40); val noise = .02f
        val ideal = frame(1024, 768, light = scene(0, 0, 400)); val shots = shake.mapIndexed { i, (dx, dy) -> frame(1024, 768, 2f, noise, i + 1L, scene(dx, dy, 400 + i * 60)) }
        val m = Merge(shots[0]); shots.drop(1).forEach { m.add(it.data) }; val out = m.result()
        val still = { x: Int, y: Int -> abs(y - 300) > 60 }
        val before = error(shots[0], ideal, still); val after = error(out, ideal, still)
        println("noise $before -> $after, depth ${m.depth}")
        assertTrue("$before -> $after", after < before * .55)          // perfect averaging of 6 would be .41
        // The moving ball must stay put, with no ghosts along its path.
        val path = { x: Int, y: Int -> abs(y - 300) < 45 }
        assertTrue("ghosting ${error(out, ideal, path)}", error(out, ideal, path) < before * 1.15)
    }

    /** Some phones cut off everything darker than black. After white balance that would turn night shadows purple. */
    @Test fun clippedShadowsStayNeutral() {
        val gains = floatArrayOf(2.2f, 1f, 1.8f); val light = 1.5f; val w = 512; val h = 384
        val shots = (1L..6L).map { s -> val r = java.util.Random(s); ShortArray(w * h) { val c = RawFrame.MOSAIC[2][(it / w and 1) * 2 + (it % w and 1)]
            max(0f, Math.round(light / gains[c] + 2.5f * r.nextGaussian().toFloat()).toFloat()).toInt().toShort() } }
        fun raw(d: ShortArray) = RawFrame(d, w, h, 2, FloatArray(4), 1023f, gains, FloatArray(9) { if (it % 4 == 0) 1f else 0f }, 1f, 0)
        fun mean(f: RawFrame) = FloatArray(3).also { m -> val q = f.small; for (i in q.indices) m[i % 3] += q[i] * 3 / q.size * 1023 }
        val cut = FloatArray(3).also { m -> val n = IntArray(3); shots[0].forEachIndexed { i, v -> val c = RawFrame.MOSAIC[2][(i / w and 1) * 2 + (i % w and 1)]; m[c] += v * gains[c]; n[c]++ }; for (c in 0..2) m[c] /= n[c] }
        val out = mean(Merge(raw(shots[0])).apply { shots.drop(1).forEach { add(it) } }.result()); println("shadows ${cut.toList()} -> ${out.toList()}, true $light")
        assertTrue("the scene should show the problem", cut[0] / cut[1] > 1.3f)
        assertTrue("${out.toList()}", out[0] / out[1] in .8f..1.2f && out[2] / out[1] in .8f..1.2f)
    }

    @Test fun badFramesDoNoHarm() {
        val a = frame(512, 384, 2f, .01f, 1, scene(0, 0, 200)); val junk = frame(512, 384, 2f, .3f, 9) { _, _, _ -> .5f }
        val ideal = frame(512, 384, light = scene(0, 0, 200)); val m = Merge(a); m.add(junk.data)
        assertTrue(error(m.result(), ideal) { _, _ -> true } < .02)
    }

    @Test fun lightsPastWhiteStayBright() {
        val hot = RawFrame(ShortArray(256 * 256) { 4200 }, 256, 256, 2, FloatArray(4) { 1000f }, 4000f, FloatArray(3) { 1f }, FloatArray(9) { if (it % 4 == 0) 1f else 0f }, 2f, 0)
        val out = Merge(hot).apply { add(hot.data) }.result()
        assertTrue(out.data.all { (it.toInt() and 0xffff) >= out.white })
    }

    @Test fun fullSizeSpeed() {
        val s = scene(0, 0, 400); val a = frame(4080, 3060, 2f, .02f, 1, s); val b = frame(4080, 3060, 2f, .02f, 2, s)
        val m = Merge(a); val t = System.nanoTime(); m.add(b.data); val u = System.nanoTime(); m.result(); println("merge ${(u - t) / 1000000} ms per frame, finish ${(System.nanoTime() - u) / 1000000} ms")
    }
}
