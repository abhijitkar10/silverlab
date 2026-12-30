package app.silverlab

import android.graphics.Bitmap
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.tan

/**
 * [Engine] for moving pictures, worked out on the graphics chip. [Chip] runs [MATHS] for the viewfinder and finished clips alike, and
 * adds `size`, the picture's, `cam`, the scene at a point, and `speck`, the grain there.
 * Glow, edges and grain follow the same rules as the photo, but are worked out from fewer points to keep up with the camera.
 */
object Look {
    const val WIDTH = 1440
    const val TILE = 512

    const val MATHS = """
        uniform float gain, sat, mono, slide, clip, edge, unit, um, bits;   // clip above 0 means a digital camera; unit is points per video pixel
        uniform float soft, tape, smear, late, ring, sway;   // in video pixels; tape above 0 means a camcorder
        uniform vec2 along;                                  // which way is right, as the phone is held
        uniform vec3 shake;                                  // this frame's wobble, across and down, and its brightness
        uniform float phase;
        uniform vec2 at0, at1, at2;                          // where in the grain patch this frame starts, per layer
        uniform vec3 balance, contrast, bw, grey, slope, hal, rough;
        uniform vec3 d0, d1, d2, s0, s1, s2, w0, w1, w2;     // fast, medium, slow crystals: density, speed, spread
        uniform vec3 m0, m1, m2;

        float luma(vec3 c) { return dot(c, vec3(.299, .587, .114)); }
        vec3 source(vec2 p) {                                // the camera's picture, softened as Engine.fit and Engine.tape do
            if (tape > 0.0) {
                float y = 0.0; vec3 c = vec3(0.0);
                for (int i = -3; i <= 3; i++) { float k = float(i) / 4.0; y += (1.0 - abs(k)) / 4.0 * luma(cam(p + along * (k * tape * unit))); }
                for (int i = -4; i <= 4; i++) { float k = float(i) / 5.0; c += (1.0 - abs(k)) / 5.0 * cam(p + along * ((k * smear - late) * unit)); }
                y += ring * (y - (luma(cam(p - along * tape * unit)) + luma(cam(p + along * tape * unit))) / 2.0);
                return max(c + y - luma(c), 0.0);
            }
            vec3 c = cam(p);
            if (soft > 0.0) {
                for (int i = 0; i < 8; i++) { float a = float(i) * 2.39996; c += cam(p + soft * unit * sqrt((float(i) + 1.0) / 8.0) * vec2(cos(a), sin(a))); }
                c /= 9.0;
            }
            return c;
        }
        vec3 light(vec3 c) {
            vec3 lin = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
            float hot = clamp((max(lin.r, max(lin.g, lin.b)) - 0.9) * 10.0, 0.0, 1.0);   // as Engine.unclip
            return lin * (1.0 + 4.0 * hot * hot) * gain * balance;
        }
        vec3 layers(vec3 e) { return mono > 0.5 ? vec3(dot(e, bw)) : e; }
        vec3 logE(vec3 e) { return log2(max(e, vec3(1e-6)) / 0.18) * 0.30103; }
        vec3 grown(vec3 l, vec3 s, vec3 w) { return 1.0 / (1.0 + exp((s - l) / w)); }
        vec3 density(vec3 l) { return (d0 * grown(l, s0, w0) + d1 * grown(l, s1, w1) + d2 * grown(l, s2, w2) - grey) / slope; }

        vec3 look(vec2 p) {
            vec2 mid = p - size / 2.0; vec2 down = vec2(-along.y, along.x);
            vec2 q = vec2(dot(mid, along), dot(mid, down)) / unit;           // place in the upright picture, in video pixels
            vec3 n0 = (speck(q + at0) - 0.5) * bits; vec3 n1 = (speck(q + at1) - 0.5) * bits; vec3 n2 = (speck(q + at2) - 0.5) * bits;
            p += shake.xy * unit;
            if (sway > 0.0) p += along * (sway * unit * (sin(q.y * 0.0225 + phase) + 0.08 * bits * (speck(vec2(at2.x, q.y + at2.y)).r - 0.5)));
            vec3 e = light(source(p)) * shake.z;
            float px = unit / um;                            // points per micron of film
            if (hal.r + hal.b > 0.0) {                       // glow: 16 looks around the point, 70 and 260 microns wide
                vec3 g = vec3(0.0); float a = n0.r * 40.0;
                for (int i = 0; i < 16; i++) {
                    float k = float(i); float u = k < 10.0 ? (k + 0.5) / 10.0 : (k - 9.5) / 6.0;
                    float r = (k < 10.0 ? 70.0 : 260.0) * px * sqrt(-2.0 * log(1.0 - u)); a += 2.39996;
                    g += light(cam(p + r * vec2(cos(a), sin(a))));
                }
                e = (e + hal * g / 16.0) / (1.0 + hal);
            }
            vec3 around = vec3(0.0);
            if (edge > 0.0) { float r = 50.0 * px; around = (light(cam(p + vec2(r, 0.0))) + light(cam(p - vec2(r, 0.0))) + light(cam(p + vec2(0.0, r))) + light(cam(p - vec2(0.0, r)))) / 4.0; }
            if (clip > 0.0) {
                vec3 x = logE(min(e, vec3(clip)));
                if (edge > 0.0) x += clamp(edge * (x - logE(min(around, vec3(clip)))), -0.25, 0.25);
                if (tape <= 0.0) {
                    vec3 s = 0.18 / max(e, vec3(1e-6));
                    x += min(vec3(0.3), rough * sqrt(s + s * s * 0.02778)) * step(e, vec3(clip)) * vec3(n0.r + n0.g + n0.b, n1.r + n1.g + n1.b, n2.r + n2.g + n2.b);
                }
                e = 0.18 * pow(vec3(10.0), x);
                vec3 o = density(logE(vec3(dot(e, m0), dot(e, m1), dot(e, m2))));
                if (tape > 0.0) o += vec3(n0.r + n0.b, n0.r - .1942 * n0.g - .5094 * n0.b, n0.r + n0.g) / 255.0;    // streaks in brightness and two colours
                return clamp(o, 0.0, 1.0);
            }
            vec3 l = logE(layers(e));
            vec3 a = grown(l, s0, w0); vec3 b = grown(l, s1, w1); vec3 c = grown(l, s2, w2);
            vec3 x = (d0 * a + d1 * b + d2 * c - grey) / slope;
            x += clamp(edge * (x - density(logE(layers(around)))), -0.25, 0.25);
            x += sat * (x - dot(x, vec3(1.0 / 3.0)));
            vec3 fast = sqrt(d0 * a * (1.0 - a)); vec3 some = 0.75 * sqrt(d1 * b * (1.0 - b)); vec3 slow = 0.55 * sqrt(d2 * c * (1.0 - c));
            vec3 n = vec3(fast.r * n0.r + some.r * n0.g + slow.r * n0.b, fast.g * n1.r + some.g * n1.g + slow.g * n1.b, fast.b * n2.r + some.b * n2.g + slow.b * n2.b);
            x += rough * (mono > 0.5 ? n.rrr : n);
            vec3 o = slide > 0.5 ? min(pow(vec3(10.0), contrast * x - 0.745), vec3(1.0)) : 1.0 / (1.0 + 4.55556 * pow(vec3(10.0), -contrast * x));
            if (mono < 0.5) o = vec3(dot(o, vec3(1.6605, -.5876, -.0728)), dot(o, vec3(-.1246, 1.1329, -.0083)), dot(o, vec3(-.0182, -.1006, 1.1187)));
            o = clamp(o, 0.0, 1.0);
            return mix(o * 12.92, 1.055 * pow(max(o, vec3(1e-6)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), o));
        }
    """

    /** Everything about a look that stays the same from frame to frame, by the names in [MATHS], and its patch of grain. */
    class Recipe(val film: Film, val numbers: Map<String, FloatArray>, val grain: Bitmap)
    private val recipes = java.util.concurrent.ConcurrentHashMap<Film, Recipe>()
    /** Takes a moment the first time for each film. */
    fun recipe(film: Film) = recipes.getOrPut(film) {
        val tiles = Engine.speckles(film, WIDTH); val bits = tiles.maxOf { t -> t.maxOf { kotlin.math.abs(it) } } * 2
        fun byte(v: Float) = (v / bits * 255 + 127.5f + .5f).toInt().coerceIn(0, 255)
        val px = IntArray(TILE * TILE) { -0x1000000 or (byte(tiles[0][it]) shl 16) or (byte(tiles[1][it]) shl 8) or byte(tiles[2][it]) }
        Recipe(film, numbers(film) + ("bits" to floatArrayOf(bits)), Bitmap.createBitmap(px, TILE, TILE, Bitmap.Config.ARGB_8888))
    }

    internal fun numbers(film: Film): Map<String, FloatArray> = buildMap {
        val s = Engine.stock(film); val tape = film.digital?.tape
        fun each(name: String, f: (Int) -> Float) = put(name, FloatArray(3) { f(it.coerceAtMost(s.layers - 1)) })
        fun one(name: String, v: Float) = put(name, floatArrayOf(v))
        one("sat", film.sat); one("mono", if (film.bw != null) 1f else 0f); one("slide", if (film.reversal) 1f else 0f); one("edge", film.edge)
        one("clip", film.digital?.clip ?: 0f); one("um", film.frameUm / WIDTH)
        val s720 = WIDTH / 720f          // the camera's own picture is already as soft as a camcorder's lens
        one("soft", if (tape != null) 0f else film.soft * s720 * .8f); one("tape", (tape?.soft ?: 0f) * s720 / 1.106f); one("smear", (tape?.smear ?: 0f) * s720 / 1.106f)
        one("late", (tape?.late ?: 0f) * s720); one("ring", tape?.ring ?: 0f); one("sway", (tape?.sway ?: 0f) * s720)
        put("balance", film.balance); put("bw", film.bw ?: FloatArray(3)); put("hal", film.halation); put("rough", FloatArray(3) { s.rough[it.coerceAtMost(s.layers - 1)] })
        each("contrast") { film.contrast[it] }; each("grey") { s.grey[it] }; each("slope") { s.slope[it] }
        for (j in 0..2) put("m$j", FloatArray(3) { film.digital?.mix?.get(j * 3 + it) ?: 0f })
        for (j in 0..2) { each("d$j") { film.curves[it][j * 3] }; each("s$j") { film.curves[it][j * 3 + 1] - s.anchor[it] }; each("w$j") { film.curves[it][j * 3 + 2] } }
    }

    private val random = java.util.Random()
    /** What changes from one frame to the next: the grain, the waver of tape, and small film's wobble and flicker in the gate. */
    fun moment(film: Film, seconds: Float): Map<String, FloatArray> = buildMap {
        for (i in 0..2) put("at$i", FloatArray(2) { random.nextInt(TILE).toFloat() })
        put("phase", floatArrayOf(seconds % 100 * 2.5f))
        fun shaky(by: Float) = if (film.frameUm < 10000) random.nextGaussian().toFloat() * by else 0f
        put("shake", floatArrayOf(shaky(1.2f), shaky(1.2f), 1 + shaky(.012f)))
    }
    /**
     * Where a place in a picture comes from on the sensor, both measured 0 to 1 from the top left, as an OpenGL matrix. [rotation] is how far
     * the sensor's picture must turn clockwise to be upright, and [mirror] flips it afterwards, as a selfie viewfinder does.
     */
    fun place(rotation: Int, mirror: Boolean = false): FloatArray {
        val m = when (rotation) { 90 -> floatArrayOf(0f, -1f, 1f, 0f, 0f, 1f); 180 -> floatArrayOf(-1f, 0f, 0f, -1f, 1f, 1f); 270 -> floatArrayOf(0f, 1f, -1f, 0f, 1f, 0f); else -> floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f) }
        if (mirror) { m[4] += m[0]; m[5] += m[1]; m[0] = -m[0]; m[1] = -m[1] }
        return floatArrayOf(m[0], m[1], 0f, 0f, m[2], m[3], 0f, 0f, 0f, 0f, 1f, 0f, m[4], m[5], 0f, 1f)
    }
    fun move(m: FloatArray, x: Float, y: Float) = m[0] * x + m[4] * y + m[12] to m[1] * x + m[5] * y + m[13]

    /**
     * A very wide lens draws things near the edges wider than they are: 1.4 times at the sides of a 14 mm picture and 1.8 in its corners. This is
     * how to ease that to about what a 23 mm lens does (1.1 and 1.3), for [bend], or null for a lens that doesn't need it. Straight lines near
     * the edges curve a little in return. [mm] is the lens in 35 mm terms. [back] finds where a point of the eased picture came from.
     */
    fun ease(mm: Int, back: Boolean = true): FloatArray? {
        if (mm !in 1..19) return null
        val t = 21.63f / mm; val k = .75f; val eased = tan(k * atan(t)); return if (back) floatArrayOf(eased, 1 / k, t) else floatArrayOf(t, k, eased)
    }
    /** Moves a point, 0 to 1 from the top left of a picture [w] x [h], towards or away from the middle. The corners stay put. [Chip] does the same sum. */
    fun bend(e: FloatArray, x: Float, y: Float, w: Float, h: Float): Pair<Float, Float> {
        val r = hypot((x - .5f) * w, (y - .5f) * h) / (hypot(w, h) / 2); if (r < 1e-4f) return x to y
        val k = tan(e[1] * atan(r * e[0])) / e[2] / r; return .5f + (x - .5f) * k to .5f + (y - .5f) * k
    }

    /** Which way is right in a [WIDTH]-tall viewfinder when the phone is turned clockwise by [turn] degrees. */
    fun along(turn: Int) = when (turn) { 90 -> floatArrayOf(0f, -1f); 180 -> floatArrayOf(-1f, 0f); 270 -> floatArrayOf(0f, 1f); else -> floatArrayOf(1f, 0f) }
}
