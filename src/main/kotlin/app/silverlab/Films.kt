package app.silverlab

/**
 * One film stock, or with [digital] an early digital camera or camcorder.
 *
 * [curves] is the published density-vs-exposure chart per layer (R, G, B, or one for black and white),
 * fitted as fast, medium and slow crystals: density, speed, spread for each. Speed is in log10 exposure
 * relative to a grey card. Sources: Kodak E-4050, E-7022, E-4046, H-1-5219t (VISION3 500T, the stock
 * CineStill 800T is made from), F-4017 (T-MAX developer, 6 min) and Fujifilm's Velvia 50 bulletin.
 *
 * [rms] is granularity x1000 per layer through a 48um aperture. Published for Tri-X (17), Velvia (9) and
 * 500T (7/8/20, raised here because 800T is effectively pushed); the others are scaled by eye from Kodak's
 * Print Grain Index. [grainUm], [edge], [contrast], [sat], [balance] and [halation] are all tuned by eye.
 *
 * [frameUm] is the long edge of the film frame: a smaller one is enlarged more, grain and all. [width] is the long edge of
 * the finished photo, and [soft] how far a sharp edge spreads, in 720ths of the picture's long edge, for small film and lenses.
 */
class Film(
    val name: String, val like: String, val best: String, val avoid: String, val tip: String,
    val curves: Array<FloatArray>, val rms: FloatArray, val grainUm: Float, val edge: Float,
    val contrast: FloatArray, val sat: Float, val balance: FloatArray, val halation: FloatArray,
    val bw: FloatArray? = null, val reversal: Boolean = false, val digital: Digital? = null,
    val frameUm: Float = 36000f, val width: Int = Int.MAX_VALUE, val soft: Float = 0f,
) {
    /** Brightest highlight worth keeping, relative to a white of 1. Slide film and old sensors have far less room. */
    val headroom get() = if (reversal || digital != null) 2.2f else 5f
}

/**
 * What makes a [Film] an old digital camera instead. [mix] takes linear Rec.2020 to the camera's own RGB, [clip] is the
 * light its sensor filled up at (grey is .18), which [Film.curves] turn into white. Camcorders add the marks of a [tape].
 */
class Digital(val mix: FloatArray, val clip: Float, val tape: Tape? = null)

/**
 * What recording on tape does to a picture. Lengths are in 720ths of its long edge, and run along each line: how far a sharp
 * edge spreads in brightness ([soft]) and in colour ([smear]), and how [late] the colour arrives. [ring] is the bright and
 * dark outline the camcorder adds to edges, as a share of their height. [noise] and [speckle] are streaks in brightness and
 * colour, in levels out of 255. [sway] is how far lines wander sideways.
 */
class Tape(val soft: Float, val smear: Float, val late: Float, val ring: Float, val noise: Float, val speckle: Float, val sway: Float)

private fun f(vararg v: Float) = v

/**
 * [tone] is the finished picture's brightness by exposure, in the same form as a film curve. It and [Digital.mix] were
 * fitted to public-domain RAW files from raw.pixls.us and the pictures those cameras made from them. [noise] is the grain at mid-grey
 * as a share of the light. Noise, sharpening ([edge]) and glow follow measurements of the same files, set by eye.
 */
private fun digicam(name: String, like: String, best: String, avoid: String, tip: String, tone: FloatArray, digital: Digital, width: Int, edge: Float, noise: Float) =
    Film(name, like, best, avoid, tip, Array(3) { tone }, rms = f(noise, noise * .8f, noise * 1.3f), grainUm = 36000f / width, edge = edge,
        contrast = f(1f, 1f, 1f), sat = 0f, balance = f(1f, 1f, 1f), halation = f(.02f, .006f, .035f), digital = digital, width = width)

/** [tone] is a camcorder's standard brightness curve, with its highlights and blacks set by eye. The noise is all in the tape. */
private fun camcorder(name: String, like: String, best: String, avoid: String, tip: String, tone: FloatArray, balance: FloatArray, digital: Digital) =
    Film(name, like, best, avoid, tip, Array(3) { tone }, rms = f(0f, 0f, 0f), grainUm = 25f, edge = 0f,
        contrast = f(1f, 1f, 1f), sat = 0f, balance = balance, halation = f(.03f, .02f, .04f), digital = digital, width = 1440, soft = 1f)

val PORTRAIT = Film("Portrait 400", "Kodak Portra 400",
    "People, skin, weddings, travel, mixed light", "Scenes that need punchy colour", "+0.3 to +1 for airy, soft skin",
    arrayOf(
        f(0.316f, -0.855f, 0.187f, 0.595f, 0.041f, 0.358f, 1.265f, 1.535f, 0.552f),
        f(0.363f, -0.848f, 0.194f, 0.614f, 0.040f, 0.352f, 1.171f, 1.505f, 0.539f),
        f(0.409f, -0.984f, 0.192f, 0.727f, -0.061f, 0.358f, 1.448f, 1.472f, 0.555f)),
    rms = f(7f, 8f, 16f), grainUm = 6.5f, edge = .16f,
    contrast = f(1.42f, 1.40f, 1.33f), sat = .16f, balance = f(1.05f, 1f, .94f), halation = f(.020f, .004f, 0f))
val GOLDEN = Film("Golden 200", "Kodak Gold 200",
    "Sunny days, golden hour, family, holidays", "Cool or moody scenes", "+0.3 for a warm, nostalgic look",
    arrayOf(
        f(0.274f, -0.878f, 0.196f, 0.349f, -0.208f, 0.292f, 1.031f, 0.835f, 0.501f),
        f(0.224f, -0.996f, 0.176f, 0.416f, -0.338f, 0.281f, 1.076f, 0.781f, 0.504f),
        f(0.228f, -0.946f, 0.132f, 0.361f, -0.351f, 0.202f, 1.280f, 0.765f, 0.516f)),
    rms = f(8f, 9f, 18f), grainUm = 7f, edge = .16f,
    contrast = f(1.50f, 1.46f, 1.43f), sat = .28f, balance = f(1.13f, 1.02f, .84f), halation = f(.030f, .006f, 0f))
val VIVID = Film("Vivid 100", "Kodak Ektar 100",
    "Landscapes, cars, buildings, food, products", "Close-up faces: skin can go red", "0, keep it accurate",
    arrayOf(
        f(0.211f, -0.943f, 0.162f, 0.573f, -0.213f, 0.306f, 1.122f, 1.131f, 0.550f),
        f(0.397f, -0.817f, 0.205f, 0.672f, 0.089f, 0.350f, 0.972f, 1.491f, 0.521f),
        f(0.559f, -0.867f, 0.243f, 0.977f, 0.250f, 0.417f, 1.466f, 2.058f, 0.562f)),
    rms = f(5f, 6f, 11f), grainUm = 4.5f, edge = .26f,
    contrast = f(1.50f, 1.48f, 1.50f), sat = .42f, balance = f(1.03f, 1f, 1f), halation = f(.015f, .003f, 0f))
val NIGHT = Film("Night 800T", "CineStill 800T",
    "Night streets, neon, lamps, bars, concerts", "Midday sun, unless you want it cool", "0 to -0.5 to keep night dark",
    arrayOf(
        f(0.414f, -0.997f, 0.322f, 0.492f, 0.038f, 0.426f, 0.873f, 1.351f, 0.581f),
        f(0.484f, -0.975f, 0.314f, 0.571f, 0.037f, 0.421f, 1.064f, 1.398f, 0.592f),
        f(0.514f, -0.929f, 0.305f, 0.516f, 0.103f, 0.414f, 0.990f, 1.359f, 0.569f)),
    rms = f(9f, 10f, 24f), grainUm = 8f, edge = .12f,
    contrast = f(1.46f, 1.42f, 1.34f), sat = .18f, balance = f(.94f, 1f, 1.12f), halation = f(.220f, .045f, .006f))
val CHROME = Film("Chrome 50", "Fujifilm Velvia 50",
    "Sunrise, sunset, forests, flowers, water", "Portraits, harsh contrast", "-0.3 for deeper colour",
    arrayOf(
        f(1.106f, -0.860f, 0.141f, 1.791f, -0.352f, 0.304f, 0.321f, 0.311f, 0.194f),
        f(1.807f, -0.999f, 0.201f, 1.246f, -0.452f, 0.244f, 0.598f, 0.231f, 0.191f),
        f(2.050f, -0.954f, 0.210f, 1.047f, -0.301f, 0.240f, 0.455f, 0.303f, 0.179f)),
    rms = f(9f, 9f, 9f), grainUm = 5f, edge = .22f,
    contrast = f(1f, 1f, 1f), sat = .55f, balance = f(1.05f, 1f, 1.03f), halation = f(.010f, .002f, 0f), reversal = true)
val STREET = Film("Street 400", "Kodak Tri-X 400",
    "Street, documentary, moody portraits, ugly mixed light", "Scenes where colour is the point", "0, or -0.5 for drama",
    arrayOf(
        f(0.367f, -0.936f, 0.239f, 0.671f, 0.024f, 0.371f, 1.020f, 1.265f, 0.510f)),
    rms = f(17f), grainUm = 8f, edge = .24f,
    contrast = f(1.5f), sat = 0f, balance = f(1f, 1f, 1f), halation = f(.03f, .03f, .03f), bw = f(.3f, .5f, .2f))

val CRISP = digicam("Crisp 2004", "Canon PowerShot G6",
    "Holidays, friends, everyday snaps", "Bright skies: highlights blow out fast", "-0.3 to keep the sky",
    tone = f(0.616f, -0.247f, 0.348f, 0.308f, 0.272f, 0.161f, 0.111f, 0.556f, 0.030f),
    Digital(f(1.493f, -0.579f, 0.086f, -0.222f, 1.097f, 0.125f, -0.083f, -0.090f, 1.173f), clip = 1.33f), width = 3072, edge = 0.55f, noise = 0.035f)
val PUNCHY = digicam("Punchy 2003", "Fujifilm FinePix S7000",
    "Parties, food, flowers, anything red", "Subtle light and soft skin", "0",
    tone = f(0.037f, -134.323f, 0.264f, 0.549f, -0.218f, 0.290f, 0.475f, 0.432f, 0.200f),
    Digital(f(1.911f, -1.014f, 0.102f, -0.221f, 1.069f, 0.152f, -0.140f, -0.144f, 1.284f), clip = 1.36f), width = 2848, edge = 0.65f, noise = 0.045f)
val SUNNY = digicam("Sunny 2005", "Kodak EasyShare P880",
    "Blue skies, gardens, beaches", "Night, unless you want the noise", "0, or +0.3 for a washed-out look",
    tone = f(0.489f, -0.417f, 0.371f, 0.438f, 0.254f, 0.191f, 0.116f, 0.526f, 0.040f),
    Digital(f(1.458f, -0.373f, -0.085f, -0.436f, 1.450f, -0.014f, -0.123f, -0.092f, 1.215f), clip = 1.16f), width = 3264, edge = 0.75f, noise = 0.04f)
val MELLOW = digicam("Mellow 2003", "Olympus E-1",
    "Quiet everyday moments, cafes, pets", "Big prints: photos are only 5 MP", "0",
    tone = f(0.167f, -0.828f, 0.250f, 0.450f, -0.092f, 0.234f, 0.426f, 0.421f, 0.170f),
    Digital(f(1.386f, -0.510f, 0.124f, -0.222f, 1.126f, 0.096f, -0.157f, 0.009f, 1.148f), clip = 1.27f), width = 2560, edge = 0.6f, noise = 0.04f)

// Softness, colour smear and noise follow measurements of public-domain (CC0) recordings, listed in the README, except for
// VHS, which follows its published limits. The slide curve in Reel 1974 is Velvia's, flattened by eye.
val REEL = Film("Reel 1974", "Super 8 film",
    "Gardens, children playing, seaside, sunny days", "Dark rooms, or anything that needs fine detail", "0, or +0.3 for a faded look",
    CHROME.curves,
    rms = f(11f, 11f, 12f), grainUm = 6f, edge = .10f,
    contrast = f(.80f, .78f, .72f), sat = .20f, balance = f(1.10f, 1f, .88f), halation = f(.05f, .015f, 0f), reversal = true,
    frameUm = 5790f, width = 2000, soft = 4f)
val FUZZY = camcorder("Fuzzy 1988", "a VHS camcorder", "Birthdays, living rooms, parties, music videos", "Small text and faraway faces", "0",
    tone = f(0.051f, -2.771f, 0.096f, 0.307f, -0.570f, 0.349f, 0.647f, 0.294f, 0.254f), balance = f(1.05f, 1f, .97f),
    Digital(f(1.545f, -0.490f, -0.054f, -0.070f, 1.069f, 0.001f, 0.021f, 0.008f, 0.970f), clip = 1.5f, Tape(soft = 5.5f, smear = 18f, late = 4f, ring = .45f, noise = 3f, speckle = 3.5f, sway = .8f)))
val FAMILY = camcorder("Family 1991", "a Video8 camcorder", "Holidays, school plays, days out, babies", "Scenes that need punchy colour", "0, or +0.3 for a hazy look",
    tone = f(0.058f, -3.949f, 0.040f, 0.672f, -0.130f, 0.447f, 0.308f, 0.411f, 0.155f), balance = f(1.07f, 1f, .90f),
    Digital(f(1.381f, -0.334f, -0.046f, -0.047f, 1.042f, 0.005f, 0.038f, 0.055f, 0.907f), clip = 1.35f, Tape(soft = 3.6f, smear = 13f, late = 1f, ring = .34f, noise = 1.5f, speckle = 1.5f, sway = .15f)))
val TAPE = camcorder("Tape 2001", "a MiniDV camcorder", "Skating, street life, travel, nights out", "Bright skies: highlights blow out fast", "-0.3 to keep the sky",
    tone = f(0.482f, -0.439f, 0.378f, 0.348f, 0.148f, 0.153f, 0.207f, 0.453f, 0.054f), balance = f(.98f, 1f, 1.04f),
    Digital(f(1.592f, -0.529f, -0.064f, -0.097f, 1.101f, -0.004f, 0.001f, -0.046f, 1.045f), clip = 1.15f, Tape(soft = 2.2f, smear = 7f, late = 0f, ring = .26f, noise = 1.4f, speckle = 1f, sway = 0f)))

val FILMS = listOf(PORTRAIT, GOLDEN, VIVID, NIGHT, CHROME, STREET)
val DIGICAMS = listOf(CRISP, PUNCHY, SUNNY, MELLOW)
val CAMCORDERS = listOf(REEL, FUZZY, FAMILY, TAPE)
/** No film at all, for finished pictures that already have their look. */
val ORIGINAL = Film("Original", "", "", "", "", emptyArray(), f(), 0f, 0f, f(), 0f, f(), f())
/** Everything the app can develop a photo or record a video as. */
val LOOKS = FILMS + DIGICAMS + CAMCORDERS

val SHOTS = listOf(
    "Portraits and people" to PORTRAIT,
    "Family, beach, sunny days" to GOLDEN,
    "Golden hour" to GOLDEN,
    "Sunrise, sunset, nature" to CHROME,
    "City, cars, food" to VIVID,
    "Night streets and neon" to NIGHT,
    "Bars, concerts, lamps" to NIGHT,
    "Indoors by a window" to PORTRAIT,
    "Street life, black and white" to STREET,
    "Mixed or ugly light" to STREET,
    "Early 2000s snapshots, friends" to CRISP,
    "Early 2000s parties, food" to PUNCHY,
    "Early 2000s blue skies, gardens" to SUNNY,
    "Early 2000s quiet days" to MELLOW,
    "Seventies home movies, gardens" to REEL,
    "Eighties birthdays, parties" to FUZZY,
    "Nineties holidays, family days" to FAMILY,
    "Early 2000s skating, travel, nights out" to TAPE,
)

/** Whether a small viewfinder image is mostly strong greens and blues, as foliage, sky and water are. */
fun natural(pixels: IntArray) = pixels.count { val r = it shr 16 and 255; val g = it shr 8 and 255; val b = it and 255; val top = maxOf(g, b)
    top > 40 && r < top * .8f && minOf(r, g, b) < top * .7f } > pixels.size * .45f

/** Films that suit the scene. ponytail: brightness, faces and colour only; add a scene classifier to spot food, neon or streets. */
fun suggest(ev: Float, faces: Int = 0, natural: Boolean = false) = when {
    faces > 0 && ev < 5 -> listOf(PORTRAIT, NIGHT, STREET)
    faces > 0 -> listOf(PORTRAIT, STREET)
    ev < 5 -> listOf(NIGHT, STREET)
    ev < 10 -> listOf(PORTRAIT, NIGHT, STREET)
    natural -> listOf(CHROME, VIVID)
    else -> listOf(VIVID, GOLDEN, CHROME, PORTRAIT)
}
