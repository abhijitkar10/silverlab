package app.silverlab

import kotlin.math.*

/**
 * Light -> film: exposure, halation, crystal development, edge effects, dye couplers, grain, scan.
 * Pure Kotlin (no Android imports) so it can be tested on a desktop JVM.
 *
 * "x" below is a layer's density measured from a grey card's, scaled so it moves roughly one unit per
 * factor of ten in light. Working in x lets layers with different curves be compared and mixed.
 */
object Engine {
    private const val APERTURE = PI * 24 * 24               // granularity is measured through a 48um hole
    private val SIZES = floatArrayOf(1f, .75f, .55f)        // fast crystals are bigger than slow ones
    private const val SLIDE_GREY = .745f                    // density at which a slide shows 18% grey
    private val TO_SRGB = floatArrayOf(1.6605f, -.5876f, -.0728f, -.1246f, 1.1329f, -.0083f, -.0182f, -.1006f, 1.1187f)

    // Tables indexed by the top bits of the exposure's float: 512 steps per stop, 2^-20..2^10.
    private const val SHIFT = 14
    private const val BASE = (127 - 20) shl 23
    private const val STEPS = 30 * 512
    private fun slot(e: Float) = if (e <= 1e-6f) 0 else min((e.toRawBits() - BASE) shr SHIFT, STEPS - 1)

    private const val X_MIN = -4f
    private const val X_STEP = 8.5f / 16384
    private val srgb = IntArray(1 shl 16) {
        val v = it / 65535.0
        (255 * (if (v <= .0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - .055) + .5).toInt()
    }

    /** A film's curves, ready to use. */
    class Stock(val film: Film) {
        val layers = film.curves.size
        /** Log exposure of grey per layer: 0, except slides are nudged so grey lands at the same density in each. */
        val anchor = FloatArray(layers)
        val grey = FloatArray(layers)
        val slope = FloatArray(layers)
        /** Grain strength per layer, for crystals that each read 1 through the granularity aperture. */
        val rough = FloatArray(layers)
        internal val table: Array<FloatArray>               // per exposure: x, then grain strength of each crystal size
        internal val print: Array<FloatArray>

        /** Scan to screen: colour mix, then brightness codes for light from 0 to 1. */
        internal val mix = film.digital?.mix ?: TO_SRGB
        internal val codes = film.digital?.let { d -> IntArray(1 shl 16) { (255 * density(0, log10((it + .5) / 65535 * d.clip / .18)) + .5).toInt().coerceIn(0, 255) } } ?: srgb
        private fun tone(v: Float) = codes[(v.coerceIn(0f, 1f) * 65535).toInt()]

        private fun developed(c: Int, j: Int, lx: Double) = film.curves[c].let { 1 / (1 + exp(-(lx - it[j * 3 + 1]) / it[j * 3 + 2])) }
        /** Density above clear film at log10 exposure [lx] from grey, as in the maker's chart. */
        fun density(c: Int, lx: Double) = (0..2).sumOf { film.curves[c][it * 3] * developed(c, it, lx) }
        private fun reach(c: Int, d: Double): Double { var a = -4.0; var b = 6.0; repeat(50) { val m = (a + b) / 2; if (density(c, m) < d) a = m else b = m }; return a }

        init {
            if (film.digital != null) { slope.fill(1f); for (c in 0 until layers) rough[c] = .1f * film.rms[c] } else for (c in 0 until layers) {
                val all = (0..2).sumOf { film.curves[c][it * 3].toDouble() }
                if (film.reversal) anchor[c] = reach(c, all - SLIDE_GREY / film.contrast[c]).toFloat()
                val a = anchor[c].toDouble()
                grey[c] = density(c, a).toFloat()
                slope[c] = if (film.reversal) 1f else ((density(c, .4) - density(c, -.4)) / .8).toFloat()
            }
            if (layers == 3 && !film.reversal && film.digital == null) {
                // Balance the layers over the whole useful range, as a scanner does, so whites and shadows
                // stay neutral where one layer's curve wobbles. Half way, so mid-greys stay neutral too.
                val at = (-8..10).map { it / 10.0 }; val mid = at.average(); val spread = at.sumOf { (it - mid) * (it - mid) }
                for (c in 0..2) {
                    val b = at.sumOf { (it - mid) * density(c, it) } / spread
                    slope[c] = b.toFloat(); grey[c] = (at.sumOf { density(c, it) } / at.size - b * mid).toFloat()
                }
                val lift = (0..2).map { (density(it, 0.0) - grey[it]) / slope[it] }.average().toFloat()
                for (c in 0..2) grey[c] = (grey[c] + lift * slope[c] + density(c, 0.0).toFloat()) / 2
            }
            // A digital sensor counts light until it's full. The fewer the counts, the more they scatter.
            table = film.digital?.let { d -> Array(3) { c -> FloatArray(STEPS * 4) {
                val e = Float.fromBits(BASE + (it / 4 shl SHIFT) + (1 shl (SHIFT - 1)))
                if (it % 4 == 0) log10(min(e, d.clip) / .18f) else if (e > d.clip) 0f else min(.3f, rough[c] * sqrt(.18f / e + (.03f / e).pow(2)))
            } } } ?: Array(layers) { c ->
                fun spread(j: Int, lx: Double) = developed(c, j, lx).let { p -> sqrt(film.curves[c][j * 3] * p * (1 - p)) * SIZES[j] }
                // Granularity is quoted at density 1 above clear film.
                val total = (0..2).sumOf { film.curves[c][it * 3].toDouble() }
                val at = reach(c, if (film.reversal) total - 1 else 1.0)
                val k = film.rms[c] / 1000 / sqrt((0..2).sumOf { spread(it, at).pow(2) }) / slope[c]; rough[c] = k.toFloat()
                FloatArray(STEPS * 4) {
                    val e = Float.fromBits(BASE + (it / 4 shl SHIFT) + (1 shl (SHIFT - 1))); val lx = log10(e / .18) + anchor[c]
                    (if (it % 4 == 0) (density(c, lx) - grey[c]) / slope[c] else spread(it % 4 - 1, lx) * k).toFloat()
                }
            }
            print = Array(layers) { c ->
                FloatArray(16384) {
                    val x = X_MIN + (it + .5) * X_STEP; val g = film.contrast[c]
                    if (film.digital != null) (10.0.pow(x) * .18 / film.digital.clip).toFloat()
                    else if (film.reversal) min(1.0, 10.0.pow(g * x - SLIDE_GREY)).toFloat()
                    else (1 / (1 + (1 / .18 - 1) * 10.0.pow(-g * x))).toFloat()
                }
            }
        }

        internal fun x(c: Int, e: Float) = table[c][slot(e) * 4]
        private fun scan(c: Int, x: Float) = print[c][((x - X_MIN) / X_STEP).toInt().coerceIn(0, 16383)]

        internal fun mono(x: Float): Int { val v = tone(scan(0, x)); return -0x1000000 or (v shl 16) or (v shl 8) or v }
        /** Dye couplers push the layers apart, then grain (n) is added and the result scanned. */
        internal fun colour(r: Float, g: Float, b: Float, nr: Float, ng: Float, nb: Float): Int {
            val s = film.sat; val m = (r + g + b) / 3
            val pr = scan(0, r + s * (r - m) + nr); val pg = scan(1, g + s * (g - m) + ng); val pb = scan(2, b + s * (b - m) + nb)
            val k = mix
            return -0x1000000 or (tone(k[0] * pr + k[1] * pg + k[2] * pb) shl 16) or
                (tone(k[3] * pr + k[4] * pg + k[5] * pb) shl 8) or tone(k[6] * pr + k[7] * pg + k[8] * pb)
        }
    }

    /**
     * Patches of simulated crystals, one per crystal size: discs of varied radius dropped at random, so they
     * overlap and clump. Scaled so each reads 1 through the granularity aperture.
     */
    internal class Grain(film: Film, um: Float) {
        val tiles = Array(3) { FloatArray(0) }.also { t -> strips(3, 1) { j, _ -> t[j] = tile(film.grainUm * SIZES[j], um, j + 1L) } }

        private fun tile(radiusUm: Float, um: Float, seed: Long): FloatArray {
            val rng = java.util.SplittableRandom(seed); val n = N * 3; val r0 = radiusUm / um * 3; val out = FloatArray(N * N)
            fun gauss() = sqrt(-2 * ln(1 - rng.nextDouble())) * cos(2 * PI * rng.nextDouble())
            if (r0 < .6f) for (i in out.indices) out[i] = gauss().toFloat()      // crystals far smaller than a pixel
            else {
                repeat((1.5 * n * n / (PI * r0 * r0 * 1.28)).toInt()) {
                    val r = r0 * exp(.35 * gauss()).toFloat(); val cx = (rng.nextDouble() * n).toFloat(); val cy = (rng.nextDouble() * n).toFloat()
                    for (y in ceil(cy - r).toInt()..floor(cy + r).toInt()) {
                        val half = sqrt(max(0f, r * r - (y - cy) * (y - cy))); val row = Math.floorMod(y, n) / 3 * N
                        for (x in ceil(cx - half).toInt()..floor(cx + half).toInt()) out[row + Math.floorMod(x, n) / 3] += 1f
                    }
                }
                // The scanner lens softens the finest detail a little.
                for (pass in 0..1) {
                    val src = out.copyOf(); val step = if (pass == 0) 1 else N
                    for (i in out.indices) out[i] = .8f * src[i] + .1f * (src[(i + step) and (N * N - 1)] + src[(i - step) and (N * N - 1)])
                }
            }
            val mean = out.average().toFloat(); for (i in out.indices) out[i] -= mean
            val k = 1 / aperture(out, um); for (i in out.indices) out[i] *= k
            return out
        }
        companion object {
            const val N = 512
            /** What a 48um microdensitometer would read, estimated from averages over 8x8-pixel blocks. */
            fun aperture(t: FloatArray, um: Float): Float {
                val b = FloatArray(N * N / 64); for (i in t.indices) b[i / N / 8 * (N / 8) + i % N / 8] += t[i] / 64
                val m = b.average(); return sqrt(b.sumOf { (it - m) * (it - m) } / b.size * (64 * um * um) / APERTURE).toFloat()
            }
        }
    }

    private val stocks = java.util.concurrent.ConcurrentHashMap<Film, Stock>()
    fun stock(film: Film): Stock = stocks.getOrPut(film) { Stock(film) }
    private val grains = HashMap<Pair<Film, Float>, Grain>()
    @Synchronized private fun grain(film: Film, um: Float): Grain {
        if (grains.size > 6) grains.clear()        // 3 MB each
        return grains.getOrPut(film to um) { Grain(film, um) }
    }
    /** Develops a blank strip, so a film's tables and crystals (and Android's compiler) are ready for the first photo. */
    fun prepare(film: Film, longEdge: Int) {
        if (synchronized(this) { film to film.frameUm / (if (film.soft > 0) min(longEdge, film.width) else longEdge) in grains }) return
        val one = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        develop(fit(RawFrame(ShortArray(longEdge * 512), longEdge, 512, 0, FloatArray(4), 1023f, FloatArray(3) { 1f }, one, 8f, 0), film), film, 1f)
    }
    /** The frame to hand to [develop]: small film and camcorders start from a smaller, softer one. */
    fun fit(f: Frame, film: Film) = if (film.soft > 0) SoftFrame(f, film) else f

    /** Exposure gain: keeps dark scenes dark and stops bright areas running far past what [film] can hold. */
    fun meter(luma: FloatArray, ev: Float, film: Film): Float {
        val t = ((ev + 2) / 5).coerceIn(0f, 1f); val u = ((ev - 3) / 5).coerceIn(0f, 1f)
        // The floor stops pitch-black areas from swinging the exposure. It's higher at night, so a black sky stays black.
        var sum = 0.0; val floor = luma.average() * (.15 - .13 * u) + 1e-5
        for (y in luma) sum += ln(y + floor)
        val key = .05f + .04f * t + .09f * u
        val top = luma.sortedArray()[(luma.size * .98f).toInt().coerceAtMost(luma.size - 1)]
        return min(key / exp(sum / luma.size).toFloat(), film.headroom / max(top, 1e-4f)).coerceIn(.25f, 64f)
    }
    fun meter(f: Frame, film: Film): Float {
        f.gain?.let { return it }
        val q = f.small; val n = q.size / 3; val step = max(1, n / 50000)
        return meter(FloatArray(n / step) { val i = it * step * 3; .2627f * q[i] + .678f * q[i + 1] + .0593f * q[i + 2] }, f.ev, film)
    }

    /** Lights that filled the sensor were really brighter than recorded. In a finished picture, white is mostly just white. */
    private fun unclip(f: Frame, r: Float, g: Float, b: Float): Float {
        val c = ((max(r, max(g, b)) - .9f) * 10).coerceIn(0f, 1f); return 1 + (if (f.raw) 4 else 1) * c * c
    }

    internal fun blur(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val r = ceil(sigma * 3).toInt(); val k = FloatArray(r + 1) { exp(-.5f * (it / sigma).pow(2)) }
        val total = k[0] + 2 * k.drop(1).sum(); for (i in k.indices) k[i] /= total
        val tmp = FloatArray(w * h); val out = FloatArray(w * h)
        if (Native.ready) { strips(h, 32) { a, b -> Native.blur(src, tmp, w, h, k, true, a, b) }; strips(h, 32) { a, b -> Native.blur(tmp, out, w, h, k, false, a, b) }; return out }
        strips(h, 32) { a, b -> for (y in a until b) for (x in 0 until w) {
            var s = src[y * w + x] * k[0]
            for (i in 1..r) s += k[i] * (src[y * w + max(0, x - i)] + src[y * w + min(w - 1, x + i)])
            tmp[y * w + x] = s
        } }
        strips(h, 32) { a, b -> for (y in a until b) {
            for (x in 0 until w) out[y * w + x] = tmp[y * w + x] * k[0]
            for (i in 1..r) { val u = max(0, y - i) * w; val d = min(h - 1, y + i) * w
                for (x in 0 until w) out[y * w + x] += k[i] * (tmp[u + x] + tmp[d + x]) }
        } }
        return out
    }

    /** The slow, spreading processes, worked out at 1/[Q] size. */
    private class Bath(f: Frame, film: Film, gain: Float, light: FloatArray?) {
        val w = f.width / Q; val h = f.height / Q
        val stock = stock(film)
        private val px = max(f.width, f.height) / film.frameUm / Q
        private val exposed = Array(3) { c -> f.small.let { q -> FloatArray(w * h) { val o = it * 3; q[o + c] * unclip(f, q[o], q[o + 1], q[o + 2]) * gain * (light?.get(it) ?: 1f) * film.balance[c] } } }
        /** Halation: light bounced back off the film base into each layer, or null where there is none. */
        val glow = Array(3) { c ->
            if (film.halation[c] == 0f) null else {
                val near = blur(exposed[c], w, h, max(.3f, 70 * px)); val far = blur(exposed[c], w, h, max(.3f, 260 * px))
                FloatArray(w * h) { .6f * near[it] + .4f * far[it] }
            }
        }
        /** Local density of each layer. */
        val x: Array<FloatArray>
        init {
            for (c in 0..2) glow[c]?.let { g -> val k = film.halation[c]; for (i in g.indices) exposed[c][i] = (exposed[c][i] + k * g[i]) / (1 + k) }
            x = film.bw?.let { m -> arrayOf(FloatArray(w * h) { stock.x(0, m[0] * exposed[0][it] + m[1] * exposed[1][it] + m[2] * exposed[2][it]) }) }
                ?: Array(3) { c -> FloatArray(w * h) { stock.x(c, exposed[c][it]) } }
        }
        /** [x] after developer has diffused about 35um sideways. */
        fun spent() = x.map { blur(it, w, h, max(.3f, 35 * px)) }
    }

    /** Quick 1/[Q]-size version without grain, for comparing films. */
    fun proof(f: Frame, film: Film, gain: Float, light: FloatArray? = null): IntArray {
        if (film === ORIGINAL) return original(f as PictureFrame, gain, light, Q)
        val b = Bath(f, film, gain, light); val x = b.x
        return IntArray(b.w * b.h) { if (film.bw != null) b.stock.mono(x[0][it]) else b.stock.colour(x[0][it], x[1][it], x[2][it], 0f, 0f, 0f) }
            .also { px -> film.digital?.tape?.let { tape(px, b.w, b.h, f.rotation, it, f.seed) } }
    }

    private val linear = FloatArray(256) { val v = it / 255f; if (v <= .04045f) v / 12.92f else ((v + .055f) / 1.055f).pow(2.4f) }
    /** A finished picture with only its light changed, taking every [step]th pixel. White stays white. */
    private fun original(f: PictureFrame, gain: Float, light: FloatArray?, step: Int): IntArray {
        val w = f.width / step; val h = f.height / step; val gw = f.width / Q; val gh = f.height / Q; val out = IntArray(w * h)
        strips(h, 64) { a, b -> for (y in a until b) {
            val gy = ((y * step + .5f) / Q - .5f).coerceIn(0f, gh - 1f); val v0 = gy.toInt(); val v1 = min(v0 + 1, gh - 1); val fy = gy - v0
            for (x in 0 until w) {
                val p = f.pixels[y * step * f.width + x * step]; var k = gain / f.gain
                if (light != null) {
                    val gx = ((x * step + .5f) / Q - .5f).coerceIn(0f, gw - 1f); val u0 = gx.toInt(); val u1 = min(u0 + 1, gw - 1); val fx = gx - u0
                    k *= (light[v0 * gw + u0] * (1 - fx) + light[v0 * gw + u1] * fx) * (1 - fy) + (light[v1 * gw + u0] * (1 - fx) + light[v1 * gw + u1] * fx) * fy
                }
                fun lit(shift: Int): Int { val v = linear[p shr shift and 255]; return srgb[(v * k / (1 + v * (k - 1)) * (srgb.size - 1) + .5f).toInt()] shl shift }
                out[y * w + x] = if (k == 1f) p else -0x1000000 or lit(16) or lit(8) or lit(0)
            }
        } }
        return out
    }

    /** Colour of a large flat patch, without grain. */
    fun patch(film: Film, r: Float, g: Float, b: Float): Int {
        val s = stock(film); val k = film.balance
        film.bw?.let { return s.mono(s.x(0, it[0] * r + it[1] * g + it[2] * b)) }
        return s.colour(s.x(0, r * k[0]), s.x(1, g * k[1]), s.x(2, b * k[2]), 0f, 0f, 0f)
    }

    /**
     * Dim RAW frames speckle in every colour, which film never does. This finds the colour of each area (light relative
     * to its brightness) and how far to trust it over single pixels: 0 where the frame is clean, 1 where it's mostly noise.
     */
    private fun calm(f: Frame): Array<FloatArray>? {
        if (f !is RawFrame || f.ev >= 7) return null
        val w = f.width / Q; val h = f.height / Q; val noise = f.noise; val q = f.small
        val soft = Array(3) { c -> blur(FloatArray(w * h) { q[it * 3 + c] }, w, h, 2f) }
        val trust = FloatArray(w * h) { val y = max(1e-6f, luma(soft[0][it], soft[1][it], soft[2][it])); ((noise[f.step(y)] / y - .04f) * 8).coerceIn(0f, 1f) }
        val y = FloatArray(w * h) { luma(soft[0][it], soft[1][it], soft[2][it]) }
        for (c in 0..2) for (i in y.indices) soft[c][i] -= y[i]
        return arrayOf(soft[0], soft[1], soft[2], trust)
    }
    private fun luma(r: Float, g: Float, b: Float) = .2627f * r + .678f * g + .0593f * b
    private fun settle(rgb: FloatArray, calm: Array<FloatArray>, w: Int, h: Int, y0: Int, y1: Int) {
        val gw = w / Q; val gh = h / Q; val line = Array(4) { FloatArray(gw + 1) }
        for (y in y0 until y1) {
            val gy = ((y + .5f) / Q - .5f).coerceIn(0f, gh - 1f); val v0 = gy.toInt(); val v1 = min(v0 + 1, gh - 1); val fy = gy - v0
            for (m in 0..3) { for (u in 0 until gw) line[m][u] = calm[m][v0 * gw + u] * (1 - fy) + calm[m][v1 * gw + u] * fy; line[m][gw] = line[m][gw - 1] }
            for (x in 0 until w) {
                val gx = ((x + .5f) / Q - .5f).coerceIn(0f, gw - 1f); val u = gx.toInt(); val fx = gx - u
                val k = line[3][u] * (1 - fx) + line[3][u + 1] * fx; if (k == 0f) continue
                val i = ((y - y0) * w + x) * 3; val l = luma(rgb[i], rgb[i + 1], rgb[i + 2])
                for (c in 0..2) rgb[i + c] = max(0f, rgb[i + c] * (1 - k) + k * (l + line[c][u] * (1 - fx) + line[c][u + 1] * fx))
            }
        }
    }

    /** Develops a frame to ARGB pixels, in sensor orientation. [light] can give each area more or less exposure, at 1/[Q] size. */
    fun develop(f: Frame, film: Film, gain: Float, seed: Int = f.seed, light: FloatArray? = null): IntArray {
        if (film === ORIGINAL) return original(f as PictureFrame, gain, light, 1)
        val w = f.width; val h = f.height; val out = IntArray(w * h)
        val bath = Bath(f, film, gain, light); val stock = bath.stock; val spent = bath.spent(); val glow = bath.glow
        val tiles = grain(film, film.frameUm / max(w, h)).tiles
        val gw = bath.w; val gh = bath.h; val n = stock.layers; val hal = film.halation; val bal = film.balance; val mix = film.bw
        // Digital cameras ease off sharpening in the dark, where it would mostly sharpen noise.
        val edge = if (film.digital != null && f.raw) film.edge * (f.ev / 7).coerceIn(.2f, 1f) else film.edge
        val mask = Grain.N - 1; val calm = calm(f)
        val maps = arrayOf(*glow, *spent.toTypedArray(), light, *(calm ?: arrayOfNulls(4))); val plates = arrayOf(*stock.table, *stock.print, *tiles)
        val numbers = floatArrayOf(gain, edge, film.sat, *bal, *hal, *(mix ?: FloatArray(3)), *stock.mix)
        strips(h, 64) { y0, y1 ->
            val rgb = f.rows(y0, y1)
            // Each 64x64 block reads the crystal patches from its own random place, so nothing repeats.
            val at = IntArray((w / 64 + 1) * n * 3).also { a -> val r = java.util.SplittableRandom(seed * 1_000_003L + y0); for (i in a.indices) a[i] = r.nextInt() }
            if (Native.ready) return@strips Native.film(rgb, out, w, h, y0, y1, n, if (f.raw) 4f else 1f, maps, plates, stock.codes, at, numbers)
            if (calm != null) settle(rgb, calm, w, h, y0, y1)
            val tables = stock.table
            val line = Array(4 + n) { FloatArray(gw + 1) }
            val x = FloatArray(3); val noise = FloatArray(3); val e = FloatArray(3)
            for (y in y0 until y1) {
                val gy = ((y + .5f) / Q - .5f).coerceIn(0f, gh - 1f); val v0 = gy.toInt(); val v1 = min(v0 + 1, gh - 1); val fy = gy - v0
                for (i in line.indices) { val s = maps[i] ?: continue; val l = line[i]
                    for (u in 0 until gw) l[u] = s[v0 * gw + u] * (1 - fy) + s[v1 * gw + u] * fy
                    l[gw] = l[gw - 1] }
                for (px in 0 until w) {
                    val i = ((y - y0) * w + px) * 3; var k = unclip(f, rgb[i], rgb[i + 1], rgb[i + 2]) * gain
                    val gx = ((px + .5f) / Q - .5f).coerceIn(0f, gw - 1f); val u = gx.toInt(); val fx = gx - u
                    if (light != null) { val l = line[3 + n]; k *= l[u] * (1 - fx) + l[u + 1] * fx }
                    for (c in 0..2) {
                        e[c] = rgb[i + c] * k * bal[c]
                        if (hal[c] != 0f) { val l = line[c]; e[c] = (e[c] + hal[c] * (l[u] * (1 - fx) + l[u + 1] * fx)) / (1 + hal[c]) }
                    }
                    if (mix != null) e[0] = mix[0] * e[0] + mix[1] * e[1] + mix[2] * e[2]
                    for (c in 0 until n) {
                        val t = tables[c]; val s = slot(e[c]) * 4; val l = line[3 + c]
                        // Edge effect: developer worn out by dense areas seeps next door, fresh developer seeps back.
                        x[c] = t[s] + (edge * (t[s] - l[u] * (1 - fx) - l[u + 1] * fx)).coerceIn(-.25f, .25f)
                        var z = 0f
                        for (j in 0..2) { val a = at[(px / 64 * n + c) * 3 + j]; z += t[s + 1 + j] * tiles[j][((y + (a shr 16)) and mask) * Grain.N + ((px + a) and mask)] }
                        noise[c] = z
                    }
                    out[y * w + px] = if (mix != null) stock.mono(x[0] + noise[0]) else stock.colour(x[0], x[1], x[2], noise[0], noise[1], noise[2])
                }
            }
        }
        film.digital?.tape?.let { tape(out, w, h, f.rotation, it, seed) }
        return out
    }

    /** Average over [r] samples either side, twice, which spreads a point into a triangle. */
    private fun smooth(a: FloatArray, tmp: FloatArray, r: Int) { if (r > 0) repeat(2) {
        val n = a.size; var s = 0f; for (i in -r..r) s += a[i.coerceIn(0, n - 1)]
        for (i in 0 until n) { tmp[i] = s / (2 * r + 1); s += a[min(n - 1, i + r + 1)] - a[max(0, i - r)] }
        System.arraycopy(tmp, 0, a, 0, n)
    } }
    /** How far to average so that a sharp edge spreads over [d] 720ths of a picture [s] times that size. */
    private fun reach(d: Float, s: Float) = (d * s / 1.106f / 2 - .5f).roundToInt().coerceAtLeast(0)

    /** One line of tape noise, streaky because tape can't change quickly along a line: brightness, then two colours. */
    private fun streaks(t: Tape, s: Float, n: Int, seed: Long): Array<FloatArray> {
        val rng = java.util.SplittableRandom(seed); val tmp = FloatArray(n)
        return Array(3) { c -> FloatArray(n) { sqrt(-2 * ln(1 - rng.nextDouble())).toFloat() * cos(2 * PI * rng.nextDouble()).toFloat() }.also { a ->
            smooth(a, tmp, reach(if (c == 0) t.soft else t.smear * .6f, s)); val k = (if (c == 0) t.noise else t.speckle) / sqrt(a.sumOf { (it * it).toDouble() } / n).toFloat(); for (i in a.indices) a[i] *= k } }
    }
    /** A patch of a film's crystals, or of a tape's noise, for pictures [width] across. */
    fun speckles(film: Film, width: Int): Array<FloatArray> {
        val t = film.digital?.tape ?: return Grain(film, film.frameUm / width).tiles
        val s = width / 720f; val size = Grain.N; val lines = (size / s).roundToInt(); val rows = Array(lines) { streaks(t, s, size, it + 1L) }
        return Array(3) { c -> FloatArray(size * size) { i -> val v = i / size / s; val f = v - v.toInt(); rows[v.toInt() % lines][c][i % size] * (1 - f) + rows[(v.toInt() + 1) % lines][c][i % size] * f } }
    }

    /** Records finished pixels to tape and plays them back. Lines run across the picture as it will be seen, so [rotation] matters. */
    private fun tape(px: IntArray, w: Int, h: Int, rotation: Int, t: Tape, seed: Int) {
        val side = rotation % 180 != 0; val n = if (side) h else w; val lines = if (side) w else h; val s = max(w, h) / 720f
        strips(lines, 32) { l0, l1 ->
            val y = FloatArray(n); val u = FloatArray(n); val v = FloatArray(n); val tmp = FloatArray(n)
            var at = -1; var above = emptyArray<FloatArray>(); var below = above
            for (l in l0 until l1) {
                val (start, step) = when (rotation) { 90 -> (h - 1) * w + l to -w; 180 -> (h - 1 - l) * w + w - 1 to -1; 270 -> w - 1 - l to w; else -> l * w to 1 }
                for (i in 0 until n) { val c = px[start + i * step]; val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
                    y[i] = .299f * r + .587f * g + .114f * b; u[i] = b - y[i]; v[i] = r - y[i] }
                smooth(y, tmp, reach(t.soft, s)); smooth(u, tmp, reach(t.smear, s)); smooth(v, tmp, reach(t.smear, s))
                val row = l / s; val k = row.toInt(); val f = row - k
                if (k != at) { above = if (k == at + 1 && at >= 0) below else streaks(t, s, n, seed * 100_003L + k); below = streaks(t, s, n, seed * 100_003L + k + 1); at = k }
                val shift = (t.sway * s * (sin(row * .045f + seed % 7) + .25f * (above[0][0] * (1 - f) + below[0][0] * f) / t.noise)).roundToInt()
                val late = (t.late * s).roundToInt(); val out = (t.soft * s).roundToInt()
                for (i in 0 until n) {
                    val j = (i + shift).coerceIn(0, n - 1); val q = (j - late).coerceAtLeast(0)
                    val l2 = y[j] + t.ring * (y[j] - (y[max(0, j - out)] + y[min(n - 1, j + out)]) / 2) + above[0][i] * (1 - f) + below[0][i] * f
                    val u2 = u[q] + above[1][i] * (1 - f) + below[1][i] * f; val v2 = v[q] + above[2][i] * (1 - f) + below[2][i] * f
                    fun code(x: Float) = (x + .5f).toInt().coerceIn(0, 255)
                    px[start + i * step] = -0x1000000 or (code(l2 + v2) shl 16) or (code(l2 - .1942f * u2 - .5094f * v2) shl 8) or code(l2 + u2)
                }
            }
        }
    }
}
