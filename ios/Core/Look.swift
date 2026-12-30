import Foundation

/// `Engine` for moving pictures, worked out on the graphics chip: the numbers its shader needs. Glow, edges and grain follow the same
/// rules as the photo, but are worked out from fewer points to keep up with the camera.
enum Look {
    static let WIDTH = 1440, TILE = 512

    /// Everything about a look that stays the same from frame to frame, by the names in the shader, and its patch of grain: `TILE` x `TILE`, R G B A.
    final class Recipe {
        let film: Film, numbers: [String: [Float]], grain: [UInt8]
        init(film: Film, numbers: [String: [Float]], grain: [UInt8]) { self.film = film; self.numbers = numbers; self.grain = grain }
    }
    private static let lock = NSLock()
    nonisolated(unsafe) private static var recipes: [Film: Recipe] = [:]
    /// Takes a moment the first time for each film.
    static func recipe(film: Film) -> Recipe { lock.withLock {
        if let r = recipes[film] { return r }
        let tiles = Engine.speckles(film: film, width: WIDTH), bits = tiles.map { $0.reduce(0) { max($0, abs($1)) } }.max()! * 2
        var grain = [UInt8](repeating: 255, count: TILE * TILE * 4)
        for c in 0..<3 { for i in 0..<TILE * TILE { grain[i * 4 + c] = UInt8(clamp(tiles[c][i] / bits * 255 + 127.5 + 0.5, 0, 255)) } }
        let r = Recipe(film: film, numbers: numbers(film).merging(["bits": [bits]]) { $1 }, grain: grain); recipes[film] = r; return r
    } }

    private static func numbers(_ film: Film) -> [String: [Float]] {
        let s = Engine.stock(film: film), tape = film.digital?.tape, s720 = Float(WIDTH) / 720          // the camera's own picture is already as soft as a camcorder's lens
        func each(_ f: (Int) -> Float) -> [Float] { (0..<3).map { f(min($0, s.layers - 1)) } }
        var n: [String: [Float]] = [
            "sat": [film.sat], "mono": [film.bw != nil ? 1 : 0], "slide": [film.reversal ? 1 : 0], "edge": [film.edge],
            "clip": [film.digital?.clip ?? 0], "um": [film.frameUm / Float(WIDTH)],
            "soft": [tape != nil ? 0 : film.soft * s720 * 0.8], "tape": [(tape?.soft ?? 0) * s720 / 1.106], "smear": [(tape?.smear ?? 0) * s720 / 1.106],
            "late": [(tape?.late ?? 0) * s720], "ring": [tape?.ring ?? 0], "sway": [(tape?.sway ?? 0) * s720],
            "balance": film.balance, "bw": film.bw ?? [0, 0, 0], "hal": film.halation, "rough": each { s.rough[$0] },
            "contrast": each { film.contrast[$0] }, "grey": each { s.grey[$0] }, "slope": each { s.slope[$0] },
        ]
        for j in 0..<3 {
            n["m\(j)"] = (0..<3).map { film.digital?.mix[j * 3 + $0] ?? 0 }
            n["d\(j)"] = each { film.curves[$0][j * 3] }; n["s\(j)"] = each { film.curves[$0][j * 3 + 1] - s.anchor[$0] }; n["w\(j)"] = each { film.curves[$0][j * 3 + 2] }
        }
        return n
    }

    /// What changes from one frame to the next: the grain, the waver of tape, and small film's wobble and flicker in the gate.
    static func moment(film: Film, seconds: Float) -> [String: [Float]] {
        func start() -> [Float] { (0..<2).map { _ in Float(Int.random(in: 0..<TILE)) } }
        func shaky(_ by: Float) -> Float { film.frameUm < 10000 ? (-2 * log(Float.random(in: Float.leastNormalMagnitude...1))).squareRoot() * cos(2 * .pi * Float.random(in: 0..<1)) * by : 0 }
        return ["at0": start(), "at1": start(), "at2": start(), "phase": [seconds.truncatingRemainder(dividingBy: 100) * 2.5], "shake": [shaky(1.2), shaky(1.2), 1 + shaky(0.012)]]
    }
    /// Where a place in a picture comes from on the sensor, both measured 0 to 1 from the top left, as an OpenGL matrix. `rotation` is how far
    /// the sensor's picture must turn clockwise to be upright, and `mirror` flips it afterwards, as a selfie viewfinder does.
    static func place(rotation: Int, mirror: Bool = false) -> [Float] {
        var m: [Float] = switch rotation { case 90: [0, -1, 1, 0, 0, 1]; case 180: [-1, 0, 0, -1, 1, 1]; case 270: [0, 1, -1, 0, 1, 0]; default: [1, 0, 0, 1, 0, 0] }
        if mirror { m[4] += m[0]; m[5] += m[1]; m[0] = -m[0]; m[1] = -m[1] }
        return [m[0], m[1], 0, 0, m[2], m[3], 0, 0, 0, 0, 1, 0, m[4], m[5], 0, 1]
    }
    static func move(m: [Float], x: Float, y: Float) -> (Float, Float) { (m[0] * x + m[4] * y + m[12], m[1] * x + m[5] * y + m[13]) }

    /// A very wide lens draws things near the edges wider than they are: 1.4 times at the sides of a 14 mm picture and 1.8 in its corners. This is
    /// how to ease that to about what a 23 mm lens does (1.1 and 1.3), for `bend`, or nil for a lens that doesn't need it. Straight lines near
    /// the edges curve a little in return. `mm` is the lens in 35 mm terms. `back` finds where a point of the eased picture came from.
    static func ease(mm: Int, back: Bool = true) -> [Float]? {
        guard 1...19 ~= mm else { return nil }
        let t = 21.63 / Float(mm), k: Float = 0.75, eased = tan(k * atan(t)); return back ? [eased, 1 / k, t] : [t, k, eased]
    }
    /// Moves a point, 0 to 1 from the top left of a picture `w` x `h`, towards or away from the middle. The corners stay put. The shader does the same sum.
    static func bend(e: [Float], x: Float, y: Float, w: Float, h: Float) -> (Float, Float) {
        let r = hypot((x - 0.5) * w, (y - 0.5) * h) / (hypot(w, h) / 2); if r < 1e-4 { return (x, y) }
        let k = tan(e[1] * atan(r * e[0])) / e[2] / r; return (0.5 + (x - 0.5) * k, 0.5 + (y - 0.5) * k)
    }

    /// Which way is right in a `WIDTH`-tall viewfinder when the phone is turned clockwise by `turn` degrees.
    static func along(turn: Int) -> [Float] { switch turn { case 90: [0, -1]; case 180: [-1, 0]; case 270: [0, 1]; default: [1, 0] } }
}
