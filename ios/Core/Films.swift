import Foundation

/**
 One film stock, or with `digital` an early digital camera or camcorder.

 `curves` is the published density-vs-exposure chart per layer (R, G, B, or one for black and white), fitted as fast, medium and
 slow crystals: density, speed, spread for each. Speed is in log10 exposure relative to a grey card. Sources: Kodak E-4050, E-7022,
 E-4046, H-1-5219t (VISION3 500T, the stock CineStill 800T is made from), F-4017 (T-MAX developer, 6 min) and Fujifilm's Velvia 50 bulletin.

 `rms` is granularity x1000 per layer through a 48um aperture. Published for Tri-X (17), Velvia (9) and 500T (7/8/20, raised here
 because 800T is effectively pushed); the others are scaled by eye from Kodak's Print Grain Index. `grainUm`, `edge`, `contrast`,
 `sat`, `balance` and `halation` are all tuned by eye.

 `frameUm` is the long edge of the film frame: a smaller one is enlarged more, grain and all. `width` is the long edge of the
 finished photo, and `soft` how far a sharp edge spreads, in 720ths of the picture's long edge, for small film and lenses.
 */
final class Film: Hashable {
    let name: String, like: String, best: String, avoid: String, tip: String
    let curves: [[Float]], rms: [Float], grainUm: Float, edge: Float
    let contrast: [Float], sat: Float, balance: [Float], halation: [Float]
    let bw: [Float]?, reversal: Bool, digital: Digital?
    let frameUm: Float, width: Int, soft: Float
    init(_ name: String, _ like: String, _ best: String, _ avoid: String, _ tip: String, _ curves: [[Float]], rms: [Float], grainUm: Float, edge: Float,
         contrast: [Float], sat: Float, balance: [Float], halation: [Float], bw: [Float]? = nil, reversal: Bool = false, digital: Digital? = nil,
         frameUm: Float = 36000, width: Int = Int(Int32.max), soft: Float = 0) {
        self.name = name; self.like = like; self.best = best; self.avoid = avoid; self.tip = tip
        self.curves = curves; self.rms = rms; self.grainUm = grainUm; self.edge = edge
        self.contrast = contrast; self.sat = sat; self.balance = balance; self.halation = halation
        self.bw = bw; self.reversal = reversal; self.digital = digital
        self.frameUm = frameUm; self.width = width; self.soft = soft
    }
    /// Brightest highlight worth keeping, relative to a white of 1. Slide film and old sensors have far less room.
    var headroom: Float { reversal || digital != nil ? 2.2 : 5 }

    static func == (a: Film, b: Film) -> Bool { a === b }
    func hash(into hasher: inout Hasher) { hasher.combine(ObjectIdentifier(self)) }
}

/// What makes a `Film` an old digital camera instead. `mix` takes linear Rec.2020 to the camera's own RGB, `clip` is the light its
/// sensor filled up at (grey is .18), which `Film.curves` turn into white. Camcorders add the marks of a `tape`.
final class Digital {
    let mix: [Float], clip: Float, tape: Tape?
    init(_ mix: [Float], clip: Float, _ tape: Tape? = nil) { self.mix = mix; self.clip = clip; self.tape = tape }
}

/**
 What recording on tape does to a picture. Lengths are in 720ths of its long edge, and run along each line: how far a sharp edge
 spreads in brightness (`soft`) and in colour (`smear`), and how `late` the colour arrives. `ring` is the bright and dark outline the
 camcorder adds to edges, as a share of their height. `noise` and `speckle` are streaks in brightness and colour, in levels out of
 255. `sway` is how far lines wander sideways.
 */
final class Tape {
    let soft: Float, smear: Float, late: Float, ring: Float, noise: Float, speckle: Float, sway: Float
    init(soft: Float, smear: Float, late: Float, ring: Float, noise: Float, speckle: Float, sway: Float) {
        self.soft = soft; self.smear = smear; self.late = late; self.ring = ring; self.noise = noise; self.speckle = speckle; self.sway = sway
    }
}

/// `tone` is the finished picture's brightness by exposure, in the same form as a film curve. It and `Digital.mix` were fitted to
/// public-domain RAW files from raw.pixls.us and the pictures those cameras made from them. `noise` is the grain at mid-grey as a
/// share of the light. Noise, sharpening (`edge`) and glow follow measurements of the same files, set by eye.
private func digicam(_ name: String, _ like: String, _ best: String, _ avoid: String, _ tip: String, tone: [Float], _ digital: Digital, width: Int, edge: Float, noise: Float) -> Film {
    Film(name, like, best, avoid, tip, [tone, tone, tone], rms: [noise, noise * 0.8, noise * 1.3], grainUm: 36000 / Float(width), edge: edge,
         contrast: [1, 1, 1], sat: 0, balance: [1, 1, 1], halation: [0.02, 0.006, 0.035], digital: digital, width: width)
}

/// `tone` is a camcorder's standard brightness curve, with its highlights and blacks set by eye. The noise is all in the tape.
private func camcorder(_ name: String, _ like: String, _ best: String, _ avoid: String, _ tip: String, tone: [Float], balance: [Float], _ digital: Digital) -> Film {
    Film(name, like, best, avoid, tip, [tone, tone, tone], rms: [0, 0, 0], grainUm: 25, edge: 0,
         contrast: [1, 1, 1], sat: 0, balance: balance, halation: [0.03, 0.02, 0.04], digital: digital, width: 1440, soft: 1)
}

let PORTRAIT = Film("Portrait 400", "Kodak Portra 400",
    "People, skin, weddings, travel, mixed light", "Scenes that need punchy colour", "+0.3 to +1 for airy, soft skin",
    [
        [0.316, -0.855, 0.187, 0.595, 0.041, 0.358, 1.265, 1.535, 0.552],
        [0.363, -0.848, 0.194, 0.614, 0.040, 0.352, 1.171, 1.505, 0.539],
        [0.409, -0.984, 0.192, 0.727, -0.061, 0.358, 1.448, 1.472, 0.555]],
    rms: [7, 8, 16], grainUm: 6.5, edge: 0.16,
    contrast: [1.42, 1.40, 1.33], sat: 0.16, balance: [1.05, 1, 0.94], halation: [0.020, 0.004, 0])
let GOLDEN = Film("Golden 200", "Kodak Gold 200",
    "Sunny days, golden hour, family, holidays", "Cool or moody scenes", "+0.3 for a warm, nostalgic look",
    [
        [0.274, -0.878, 0.196, 0.349, -0.208, 0.292, 1.031, 0.835, 0.501],
        [0.224, -0.996, 0.176, 0.416, -0.338, 0.281, 1.076, 0.781, 0.504],
        [0.228, -0.946, 0.132, 0.361, -0.351, 0.202, 1.280, 0.765, 0.516]],
    rms: [8, 9, 18], grainUm: 7, edge: 0.16,
    contrast: [1.50, 1.46, 1.43], sat: 0.28, balance: [1.13, 1.02, 0.84], halation: [0.030, 0.006, 0])
let VIVID = Film("Vivid 100", "Kodak Ektar 100",
    "Landscapes, cars, buildings, food, products", "Close-up faces: skin can go red", "0, keep it accurate",
    [
        [0.211, -0.943, 0.162, 0.573, -0.213, 0.306, 1.122, 1.131, 0.550],
        [0.397, -0.817, 0.205, 0.672, 0.089, 0.350, 0.972, 1.491, 0.521],
        [0.559, -0.867, 0.243, 0.977, 0.250, 0.417, 1.466, 2.058, 0.562]],
    rms: [5, 6, 11], grainUm: 4.5, edge: 0.26,
    contrast: [1.50, 1.48, 1.50], sat: 0.42, balance: [1.03, 1, 1], halation: [0.015, 0.003, 0])
let NIGHT = Film("Night 800T", "CineStill 800T",
    "Night streets, neon, lamps, bars, concerts", "Midday sun, unless you want it cool", "0 to -0.5 to keep night dark",
    [
        [0.414, -0.997, 0.322, 0.492, 0.038, 0.426, 0.873, 1.351, 0.581],
        [0.484, -0.975, 0.314, 0.571, 0.037, 0.421, 1.064, 1.398, 0.592],
        [0.514, -0.929, 0.305, 0.516, 0.103, 0.414, 0.990, 1.359, 0.569]],
    rms: [9, 10, 24], grainUm: 8, edge: 0.12,
    contrast: [1.46, 1.42, 1.34], sat: 0.18, balance: [0.94, 1, 1.12], halation: [0.220, 0.045, 0.006])
let CHROME = Film("Chrome 50", "Fujifilm Velvia 50",
    "Sunrise, sunset, forests, flowers, water", "Portraits, harsh contrast", "-0.3 for deeper colour",
    [
        [1.106, -0.860, 0.141, 1.791, -0.352, 0.304, 0.321, 0.311, 0.194],
        [1.807, -0.999, 0.201, 1.246, -0.452, 0.244, 0.598, 0.231, 0.191],
        [2.050, -0.954, 0.210, 1.047, -0.301, 0.240, 0.455, 0.303, 0.179]],
    rms: [9, 9, 9], grainUm: 5, edge: 0.22,
    contrast: [1, 1, 1], sat: 0.55, balance: [1.05, 1, 1.03], halation: [0.010, 0.002, 0], reversal: true)
let STREET = Film("Street 400", "Kodak Tri-X 400",
    "Street, documentary, moody portraits, ugly mixed light", "Scenes where colour is the point", "0, or -0.5 for drama",
    [
        [0.367, -0.936, 0.239, 0.671, 0.024, 0.371, 1.020, 1.265, 0.510]],
    rms: [17], grainUm: 8, edge: 0.24,
    contrast: [1.5], sat: 0, balance: [1, 1, 1], halation: [0.03, 0.03, 0.03], bw: [0.3, 0.5, 0.2])

let CRISP = digicam("Crisp 2004", "Canon PowerShot G6",
    "Holidays, friends, everyday snaps", "Bright skies: highlights blow out fast", "-0.3 to keep the sky",
    tone: [0.616, -0.247, 0.348, 0.308, 0.272, 0.161, 0.111, 0.556, 0.030],
    Digital([1.493, -0.579, 0.086, -0.222, 1.097, 0.125, -0.083, -0.090, 1.173], clip: 1.33), width: 3072, edge: 0.55, noise: 0.035)
let PUNCHY = digicam("Punchy 2003", "Fujifilm FinePix S7000",
    "Parties, food, flowers, anything red", "Subtle light and soft skin", "0",
    tone: [0.037, -134.323, 0.264, 0.549, -0.218, 0.290, 0.475, 0.432, 0.200],
    Digital([1.911, -1.014, 0.102, -0.221, 1.069, 0.152, -0.140, -0.144, 1.284], clip: 1.36), width: 2848, edge: 0.65, noise: 0.045)
let SUNNY = digicam("Sunny 2005", "Kodak EasyShare P880",
    "Blue skies, gardens, beaches", "Night, unless you want the noise", "0, or +0.3 for a washed-out look",
    tone: [0.489, -0.417, 0.371, 0.438, 0.254, 0.191, 0.116, 0.526, 0.040],
    Digital([1.458, -0.373, -0.085, -0.436, 1.450, -0.014, -0.123, -0.092, 1.215], clip: 1.16), width: 3264, edge: 0.75, noise: 0.04)
let MELLOW = digicam("Mellow 2003", "Olympus E-1",
    "Quiet everyday moments, cafes, pets", "Big prints: photos are only 5 MP", "0",
    tone: [0.167, -0.828, 0.250, 0.450, -0.092, 0.234, 0.426, 0.421, 0.170],
    Digital([1.386, -0.510, 0.124, -0.222, 1.126, 0.096, -0.157, 0.009, 1.148], clip: 1.27), width: 2560, edge: 0.6, noise: 0.04)

// Softness, colour smear and noise follow measurements of public-domain (CC0) recordings, listed in the README, except for
// VHS, which follows its published limits. The slide curve in Reel 1974 is Velvia's, flattened by eye.
let REEL = Film("Reel 1974", "Super 8 film",
    "Gardens, children playing, seaside, sunny days", "Dark rooms, or anything that needs fine detail", "0, or +0.3 for a faded look",
    CHROME.curves,
    rms: [11, 11, 12], grainUm: 6, edge: 0.10,
    contrast: [0.80, 0.78, 0.72], sat: 0.20, balance: [1.10, 1, 0.88], halation: [0.05, 0.015, 0], reversal: true,
    frameUm: 5790, width: 2000, soft: 4)
let FUZZY = camcorder("Fuzzy 1988", "a VHS camcorder", "Birthdays, living rooms, parties, music videos", "Small text and faraway faces", "0",
    tone: [0.051, -2.771, 0.096, 0.307, -0.570, 0.349, 0.647, 0.294, 0.254], balance: [1.05, 1, 0.97],
    Digital([1.545, -0.490, -0.054, -0.070, 1.069, 0.001, 0.021, 0.008, 0.970], clip: 1.5, Tape(soft: 5.5, smear: 18, late: 4, ring: 0.45, noise: 3, speckle: 3.5, sway: 0.8)))
let FAMILY = camcorder("Family 1991", "a Video8 camcorder", "Holidays, school plays, days out, babies", "Scenes that need punchy colour", "0, or +0.3 for a hazy look",
    tone: [0.058, -3.949, 0.040, 0.672, -0.130, 0.447, 0.308, 0.411, 0.155], balance: [1.07, 1, 0.90],
    Digital([1.381, -0.334, -0.046, -0.047, 1.042, 0.005, 0.038, 0.055, 0.907], clip: 1.35, Tape(soft: 3.6, smear: 13, late: 1, ring: 0.34, noise: 1.5, speckle: 1.5, sway: 0.15)))
let TAPE = camcorder("Tape 2001", "a MiniDV camcorder", "Skating, street life, travel, nights out", "Bright skies: highlights blow out fast", "-0.3 to keep the sky",
    tone: [0.482, -0.439, 0.378, 0.348, 0.148, 0.153, 0.207, 0.453, 0.054], balance: [0.98, 1, 1.04],
    Digital([1.592, -0.529, -0.064, -0.097, 1.101, -0.004, 0.001, -0.046, 1.045], clip: 1.15, Tape(soft: 2.2, smear: 7, late: 0, ring: 0.26, noise: 1.4, speckle: 1, sway: 0)))

let FILMS = [PORTRAIT, GOLDEN, VIVID, NIGHT, CHROME, STREET]
let DIGICAMS = [CRISP, PUNCHY, SUNNY, MELLOW]
let CAMCORDERS = [REEL, FUZZY, FAMILY, TAPE]
/// No film at all, for finished pictures that already have their look.
let ORIGINAL = Film("Original", "", "", "", "", [], rms: [], grainUm: 0, edge: 0, contrast: [], sat: 0, balance: [], halation: [])
/// Everything the app can develop a photo or record a video as.
let LOOKS = FILMS + DIGICAMS + CAMCORDERS

let SHOTS: [(String, Film)] = [
    ("Portraits and people", PORTRAIT),
    ("Family, beach, sunny days", GOLDEN),
    ("Golden hour", GOLDEN),
    ("Sunrise, sunset, nature", CHROME),
    ("City, cars, food", VIVID),
    ("Night streets and neon", NIGHT),
    ("Bars, concerts, lamps", NIGHT),
    ("Indoors by a window", PORTRAIT),
    ("Street life, black and white", STREET),
    ("Mixed or ugly light", STREET),
    ("Early 2000s snapshots, friends", CRISP),
    ("Early 2000s parties, food", PUNCHY),
    ("Early 2000s blue skies, gardens", SUNNY),
    ("Early 2000s quiet days", MELLOW),
    ("Seventies home movies, gardens", REEL),
    ("Eighties birthdays, parties", FUZZY),
    ("Nineties holidays, family days", FAMILY),
    ("Early 2000s skating, travel, nights out", TAPE),
]

/// Whether a small viewfinder image is mostly strong greens and blues, as foliage, sky and water are.
func natural(pixels: [UInt32]) -> Bool {
    let n = pixels.reduce(0) { n, p in
        let r = Float(p >> 16 & 255), g = Float(p >> 8 & 255), b = Float(p & 255), top = max(g, b)
        return top > 40 && r < top * 0.8 && min(r, g, b) < top * 0.7 ? n + 1 : n
    }
    return Float(n) > Float(pixels.count) * 0.45
}

/// Films that suit the scene. ponytail: brightness, faces and colour only; add a scene classifier to spot food, neon or streets.
func suggest(ev: Float, faces: Int = 0, natural: Bool = false) -> [Film] {
    if faces > 0 { return ev < 5 ? [PORTRAIT, NIGHT, STREET] : [PORTRAIT, STREET] }
    if ev < 5 { return [NIGHT, STREET] }
    if ev < 10 { return [PORTRAIT, NIGHT, STREET] }
    return natural ? [CHROME, VIVID] : [VIVID, GOLDEN, CHROME, PORTRAIT]
}
