package app.silverlab

import java.util.stream.IntStream
import kotlin.math.*

const val Q = 4   // slow, blurry effects are computed at 1/4 size

internal inline fun strips(rows: Int, size: Int, crossinline work: (Int, Int) -> Unit) =
    IntStream.range(0, (rows + size - 1) / size).parallel().forEach { work(it * size, min(rows, (it + 1) * size)) }

/** Scene brightness from the camera settings, in stops (EV at ISO 100). */
fun brightness(aperture: Double, seconds: Double, iso: Double) = log2(aperture * aperture / seconds * 100 / iso).toFloat()

/** A scene to develop, as linear Rec.2020 light where 1 is the brightest the camera could record. */
abstract class Frame(val width: Int, val height: Int, val ev: Float, val rotation: Int) {
    /** Picks the grain. Fixed per photo, so changing film or exposure doesn't reshuffle it. */
    open val seed = System.nanoTime().toInt()
    /** Whether this is what the sensor saw, not a finished picture. */
    open val raw = false
    /** Camera details to keep with the photo, by Exif name. */
    var exif: Map<String, String> = emptyMap()
    /** Exposure for frames that shouldn't be metered. */
    open val gain: Float? = null

    /** Interleaved RGB for rows [y0] until [y1]. */
    abstract fun rows(y0: Int, y1: Int): FloatArray

    /** The whole frame at 1/[Q] size, interleaved. */
    val small: FloatArray by lazy { shrink() }

    protected open fun shrink(): FloatArray {
        val w = width / Q; val h = height / Q; val out = FloatArray(w * h * 3)
        strips(h, 16) { a, b ->
            val src = rows(a * Q, b * Q)
            for (y in 0 until (b - a) * Q) for (x in 0 until w * Q) for (c in 0..2)
                out[((y / Q + a) * w + x / Q) * 3 + c] += src[(y * width + x) * 3 + c] / (Q * Q)
        }
        return out
    }
}

/** [f] shrunk to [Film.width] and blurred by [Film.soft], as light reaches small film or a small sensor. */
class SoftFrame(f: Frame, film: Film, scale: Float = min(1f, film.width.toFloat() / max(f.width, f.height))) :
    Frame((f.width * scale).roundToInt(), (f.height * scale).roundToInt(), f.ev, f.rotation) {
    override val seed = f.seed; override val raw = f.raw
    private val planes = run {
        val big = max(f.width, f.height) >= 2000            // big frames have detail to spare, so their quarter-size copy will do
        val src = if (big) f.small else f.rows(0, f.height); val sw = if (big) f.width / Q else f.width; val sh = if (big) f.height / Q else f.height
        Array(3) { c ->
            val out = FloatArray(width * height)
            strips(height, 32) { y0, y1 -> for (y in y0 until y1) {
                val v = ((y + .5f) * sh / height - .5f).coerceIn(0f, sh - 1f); val a = v.toInt(); val b = min(a + 1, sh - 1); val fy = v - a
                for (x in 0 until width) {
                    val u = ((x + .5f) * sw / width - .5f).coerceIn(0f, sw - 1f); val l = u.toInt(); val r = min(l + 1, sw - 1); val fx = u - l
                    fun at(row: Int) = src[(row * sw + l) * 3 + c] * (1 - fx) + src[(row * sw + r) * 3 + c] * fx
                    out[y * width + x] = at(a) * (1 - fy) + at(b) * fy
                }
            } }
            Engine.blur(out, width, height, max(.3f, film.soft / 2.56f * max(width, height) / 720))      // an edge spreads over 2.56 sigma
        }
    }
    override fun rows(y0: Int, y1: Int) = FloatArray((y1 - y0) * width * 3) { planes[it % 3][y0 * width + it / 3] }
}

/** An ordinary finished picture. The phone already added contrast, so some is taken back out first. */
class PictureFrame(internal val pixels: IntArray, width: Int, height: Int) : Frame(width, height, 9f, 0) {
    /** The film and exposure Silverlab already gave it, or null if another camera made it. */
    var about: String? = null
    override val gain = .75f      // already exposed: leaves middle grey where it was
    override fun rows(y0: Int, y1: Int): FloatArray {
        val out = FloatArray((y1 - y0) * width * 3); var o = 0
        for (i in y0 * width until y1 * width) {
            val p = pixels[i]; val r = LINEAR[p shr 16 and 255]; val g = LINEAR[p shr 8 and 255]; val b = LINEAR[p and 255]
            out[o++] = .6274f * r + .3293f * g + .0433f * b
            out[o++] = .0691f * r + .9195f * g + .0114f * b
            out[o++] = .0164f * r + .0880f * g + .8956f * b
        }
        return out
    }
    private companion object {
        val LINEAR = FloatArray(256) { val v = it / 255f; (if (v <= .04045f) v / 12.92f else ((v + .055f) / 1.055f).pow(2.4f)).pow(.8f) }
    }
}

/** A RAW photo the phone merged from several shots, with all three colours at every pixel. The numbers mean the same as in [RawFrame]. */
class FullFrame(private val data: ShortArray, width: Int, height: Int, private val black: FloatArray, private val white: Float, private val gains: FloatArray, private val matrix: FloatArray, ev: Float, rotation: Int) : Frame(width, height, ev, rotation) {
    override val raw = true
    override fun rows(y0: Int, y1: Int): FloatArray {
        val m = matrix; val k = FloatArray(3) { gains[it] / (white - black[it]) }; val out = FloatArray((y1 - y0) * width * 3); var i = y0 * width * 3
        for (o in out.indices step 3) {
            val r = min(((data[i++].toInt() and 0xffff) - black[0]) * k[0], 1f); val g = min(((data[i++].toInt() and 0xffff) - black[1]) * k[1], 1f); val b = min(((data[i++].toInt() and 0xffff) - black[2]) * k[2], 1f)
            for (c in 0..2) out[o + c] = max(0f, m[c * 3] * r + m[c * 3 + 1] * g + m[c * 3 + 2] * b)
        }
        return out
    }
    companion object {
        /** A frame with our own white balance, as [RawFrame.balanced]. */
        fun balanced(data: ShortArray, width: Int, height: Int, black: FloatArray, white: Float, eye: Eye, ev: Float, rotation: Int): FullFrame {
            val bw = width / 48; val bh = height / 36; val grid = FloatArray(48 * 36 * 3); val skip = max(1, bw / 10)
            for (i in 0 until 48 * 36) { var n = 0
                for (y in 0 until bh step skip) for (x in 0 until bw step skip) { n++; val at = ((i / 48 * bh + y) * width + i % 48 * bw + x) * 3; for (c in 0..2) grid[i * 3 + c] += ((data[at + c].toInt() and 0xffff) - black[c]) / (white - black[c]) }
                for (c in 0..2) grid[i * 3 + c] /= n }
            val grey = White.estimate(grid, ev, eye); return FullFrame(data, width, height, black, white, RawFrame.gains(grey.toList()), eye.matrix(grey), ev, rotation)
        }
    }
}

/** One RAW sensor frame. [gains] white-balance it; [matrix] takes balanced camera RGB to linear Rec.2020. */
class RawFrame(
    val data: ShortArray, width: Int, height: Int, val cfa: Int,
    val black: FloatArray, val white: Float, val gains: FloatArray, val matrix: FloatArray, ev: Float, rotation: Int,
) : Frame(width, height, ev, rotation) {
    override val raw = true
    private val mosaic = MOSAIC[cfa]

    /**
     * Some phones take black off before handing RAW over and cut whatever falls below it to 0. Only the bright half
     * of the noise is left in deep shadow, which white balance then turns purple. Where about half the pixels are 0,
     * the lost half mirrors the half that's left, so this is what a 0 most likely was, per mosaic position.
     */
    val under: FloatArray by lazy {
        FloatArray(4) { s ->
            if (black[s] > 0) return@FloatArray 0f
            var sum = 0.0; var n = 0
            for (by in 0 until height / 16 step 2) for (bx in 0 until width / 16 step 2) {
                var zeros = 0; var t = 0
                for (y in 0..7) for (x in 0..7) { val v = data[((by * 8 + y) * 2 + s / 2) * width + (bx * 8 + x) * 2 + s % 2].toInt() and 0xffff; if (v == 0) zeros++ else t += v }
                if (zeros in 23..41) { sum += t; n += 64 - zeros }
            }
            if (n < 200) 0f else (-sum / n).toFloat()
        }
    }
    /** Light at a pixel, above black. Can be slightly negative, so that noise averages out to nothing. */
    private fun level(i: Int, s: Int) = (data[i].toInt() and 0xffff).let { if (it == 0) under[s] - black[s] else it - black[s] } / (white - black[s])

    /**
     * How noisy a green pixel is, for 16 steps of brightness (evenly spaced in square root). The two greens
     * of a mosaic cell see almost the same light, so what sets them apart is noise.
     */
    val noise: FloatArray by lazy {
        val g = mosaic.indexOf(1); val d = Array(16) { ArrayList<Float>() }
        for (y in 0 until height / 2 step 3) for (x in 0 until width / 2 step 5) {
            val a = level((y * 2 + g / 2) * width + x * 2 + g % 2, g); val b = level((y * 2 + 1 - g / 2) * width + x * 2 + 1 - g % 2, 3 - g)
            d[step((a + b) / 2)] += abs(a - b)
        }
        var last = 0f
        FloatArray(16) { k -> d[k].let { if (it.size > 100) { it.sort(); last = it[it.size / 2] * 1.05f }; last } }      // median gap to standard deviation
    }
    fun step(light: Float) = (sqrt(max(0f, light)) * 15.99f).toInt().coerceIn(0, 15)

    override fun shrink(): FloatArray {
        val w = width / Q; val h = height / Q; val out = FloatArray(w * h * 3); val m = matrix
        strips(h, 32) { y0, y1 ->
            val c = FloatArray(3)
            for (y in y0 until y1) for (x in 0 until w) {
                c.fill(0f)
                for (j in 0 until Q) for (i in 0 until Q) {
                    val s = (j and 1) * 2 + (i and 1); val ch = mosaic[s]
                    c[ch] += min(level((y * Q + j) * width + x * Q + i, s) * gains[ch], 1f) / (if (ch == 1) 8 else 4)
                }
                val o = (y * w + x) * 3
                for (k in 0..2) out[o + k] = max(0f, m[k * 3] * c[0] + m[k * 3 + 1] * c[1] + m[k * 3 + 2] * c[2])
            }
        }
        return out
    }

    /** Malvar-He-Cutler demosaic of a white-balanced strip. */
    override fun rows(y0: Int, y1: Int): FloatArray {
        val w = width; val h = height; val m = matrix; val out = FloatArray((y1 - y0) * w * 3)
        if (Native.ready) { Native.rows(data, w, h, y0, y1, mosaic, under, black, FloatArray(4) { gains[mosaic[it]] / (white - black[it]) }, m, out); return out }
        val bw = w + 4; val b = FloatArray(bw * (y1 - y0 + 4))   // 2-pixel mirrored border
        for (y in y0 - 2 until y1 + 2) {
            val sy = if (y < 0) -y else if (y >= h) 2 * h - 2 - y else y
            for (x in -2 until w + 2) {
                val sx = if (x < 0) -x else if (x >= w) 2 * w - 2 - x else x
                val s = (sy and 1) * 2 + (sx and 1)
                b[(y - y0 + 2) * bw + x + 2] = min(level(sy * w + sx, s) * gains[mosaic[s]], 1f)
            }
        }
        var o = 0
        for (y in y0 until y1) for (x in 0 until w) {
            val p = (y - y0 + 2) * bw + x + 2; val c = b[p]
            val near = b[p - 1] + b[p + 1]; val vert = b[p - bw] + b[p + bw]
            val far = b[p - 2] + b[p + 2]; val vfar = b[p - 2 * bw] + b[p + 2 * bw]
            val diag = b[p - bw - 1] + b[p - bw + 1] + b[p + bw - 1] + b[p + bw + 1]
            val here = mosaic[(y and 1) * 2 + (x and 1)]
            var r: Float; var g: Float; var bl: Float
            if (here == 1) {
                val across = (5 * c + 4 * near - far - diag + .5f * vfar) / 8
                val down = (5 * c + 4 * vert - vfar - diag + .5f * far) / 8
                g = c
                if (mosaic[(y and 1) * 2 + (x and 1 xor 1)] == 0) { r = across; bl = down } else { r = down; bl = across }
            } else {
                g = (4 * c + 2 * (near + vert) - far - vfar) / 8
                val other = (6 * c + 2 * diag - 1.5f * (far + vfar)) / 8
                if (here == 0) { r = c; bl = other } else { r = other; bl = c }
            }
            r = min(r, 1f); g = min(g, 1f); bl = min(bl, 1f)
            out[o++] = max(0f, m[0] * r + m[1] * g + m[2] * bl)
            out[o++] = max(0f, m[3] * r + m[4] * g + m[5] * bl)
            out[o++] = max(0f, m[6] * r + m[7] * g + m[8] * bl)
        }
        return out
    }

    companion object {
        /** Colour (0 red, 1 green, 2 blue) of each pixel in the 2x2 mosaic: RGGB, GRBG, GBRG, BGGR. */
        val MOSAIC = arrayOf(intArrayOf(0, 1, 1, 2), intArrayOf(1, 0, 2, 1), intArrayOf(1, 2, 0, 1), intArrayOf(2, 1, 1, 0))

        // Bradford-adapted D50 XYZ -> D65 -> linear Rec.2020
        private val XYZ_D50_TO_REC2020 = floatArrayOf(1.6473f, -.3936f, -.2360f, -.6826f, 1.6476f, .0128f, .0297f, -.0629f, 1.2531f)

        private val D65_TO_D50 = floatArrayOf(1.0479f, .0229f, -.0502f, .0296f, .9905f, -.0171f, -.0092f, .0151f, .7517f)

        internal fun times(a: FloatArray, b: FloatArray) = FloatArray(9) { a[it / 3 * 3] * b[it % 3] + a[it / 3 * 3 + 1] * b[it % 3 + 3] + a[it / 3 * 3 + 2] * b[it % 3 + 6] }
        private fun inverse(m: FloatArray): FloatArray {
            fun minor(r: Int, c: Int) = m[(r + 1) % 3 * 3 + (c + 1) % 3] * m[(r + 2) % 3 * 3 + (c + 2) % 3] - m[(r + 1) % 3 * 3 + (c + 2) % 3] * m[(r + 2) % 3 * 3 + (c + 1) % 3]
            val det = (0..2).sumOf { (m[it] * minor(0, it)).toDouble() }.toFloat()
            return FloatArray(9) { minor(it % 3, it / 3) / det }
        }
        /** Forward matrices are optional; the daylight one can be worked out from the colour matrix. */
        private fun forward(colour: FloatArray): FloatArray {
            val grey = FloatArray(3) { colour[it * 3] * .9505f + colour[it * 3 + 1] + colour[it * 3 + 2] * 1.089f }
            val m = times(D65_TO_D50, inverse(colour)); return FloatArray(9) { m[it] * grey[it % 3] }
        }

        /**
         * Balanced camera RGB -> linear Rec.2020, blending the daylight (D65) and tungsten (A) calibrations
         * by how warm the light was, as the DNG spec does. [neutral] is what grey looks like to the camera and
         * [light1] the Exif code of the first calibration's lamp.
         */
        fun colour(neutral: List<Float>, light1: Int, dayForward: FloatArray?, warmForward: FloatArray?, dayColour: FloatArray?, warmColour: FloatArray?): FloatArray {
            if (light1 == 17 && warmColour != null) return colour(neutral, 21, warmForward, dayForward, warmColour, dayColour)   // tungsten listed first
            var fwd = dayForward ?: forward(dayColour!!)
            if (warmForward != null && dayColour != null && warmColour != null) {
                fun ratio(m: FloatArray, x: Float, z: Float) = ln((m[0] * x + m[1] + m[2] * z) / (m[6] * x + m[7] + m[8] * z))
                val day = ratio(dayColour, .9505f, 1.089f); val warm = ratio(warmColour, 1.0985f, .3558f)
                val t = ((ln(neutral[0] / neutral[2]) - warm) / (day - warm)).let { if (it.isNaN()) 1f else it.coerceIn(0f, 1f) }
                val day0 = fwd; fwd = FloatArray(9) { day0[it] * t + warmForward[it] * (1 - t) }
            }
            return times(XYZ_D50_TO_REC2020, fwd)
        }

        /** A frame with our own white balance, judged from the picture itself. */
        fun balanced(data: ShortArray, width: Int, height: Int, cfa: Int, black: FloatArray, white: Float, eye: Eye, ev: Float, rotation: Int): RawFrame {
            val n = White.estimate(grid(data, width, height, cfa, black, white), ev, eye)
            return RawFrame(data, width, height, cfa, black, white, gains(n.toList()), eye.matrix(n), ev, rotation)
        }
        /** A 48 x 36 picture in the camera's own RGB, for judging its light. */
        internal fun grid(data: ShortArray, width: Int, height: Int, cfa: Int, black: FloatArray, white: Float): FloatArray {
            val out = FloatArray(48 * 36 * 3); val bw = width / 96; val bh = height / 72; val mosaic = MOSAIC[cfa]; val skip = max(1, bw / 10)
            for (i in 0 until 48 * 36) { var n = 0
                for (y in 0 until bh step skip) for (x in 0 until bw step skip) { n++; val at = ((i / 48 * bh + y) * width + i % 48 * bw + x) * 2
                    for (s in 0..3) out[i * 3 + mosaic[s]] += ((data[at + s / 2 * width + s % 2].toInt() and 0xffff) - black[s]) / (white - black[s]) / (if (mosaic[s] == 1) 2 else 1) }
                for (c in 0..2) out[i * 3 + c] /= n
            }
            return out
        }

        /** Gains from the neutral point, scaled so the strongest channel keeps gain 1 and clipped lights stay white. */
        fun gains(neutral: List<Float>) = FloatArray(3) { neutral.max() / max(neutral[it], 1e-3f) }
    }
}
