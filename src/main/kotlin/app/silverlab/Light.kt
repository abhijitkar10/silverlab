package app.silverlab

import kotlin.math.*

/**
 * How one camera sees colour, as measured by its maker: matrices from XYZ to the camera's RGB ([colour1], [colour2]) and from
 * balanced RGB back ([forward1], [forward2]), under two lamps. [light1] is the Exif code of the first. [shot] is what the phone took for grey
 * in this one picture, if known: only a check on ours.
 */
class Eye(val light1: Int, val forward1: FloatArray?, val forward2: FloatArray?, val colour1: FloatArray, val colour2: FloatArray?, val shot: FloatArray? = null) {
    /** From RGB balanced for [neutral], which is what grey looks like to the camera, to linear Rec.2020. */
    fun matrix(neutral: FloatArray) = RawFrame.colour(neutral.toList(), light1, forward1, forward2, colour1, colour2)

    /** What grey looks like under daylight and lamps from 10000 K to 2000 K, as logs of red and blue over green. */
    internal val greys: Array<FloatArray> by lazy {
        val day = if (light1 == 17 && colour2 != null) colour2 else colour1; val warm = if (light1 == 17) colour1 else colour2 ?: colour1
        Array(39) { k -> val mired = White.mired(k); val t = ((mired - 153.8f) / 196.4f).coerceIn(0f, 1f); val (x, y) = White.lamp(1e6 / mired)
            val seen = DoubleArray(3) { r -> (0..2).sumOf { c -> (day[r * 3 + c] * (1 - t) + warm[r * 3 + c] * t) * doubleArrayOf(x, y, 1 - x - y)[c] } }
            floatArrayOf(ln(seen[0] / seen[1]).toFloat(), ln(seen[2] / seen[1]).toFloat()) }
    }
    override fun toString() = listOf(floatArrayOf(light1.toFloat()), forward1, forward2, colour1, colour2).joinToString(";") { it?.joinToString(",") ?: "" }
    companion object {
        fun of(text: String) = text.split(";").map { p -> if (p.isEmpty()) null else p.split(",").map { it.toFloat() }.toFloatArray() }.let { Eye(it[0]!![0].toInt(), it[1], it[2], it[3]!!, it[4]) }
    }
}

/** Our own white balance: finds the lamp or daylight that best explains the colours in a picture. */
object White {
    internal fun mired(k: Int) = 100f + 10 * k
    /** Where light of a temperature sits in the xy chart: a glowing lamp up to 3500 K, daylight from 5000 K, and a blend between. */
    internal fun lamp(kelvin: Double): Pair<Double, Double> {
        val a = 1e3 / kelvin; val lx = -.2661239 * a * a * a - .2343589 * a * a + .8776956 * a + .179910
        val ly = if (kelvin < 2222) -1.1063814 * lx * lx * lx - 1.34811020 * lx * lx + 2.18555832 * lx - .20219683 else -.9549476 * lx * lx * lx - 1.37418593 * lx * lx + 2.09137015 * lx - .16748867
        val d = 1e3 / max(kelvin, 4000.0); val dx = if (kelvin <= 7000) -4.6070 * d * d * d + 2.9678 * d * d + .09911 * d + .244063 else -2.0064 * d * d * d + 1.9018 * d * d + .24748 * d + .237040
        val dy = -3 * dx * dx + 2.87 * dx - .275; val f = ((kelvin - 3500) / 1500).coerceIn(0.0, 1.0)
        return lx * (1 - f) + dx * f to ly * (1 - f) + dy * f
    }

    /**
     * What grey looks like in [grid], a small picture in the camera's own RGB, where 1 is full. Every patch votes for the lights
     * that would make it grey. Bright scenes lean towards daylight and dark ones towards lamps, which decides it when
     * nothing in view is grey, so a red wall stays red. [ev] is the scene's brightness.
     */
    fun estimate(grid: FloatArray, ev: Float, eye: Eye): FloatArray {
        val n = grid.size / 3; val r = FloatArray(n); val b = FloatArray(n); val w = FloatArray(n); var all = 1e-6f
        for (i in 0 until n) { val x = grid[i * 3]; val g = grid[i * 3 + 1]; val z = grid[i * 3 + 2]
            if (max(x, max(g, z)) < .9f && g > .004f && min(x, z) > 0) { r[i] = ln(x / g); b[i] = ln(z / g); w[i] = sqrt(g); all += w[i] } }
        fun near(i: Int, x: Float, z: Float, s: Float) = w[i] * exp(-((r[i] - x).pow(2) + (b[i] - z).pow(2)) / (2 * s * s))
        val d = ((ev - 6) / 5).coerceIn(0f, 1f); val usual = 300 - 115 * d; val spread = 75 - 45 * d; val greys = eye.greys
        val score = FloatArray(greys.size) { k -> var v = 0f; for (i in 0 until n) if (w[i] > 0) v += near(i, greys[k][0], greys[k][1], .08f); (v / all + .02f) * exp(-((mired(k) - usual) / spread).pow(2) / 2) }
        val total = score.sum(); val at = FloatArray(2) { c -> var v = 0f; for (k in score.indices) v += score[k] * greys[k][c]; v / total }
        // Then lean towards the greyest patches, as real lamps are often a little green or pink.
        var sr = 0f; var sb = 0f; var sw = .05f * all
        for (i in 0 until n) if (w[i] > 0) { val k = near(i, at[0], at[1], .1f); sr += k * (r[i] - at[0]); sb += k * (b[i] - at[1]); sw += k }
        val ours = floatArrayOf(exp(at[0] + sr / sw), 1f, exp(at[1] + sb / sw)); val shot = eye.shot ?: return ours
        // Some phones describe their own colours wrongly, and then ours is far off: usually under .33 from the phone's, but over .5 on those.
        return if (hypot(ln(ours[0] * shot[1] / shot[0]), ln(ours[2] * shot[1] / shot[2])) > .45f) FloatArray(3) { shot[it] / shot[1] } else ours
    }
}

/** Our own exposure: how much light the sensor should gather, as seconds times ISO. */
object Exposure {
    /** How much to change the exposure by, from a small picture in the camera's RGB. Keeps bright areas unless that would cost two stops. [weight] favours a tapped spot. */
    fun change(grid: FloatArray, weight: (Int) -> Float = { 1f }): Float {
        val n = grid.size / 3; var sum = 0f; var all = 0f; val tops = FloatArray(n)
        for (i in 0 until n) { val w = weight(i); sum += w * grid[i * 3 + 1]; all += w; tops[i] = max(grid[i * 3], max(grid[i * 3 + 1], grid[i * 3 + 2])) }
        val want = .12f / max(sum / all, 1e-4f); tops.sort(); val top = tops[(n * .98f).toInt()]
        return min(want, max(if (top > .95f) .5f else .9f / top, want / 4)).coerceIn(1 / 16f, 16f)
    }

    /** Seconds between flickers of a mains lamp, for a time zone. ponytail: by region, for phones that don't detect it; some countries there differ. */
    fun mains(zone: String) = if (zone.startsWith("America/") || zone in setOf("Asia/Seoul", "Asia/Taipei", "Asia/Manila", "Asia/Riyadh", "Pacific/Honolulu")) 1 / 120.0 else .01

    /**
     * Shutter seconds and ISO that gather [light]. Starts from the [usual] shutter time, goes up to [longest] in the dark, and stays on whole
     * flickers of a lamp, [beat] seconds each, so pictures don't band or pulse.
     */
    fun shutter(light: Double, usual: Double, longest: Double, beat: Double, times: ClosedRange<Double>, isos: IntRange): Pair<Double, Int> {
        fun even(t: Double) = if (t < beat) t else floor(t / beat + 1e-6) * beat
        var t = even(usual)
        if (light / t > 1600) t = even(max(t, min(longest, light / 1600)))
        if (light / t < isos.first) t = even(light / isos.first)
        t = t.coerceIn(times); return t to (light / t).roundToInt().coerceIn(isos)
    }
}

/** What a video costs, and when to warn or stop. */
enum class Quality(val label: String, val height: Int, val bits: Int, val finished: Int) {
    SMALL("Small", 720, 45_000_000, 9_000_000), STANDARD("Standard", 1080, 100_000_000, 20_000_000), HIGH("High", 1512, 180_000_000, 36_000_000);
    /** Bytes a second for the negative, sound and finished clip together. */
    val rate get() = (bits + finished) / 8L + 200_000
}

/** Notices a camera that promises [rate] frames a second but can't hold it. Some phones manage RAW for a few seconds after opening, then slow down. */
class Pace(private val rate: Int) {
    private var from = 0L; private var frames = 0; private var late = 0
    /** Takes each frame's time, in nanoseconds. True once two stretches of three seconds in a row were slow, and for each slow one after that. */
    fun slow(time: Long): Boolean {
        if (from == 0L) from = time else frames++
        val long = (time - from) / 1e9; if (long < 3) return false
        late = if (frames / long < .9 * rate) late + 1 else 0; from = time; frames = 0
        return late >= 2
    }
    companion object { /** A rate that phones like that can hold. */ const val STEADY = 12 }
}

/** The phone's state while recording. [heat] is Android's thermal status and [soon] how close it will be to severe in ten seconds, where 1 is there. */
class Strain(val free: Long, val battery: Int, val charging: Boolean, val heat: Int, val soon: Float) {
    private val flat get() = !charging && battery <= 5
    private val hot get() = heat >= 3 || soon >= 1
    /** Why recording has to stop, or can't start. */
    fun stop() = when { free < SPARE -> "storage is nearly full"; hot -> "the phone is too hot"; flat -> "the battery is nearly empty"; else -> null }
    fun warning(rate: Long) = when { heat >= 2 || soon >= .9f -> "Phone is getting hot"; seconds(free, rate) < 120 -> "Storage is running low"; !charging && battery <= 15 -> "Battery is running low"; else -> null }
    companion object {
        /** Always left free, so the phone keeps working and there is room to finish. */
        const val SPARE = 1_000_000_000L
        fun seconds(free: Long, rate: Long) = max(0, free - SPARE) / rate
    }
}
