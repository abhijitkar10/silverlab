import Foundation

/// How one camera sees colour, as measured by its maker: matrices from XYZ to the camera's RGB (`colour1`, `colour2`) and from
/// balanced RGB back (`forward1`, `forward2`), under two lamps. `light1` is the Exif code of the first. `shot` is what the phone took for
/// grey in this one picture, if known: only a check on ours.
final class Eye: CustomStringConvertible {
    let light1: Int, forward1: [Float]?, forward2: [Float]?, colour1: [Float], colour2: [Float]?, shot: [Float]?
    private let lamps = Once<[(Float, Float)]>()
    init(light1: Int, forward1: [Float]?, forward2: [Float]?, colour1: [Float], colour2: [Float]?, shot: [Float]? = nil) {
        self.light1 = light1; self.forward1 = forward1; self.forward2 = forward2; self.colour1 = colour1; self.colour2 = colour2; self.shot = shot
    }
    /// From RGB balanced for `neutral`, which is what grey looks like to the camera, to linear Rec.2020.
    func matrix(neutral: [Float]) -> [Float] { RawFrame.colour(neutral: neutral, light1: light1, dayForward: forward1, warmForward: forward2, dayColour: colour1, warmColour: colour2) }

    /// What grey looks like under daylight and lamps from 10000 K to 2000 K, as logs of red and blue over green.
    var greys: [(Float, Float)] { lamps.get {
        let day = light1 == 17 ? colour2 ?? colour1 : colour1, warm = light1 == 17 ? colour1 : colour2 ?? colour1
        return (0..<39).map { k in
            let mired = White.mired(k), t = clamp((mired - 153.8) / 196.4, 0, 1), (x, y) = White.lamp(1e6 / Double(mired)), at = [x, y, 1 - x - y]
            let seen = (0..<3).map { r in (0..<3).reduce(0.0) { $0 + Double(day[r * 3 + $1] * (1 - t) + warm[r * 3 + $1] * t) * at[$1] } }
            return (Float(log(seen[0] / seen[1])), Float(log(seen[2] / seen[1])))
        }
    } }
    var description: String { [[Float(light1)], forward1, forward2, colour1, colour2].map { $0?.map { "\($0)" }.joined(separator: ",") ?? "" }.joined(separator: ";") }
    static func of(text: String) -> Eye {
        let p = text.components(separatedBy: ";").map { $0.isEmpty ? nil : $0.components(separatedBy: ",").map { Float($0)! } }
        return Eye(light1: Int(p[0]![0]), forward1: p[1], forward2: p[2], colour1: p[3]!, colour2: p[4])
    }
}

/// Our own white balance: finds the lamp or daylight that best explains the colours in a picture.
enum White {
    static func mired(_ k: Int) -> Float { 100 + 10 * Float(k) }
    /// Where light of a temperature sits in the xy chart: a glowing lamp up to 3500 K, daylight from 5000 K, and a blend between.
    static func lamp(_ kelvin: Double) -> (Double, Double) {
        func cubic(_ v: Double, _ a: Double, _ b: Double, _ c: Double, _ d: Double) -> Double { a * v * v * v + b * v * v + c * v + d }
        let lx = cubic(1e3 / kelvin, -0.2661239, -0.2343589, 0.8776956, 0.179910)
        let ly = kelvin < 2222 ? cubic(lx, -1.1063814, -1.34811020, 2.18555832, -0.20219683) : cubic(lx, -0.9549476, -1.37418593, 2.09137015, -0.16748867)
        let d = 1e3 / max(kelvin, 4000), dx = kelvin <= 7000 ? cubic(d, -4.6070, 2.9678, 0.09911, 0.244063) : cubic(d, -2.0064, 1.9018, 0.24748, 0.237040)
        let dy = -3 * dx * dx + 2.87 * dx - 0.275, f = min(1, max(0, (kelvin - 3500) / 1500))
        return (lx * (1 - f) + dx * f, ly * (1 - f) + dy * f)
    }

    /**
     What grey looks like in `grid`, a small picture in the camera's own RGB, where 1 is full. Every patch votes for the lights that
     would make it grey. Bright scenes lean towards daylight and dark ones towards lamps, which decides it when nothing in view is
     grey, so a red wall stays red. `ev` is the scene's brightness.
     */
    static func estimate(grid: [Float], ev: Float, eye: Eye) -> [Float] {
        var votes: [(r: Float, b: Float, w: Float)] = [], all: Float = 1e-6
        for i in 0..<grid.count / 3 { let x = grid[i * 3], g = grid[i * 3 + 1], z = grid[i * 3 + 2]
            if max(x, max(g, z)) < 0.9 && g > 0.004 && min(x, z) > 0 { votes.append((log(x / g), log(z / g), g.squareRoot())); all += g.squareRoot() } }
        func near(_ v: (r: Float, b: Float, w: Float), _ at: (Float, Float), _ s: Float) -> Float { let x = v.r - at.0, z = v.b - at.1; return v.w * exp(-(x * x + z * z) / (2 * s * s)) }
        let d = clamp((ev - 6) / 5, 0, 1), usual = 300 - 115 * d, spread = 75 - 45 * d, greys = eye.greys
        let score = greys.indices.map { k in
            var v: Float = 0; for i in votes { v += near(i, greys[k], 0.08) }
            let off = (mired(k) - usual) / spread; return (v / all + 0.02) * exp(-(off * off) / 2)
        }
        let total = score.reduce(0, +)
        var at: (Float, Float) = (0, 0); for k in score.indices { at.0 += score[k] * greys[k].0; at.1 += score[k] * greys[k].1 }
        at.0 /= total; at.1 /= total
        // Then lean towards the greyest patches, as real lamps are often a little green or pink.
        var sr: Float = 0, sb: Float = 0, sw = 0.05 * all
        for i in votes { let k = near(i, at, 0.1); sr += k * (i.r - at.0); sb += k * (i.b - at.1); sw += k }
        let ours = [exp(at.0 + sr / sw), 1, exp(at.1 + sb / sw)]; guard let shot = eye.shot else { return ours }
        // Some phones describe their own colours wrongly, and then ours is far off: usually under 0.33 from the phone's, but over 0.5 on those.
        return hypot(log(ours[0] * shot[1] / shot[0]), log(ours[2] * shot[1] / shot[2])) > 0.45 ? shot.map { $0 / shot[1] } : ours
    }
}

/// Our own exposure: how much light the sensor should gather, as seconds times ISO.
enum Exposure {
    /// How much to change the exposure by, from a small picture in the camera's RGB. Keeps bright areas unless that would cost two
    /// stops. `weight` favours a tapped spot.
    static func change(grid: [Float], weight: (Int) -> Float = { _ in 1 }) -> Float {
        let n = grid.count / 3; var sum: Float = 0, all: Float = 0, tops: [Float] = []
        for i in 0..<n { let w = weight(i); sum += w * grid[i * 3 + 1]; all += w; tops.append(max(grid[i * 3], max(grid[i * 3 + 1], grid[i * 3 + 2]))) }
        tops.sort(); let want = 0.12 / max(sum / all, 1e-4), top = tops[Int(Float(n) * 0.98)]
        return clamp(min(want, max(top > 0.95 ? 0.5 : 0.9 / top, want / 4)), 1 / 16, 16)
    }

    /// Seconds between flickers of a mains lamp, for a time zone. ponytail: by region, for phones that don't detect it; some countries there differ.
    static func mains(zone: String) -> Double { zone.hasPrefix("America/") || ["Asia/Seoul", "Asia/Taipei", "Asia/Manila", "Asia/Riyadh", "Pacific/Honolulu"].contains(zone) ? 1 / 120 : 0.01 }

    /// Shutter seconds and ISO that gather `light`. Starts from the `usual` shutter time, goes up to `longest` in the dark, and stays
    /// on whole flickers of a lamp, `beat` seconds each, so pictures don't band or pulse.
    static func shutter(light: Double, usual: Double, longest: Double, beat: Double, times: ClosedRange<Double>, isos: ClosedRange<Int>) -> (Double, Int) {
        func even(_ t: Double) -> Double { t < beat ? t : (t / beat + 1e-6).rounded(.down) * beat }
        var t = even(usual)
        if light / t > 1600 { t = even(max(t, min(longest, light / 1600))) }
        if light / t < Double(isos.lowerBound) { t = even(light / Double(isos.lowerBound)) }
        t = min(max(t, times.lowerBound), times.upperBound)
        return (t, Int(min(max((light / t).rounded(), Double(isos.lowerBound)), Double(isos.upperBound))))
    }
}
