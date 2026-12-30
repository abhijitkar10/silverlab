package app.silverlab

import kotlin.math.*

/**
 * Makes a photo look edited. First [dodge] evens out the light before the film sees it, as a printer would with their
 * hands under the enlarger. Then [edit] builds a colour lookup table (LUT) for that one photo: levels, colour and a [Grade].
 */
class Grade(val name: String, val about: String, internal val fit: (Scene) -> Float, internal val paint: (FloatArray) -> Unit)

/** What a photo looks like, from a small developed copy. The shares run from 0 to 1. */
class Scene(pixels: IntArray, f: Frame, val people: Boolean) {
    private val lab = FloatArray(3)
    internal val sample = IntArray(min(pixels.size, 4000)) { pixels[(it.toLong() * pixels.size / min(pixels.size, 4000)).toInt()] }
    val night: Float
    val warm: Float; val green: Float; val blue: Float
    val bright: Float; val range: Float
    /** Colour strength: the average, and what the most colourful tenth reaches. */
    val colour: Float; val vivid: Float
    /** Brightness (0 to 1, as on screen) that nearly everything is above, and below. */
    val low: Float; val high: Float
    init {
        var w = 0; var g = 0; var b = 0; val c = FloatArray(sample.size); val l = FloatArray(sample.size)
        sample.forEachIndexed { i, p ->
            unpack(p, lab); l[i] = luma(lab); toLab(lab); val chroma = hypot(lab[1], lab[2]); c[i] = chroma
            if (chroma > .035f) when (hue(lab)) { in 20f..105f -> w++; in 105f..170f -> g++; in 190f..290f -> b++ }
        }
        l.sort(); val n = sample.size.toFloat(); warm = w / n; green = g / n; blue = b / n; colour = c.average().toFloat(); c.sort(); vivid = c[(n * .9f).toInt()]
        low = l[(n * .005f).toInt()]; high = l[(n * .995f).toInt()]; bright = l.average().toFloat(); range = l[(n * .95f).toInt()] - l[(n * .05f).toInt()]
        night = if (f is RawFrame) ((5 - f.ev) / 6).coerceIn(0f, 1f) else step(.36f, .2f, bright)     // finished pictures don't say how bright it was
    }
}

/** A colour lookup table: [size] steps each of red, green and blue, red fastest, as in a .cube file. */
class Lut(val size: Int, val data: FloatArray) {
    /** Looks up [c] (0 to 1) in place, blending the four nearest entries so greys stay grey. */
    fun paint(c: FloatArray) {
        val n = size - 1; val r = c[0].coerceIn(0f, 1f) * n; val g = c[1].coerceIn(0f, 1f) * n; val b = c[2].coerceIn(0f, 1f) * n
        val ri = min(r.toInt(), n - 1); val gi = min(g.toInt(), n - 1); val bi = min(b.toInt(), n - 1)
        val fr = r - ri; val fg = g - gi; val fb = b - bi; val sr = 3; val sg = size * 3; val sb = size * size * 3
        val o = ri * sr + gi * sg + bi * sb; val far = o + sr + sg + sb
        // Walk from the near corner to the far one along the strongest colour first.
        val hi = max(fr, max(fg, fb)); val lo = min(fr, min(fg, fb)); val mid = fr + fg + fb - hi - lo
        val first = if (hi == fr) sr else if (hi == fg) sg else sb
        val last = if (lo == fb && first != sb) sb else if (lo == fg && first != sg) sg else sr
        val a = o + first; val z = far - last
        for (k in 0..2) c[k] = data[o + k] * (1 - hi) + data[a + k] * (hi - mid) + data[z + k] * (mid - lo) + data[far + k] * lo
    }

    /** Recolours finished pixels in place. */
    fun apply(px: IntArray) = strips(px.size, 1 shl 16) { a, b ->
        val c = FloatArray(3)
        for (i in a until b) { unpack(px[i], c); paint(c); px[i] = -0x1000000 or (code(c[0]) shl 16) or (code(c[1]) shl 8) or code(c[2]) }
    }
    private fun code(v: Float) = (v * 255 + .5f).toInt().coerceIn(0, 255)

    companion object {
        fun bake(size: Int = 33, paint: (FloatArray) -> Unit): Lut {
            val data = FloatArray(size * size * size * 3)
            strips(size, 1) { b, _ -> val c = FloatArray(3); for (g in 0 until size) for (r in 0 until size) {
                c[0] = r / (size - 1f); c[1] = g / (size - 1f); c[2] = b / (size - 1f); paint(c); c.copyInto(data, ((b * size + g) * size + r) * 3) } }
            return Lut(size, data)
        }

        /** Reads a 3D .cube file. Throws [IllegalArgumentException], with a reason to show, if it isn't one. */
        fun read(lines: Sequence<String>): Lut {
            var size = 0; var n = 0; var data = FloatArray(0); val lo = floatArrayOf(0f, 0f, 0f); val hi = floatArrayOf(1f, 1f, 1f)
            for (raw in lines) {
                val line = raw.trim().trimStart('\uFEFF'); if (line.isEmpty() || line[0] == '#') continue
                val w = line.split(' ', '\t').filter { it.isNotEmpty() }
                when {
                    w[0] == "LUT_1D_SIZE" -> throw IllegalArgumentException("That LUT only changes brightness curves. Silverlab needs a 3D one.")
                    w[0] == "LUT_3D_SIZE" -> { size = w.getOrNull(1)?.toIntOrNull() ?: 0; require(size in 2..129) { "That LUT has a size Silverlab can't use" }; data = FloatArray(size * size * size * 3) }
                    w[0] == "DOMAIN_MIN" || w[0] == "DOMAIN_MAX" -> for (k in 0..2) (if (w[0] == "DOMAIN_MIN") lo else hi)[k] = w.getOrNull(k + 1)?.toFloatOrNull() ?: throw IllegalArgumentException("That LUT file is damaged")
                    line[0].isLetter() -> {}      // titles and other notes
                    else -> { require(size > 0 && n + 3 <= data.size && w.size >= 3) { "That isn't a LUT file Silverlab can read" }
                        for (k in 0..2) data[n++] = w[k].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-1f, 2f) ?: throw IllegalArgumentException("That LUT file is damaged") }
                }
            }
            require(size > 0) { "That isn't a LUT file Silverlab can read" }; require(n == data.size) { "That LUT file is incomplete" }
            require(lo.all { it == 0f } && hi.all { it == 1f }) { "That LUT is made for special video footage, not photos" }
            return Lut(size, data)
        }
    }
}

// ---- Colour tools. Colours are RGB from 0 to 1 as shown on screen, changed in place. ----

private fun unpack(p: Int, c: FloatArray) { c[0] = (p shr 16 and 255) / 255f; c[1] = (p shr 8 and 255) / 255f; c[2] = (p and 255) / 255f }
private fun luma(c: FloatArray) = .2126f * c[0] + .7152f * c[1] + .0722f * c[2]
private fun linear(v: Float) = v.coerceIn(0f, 1f).let { if (it <= .04045f) it / 12.92f else ((it + .055f) / 1.055f).pow(2.4f) }
private fun screen(v: Float) = v.coerceIn(0f, 1f).let { if (it <= .0031308f) it * 12.92f else 1.055f * it.pow(1 / 2.4f) - .055f }
private fun step(a: Float, b: Float, v: Float) = ((v - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
private inline fun each(c: FloatArray, f: (Float, Int) -> Float) { for (k in 0..2) c[k] = f(c[k], k) }

/** To Oklab: lightness, then two colour axes on which equal distances look about equally different. */
private fun toLab(c: FloatArray) {
    val r = linear(c[0]); val g = linear(c[1]); val b = linear(c[2])
    val l = cbrt(.4122215f * r + .5363325f * g + .0514460f * b); val m = cbrt(.2119035f * r + .6806995f * g + .1073970f * b); val s = cbrt(.0883025f * r + .2817188f * g + .6299787f * b)
    c[0] = .2104543f * l + .7936178f * m - .0040720f * s; c[1] = 1.9779985f * l - 2.4285922f * m + .4505937f * s; c[2] = .0259040f * l + .7827718f * m - .8086758f * s
}
private fun fromLab(c: FloatArray) {
    val l = (c[0] + .3963378f * c[1] + .2158038f * c[2]).pow(3); val m = (c[0] - .1055613f * c[1] - .0638542f * c[2]).pow(3); val s = (c[0] - .0894842f * c[1] - 1.2914855f * c[2]).pow(3)
    c[0] = screen(4.0767417f * l - 3.3077116f * m + .2309699f * s); c[1] = screen(-1.2684380f * l + 2.6097574f * m - .3413194f * s); c[2] = screen(-.0041961f * l - .7034186f * m + 1.7076147f * s)
}
private fun hue(lab: FloatArray) = Math.floorMod((atan2(lab[2], lab[1]) * 180 / PI.toFloat()).toInt(), 360).toFloat()

private fun contrast(c: FloatArray, k: Float, pivot: Float = .45f) = each(c) { v, _ -> val x = v.coerceIn(0f, 1f)
    if (x < pivot) pivot * (x / pivot).pow(k) else 1 - (1 - pivot) * ((1 - x) / (1 - pivot)).pow(k) }
private fun colourful(c: FloatArray, k: Float) { val y = luma(c); each(c) { v, _ -> y + (v - y) * k } }
/** Like [colourful], but leaves colours that are already strong alone, and is gentle on skin. */
private fun vibrance(c: FloatArray, k: Float) {
    val had = c.max() - c.min(); val skin = c.copyOf().let { toLab(it); 1 - step(0f, 35f, abs(hue(it) - 55)) }
    colourful(c, 1 + k * (1 - had) * (1 - .6f * skin))
}
private fun balance(c: FloatArray, r: Float, b: Float) { val n = .2126f * r + .7152f + .0722f * b; c[0] = screen(linear(c[0]) * r / n); c[1] = screen(linear(c[1]) / n); c[2] = screen(linear(c[2]) * b / n) }
/** Tints shadows and highlights separately without changing how bright they are. */
private fun split(c: FloatArray, shadows: FloatArray, lights: FloatArray, k: Float) {
    val y = luma(c); val s = (1 - step(0f, .6f, y)) * k; val h = step(.4f, 1f, y) * k; val a = luma(shadows); val b = luma(lights)
    each(c) { v, i -> v + (shadows[i] - a) * s + (lights[i] - b) * h }
}
private fun fade(c: FloatArray, black: FloatArray, white: FloatArray) = each(c) { v, i -> black[i] + (white[i] - black[i]) * v.coerceIn(0f, 1f) }
private fun shoulder(c: FloatArray, from: Float, k: Float) = each(c) { v, _ -> val x = v.coerceIn(0f, 1f); if (x <= from) x else ((x - from) / (1 - from)).let { from + (1 - from) * (it - k * it * it * (1 - it)) } }
/** Changes how strong, and optionally how light, the colours around one hue are. */
private fun only(c: FloatArray, hue: Float, width: Float, k: Float, lighter: Float = 0f) {
    toLab(c); val w = 1 - step(0f, width, abs((hue(c) - hue + 540) % 360 - 180)); val m = 1 + (k - 1) * w
    c[0] += lighter * w * min(1f, hypot(c[1], c[2]) * 8); c[1] *= m; c[2] *= m; fromLab(c)
}
/** Pulls every colour towards one hue or its opposite. */
private fun twoTone(c: FloatArray, hue: Float, k: Float) {
    toLab(c); val chroma = hypot(c[1], c[2]); val a = atan2(c[2], c[1]); val t = a - k / 2 * sin(2 * (a - hue * PI.toFloat() / 180))
    c[1] = chroma * cos(t); c[2] = chroma * sin(t); fromLab(c)
}
private fun grey(c: FloatArray, r: Float, g: Float, b: Float) = c.fill(screen(linear(c[0]) * r + linear(c[1]) * g + linear(c[2]) * b))
private fun f(vararg v: Float) = v

// ---- The grades ----

/*
 * Cinema, Moody, Vintage, Silver and Golden started from the LUT recipes in Remotion's @remotion/luts package
 * (github.com/remotion-dev/remotion, by Jonny Burger, MIT licence; see assets/NOTICE.txt), then were retuned on photos from
 * this app. The others are Silverlab's own.
 */
val GRADES = listOf(
    Grade("Clean", "Clear and natural, just better light", { .55f + if (it.people) .15f else 0f }) { },
    Grade("Cinema", "Teal shadows, warm skin and lights", { .35f + .5f * min(it.warm, .5f) + .3f * min(it.blue, .4f) + .2f * it.night + (if (it.people) .15f else 0f) - .5f * it.green }) { c ->
        twoTone(c, 52f, .5f); split(c, f(.1f, .42f, .52f), f(1f, .82f, .6f), .17f); contrast(c, 1.12f); only(c, 225f, 70f, 1.12f); shoulder(c, .72f, .3f) },
    Grade("Golden", "Warm evening glow", { .25f + .7f * it.warm + .15f * it.green - .5f * it.night - .4f * it.blue }) { c ->
        balance(c, 1.10f, .84f); split(c, f(.5f, .42f, .44f), f(1f, .9f, .7f), .12f); contrast(c, 1.06f); only(c, 125f, 45f, .85f); shoulder(c, .7f, .35f) },
    Grade("Moody", "Dark, muted greens, quiet colour", { .2f + .9f * it.green + .3f * (1 - it.bright) - .4f * it.night - .3f * it.blue }) { c ->
        each(c) { v, _ -> v.coerceIn(0f, 1f).pow(1.14f) }; contrast(c, 1.14f, .38f); only(c, 135f, 60f, .6f, -.02f); only(c, 255f, 50f, .78f)
        split(c, f(.26f, .42f, .42f), f(1f, .9f, .78f), .11f); fade(c, f(.03f, .038f, .043f), f(.96f, .95f, .93f)) },
    Grade("Airy", "Bright, soft and light", { .1f + .6f * step(.35f, .65f, it.bright) + (if (it.people) .3f else 0f) - it.night }) { c ->
        each(c) { v, _ -> v.coerceIn(0f, 1f).pow(.82f) }; only(c, 125f, 50f, .8f, .02f); only(c, 245f, 55f, .85f, .03f); colourful(c, .92f)
        fade(c, f(.055f, .055f, .06f), f(1f, .995f, .985f)); shoulder(c, .7f, .2f) },
    Grade("Alpine", "Deep skies, crisp whites", { .15f + 1.1f * it.blue + .3f * it.green - .5f * it.night - (if (it.people) .3f else 0f) }) { c ->
        only(c, 245f, 55f, 1.22f, -.045f); only(c, 130f, 45f, 1.08f, -.015f); split(c, f(.36f, .42f, .5f), f(1f, .97f, .9f), .09f); contrast(c, 1.14f, .5f) },
    Grade("Neon", "Magenta and cyan city nights", { .05f + .85f * it.night * step(.04f, .12f, it.vivid) - .3f * it.green }) { c ->
        split(c, f(.34f, .28f, .62f), f(1f, .82f, .92f), .14f); only(c, 330f, 70f, 1.25f); only(c, 225f, 60f, 1.25f); only(c, 100f, 40f, .8f); contrast(c, 1.12f, .4f) },
    Grade("Vintage", "Faded print, soft warm whites", { .3f + .25f * it.warm - .2f * it.night - .2f * it.blue }) { c ->
        balance(c, 1.06f, .88f); fade(c, f(.07f, .066f, .082f), f(.97f, .935f, .84f)); split(c, f(.34f, .44f, .4f), f(1f, .9f, .66f), .11f); colourful(c, .82f); shoulder(c, .6f, .4f) },
    Grade("Silver", "Hard contrast, drained colour", { .1f + .5f * step(.07f, .03f, it.vivid) + .15f * it.range - (if (it.people) .1f else 0f) }) { c ->
        val y = luma(c); each(c) { v, _ -> val o = if (y < .5f) 2 * v * y else 1 - 2 * (1 - v) * (1 - y); v + (o - v) * .5f }
        colourful(c, .55f); split(c, f(.4f, .46f, .5f), f(.96f, .98f, 1f), .06f); shoulder(c, .7f, .3f) },
    Grade("Noir", "Black and white with deep skies", { .05f + .7f * step(.045f, .01f, it.vivid) + .15f * it.range + .1f * it.night }) { c ->
        grey(c, .5f, .42f, .08f); contrast(c, 1.25f, .44f) },
)

/** A grade that suits a photo, and how strongly to use it. */
class Pick(val grade: Grade, val strength: Float, val score: Float)

/** Levels and colour that suit this photo, before any grade. */
private fun basics(s: Scene): (FloatArray) -> Unit {
    val low = min(s.low, .12f) * .8f; val high = 1 - (1 - max(s.high, .82f)) * (.65f - .5f * s.night)     // a night stays a night
    val punch = 1 + .22f * step(.75f, .45f, s.range); val vivid = ((.085f - s.colour) * 4).coerceIn(.04f, .3f) * if (s.colour < .008f) 0f else 1f
    return { c -> each(c) { v, _ -> (v - low) / (high - low) }; contrast(c, punch); vibrance(c, vivid) }
}

/** The LUT for one photo: [grade] mixed in by [strength] (1 is the full recipe) over levels made for the scene. */
fun edit(s: Scene, grade: Grade, strength: Float): Lut {
    val fix = basics(s); val had = ThreadLocal.withInitial { FloatArray(3) }
    return Lut.bake { c -> fix(c); val b = had.get(); c.copyInto(b); grade.paint(c); each(c) { v, k -> (b[k] + (v - b[k]) * strength).coerceIn(0f, 1f) } }
}

/**
 * Tries every grade on the photo and ranks them, best first. A grade scores for suiting the scene and for setting colours
 * further apart, and loses for crushing blacks, blowing whites or shifting skin. ponytail: rules and measurements tuned by
 * eye on test photos; a model trained on people's choices would judge taste better.
 */
fun recommend(s: Scene, grades: List<Grade> = GRADES): List<Pick> {
    val fix = basics(s); val before = s.sample.map { p -> FloatArray(3).also { unpack(p, it); fix(it) } }; val lab = before.map { it.copyOf().also(::toLab) }
    fun spread(l: List<FloatArray>): Float { val a = l.map { it[1] }.average(); val b = l.map { it[2] }.average(); return sqrt(l.sumOf { (it[1] - a).pow(2) + (it[2] - b).pow(2) } / l.size).toFloat() }
    fun lost(l: List<FloatArray>) = l.count { it.max() < .012f || it.min() > .988f } / l.size.toFloat()
    val apart = spread(lab); val gone = lost(before)
    return grades.map { g ->
        val full = before.map { it.copyOf().also(g.paint) }; val fl = full.map { it.copyOf().also(::toLab) }
        fun moved(which: (Int) -> Boolean): Float { var d = 0.0; var n = 1; for (i in lab.indices) if (which(i)) { n++; for (k in 0..2) d += (fl[i][k] - lab[i][k]).pow(2) }; return sqrt(d / n).toFloat() }
        val all = moved { true }; val strength = if (all < .01f) 1f else ((if (s.people) .04f else .05f) / all).coerceIn(.4f, if (s.people) .7f else .9f)
        val skin = if (s.people) moved { i -> hue(lab[i]) in 35f..80f && hypot(lab[i][1], lab[i][2]) in .03f..0.15f } else 0f
        Pick(g, strength, g.fit(s) + 4 * (spread(fl) - apart).coerceIn(-.03f, .04f) - 1.5f * max(0f, lost(full) - gone) - 2.5f * skin)
    }.sortedByDescending { it.score }
}

/**
 * How much more or less light each area should get, at 1/[Q] size: bright skies held back, shadows opened, fine texture
 * lifted, corners slightly darker. Edges are respected, so there are no halos. [amount] 0 changes nothing.
 */
fun dodge(f: Frame, amount: Float = 1f): FloatArray {
    val w = f.width / Q; val h = f.height / Q; val q = f.small
    val l = FloatArray(w * h) { log2(max(0f, .2627f * q[it * 3] + .678f * q[it * 3 + 1] + .0593f * q[it * 3 + 2]) + 2e-4f) }
    // An edge-aware blur (guided filter), worked out on a small copy.
    val sw = w / 4; val sh = h / 4; val r = max(2, max(sw, sh) / 20)
    val s = FloatArray(sw * sh) { var t = 0f; for (j in 0..3) for (i in 0..3) t += l[(it / sw * 4 + j) * w + it % sw * 4 + i]; t / 16 }
    val mean = box(s, sw, sh, r); val square = box(FloatArray(s.size) { s[it] * s[it] }, sw, sh, r)
    val a = FloatArray(s.size) { val v = max(0f, square[it] - mean[it] * mean[it]); v / (v + .35f) }; val b = box(FloatArray(s.size) { mean[it] * (1 - a[it]) }, sw, sh, r); val slope = box(a, sw, sh, r)
    fun at(m: FloatArray, x: Int, y: Int): Float {
        val gx = ((x + .5f) / 4 - .5f).coerceIn(0f, sw - 1f); val gy = ((y + .5f) / 4 - .5f).coerceIn(0f, sh - 1f); val u = min(gx.toInt(), sw - 2); val v = min(gy.toInt(), sh - 2); val fx = gx - u; val fy = gy - v
        return (m[v * sw + u] * (1 - fx) + m[v * sw + u + 1] * fx) * (1 - fy) + (m[(v + 1) * sw + u] * (1 - fx) + m[(v + 1) * sw + u + 1] * fx) * fy
    }
    val sorted = s.sortedArray(); val lo = sorted[sorted.size / 20]; val hi = sorted[sorted.size * 19 / 20]; val centre = s.average().toFloat()
    val night = ((5 - f.ev) / 6).coerceIn(0f, 1f); val raw = if (f.raw) 1f else .6f         // finished pictures were evened out once already
    val even = ((hi - lo - 2.5f) / max(hi - lo, 1f)).coerceIn(0f, .42f) * raw
    val grey = log2(.18f / Engine.meter(f, PORTRAIT)); val lift = if (f.raw) .65f else .9f
    val out = FloatArray(w * h)
    strips(h, 16) { y0, y1 -> for (y in y0 until y1) for (x in 0 until w) {
        val v = l[y * w + x]; val base = at(slope, x, y) * v + at(b, x, y); var stops = -even * (base - centre)
        val under = grey - base; val seen = step(5f, 2.6f, under)                                    // 0 in black, 1 where there is something to see
        if (stops > 0) stops *= if (f.raw) 1 - .65f * night else seen                                // dark stays dark, and quiet
        // People in dim places sit two or three stops under grey. Lift that, but not the black of a night sky.
        stops += lift * step(.5f, 1.8f, under) * seen
        stops += .28f * raw * (v - base).coerceIn(-1f, 1f) * (1 - .6f * night)
        val dx = x * 2f / w - 1; val dy = y * 2f / h - 1; stops -= .22f * ((dx * dx + dy * dy) / 2).pow(1.5f)
        out[y * w + x] = 2f.pow(stops.coerceIn(-1.6f, 1.5f) * amount)
    } }
    return out
}
private fun box(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
    val t = FloatArray(w * h); val out = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) { val a = max(0, x - r); val b = min(w - 1, x + r); var s = 0f; for (i in a..b) s += src[y * w + i]; t[y * w + x] = s / (b - a + 1) }
    for (y in 0 until h) for (x in 0 until w) { val a = max(0, y - r); val b = min(h - 1, y + r); var s = 0f; for (i in a..b) s += t[i * w + x]; out[y * w + x] = s / (b - a + 1) }
    return out
}
