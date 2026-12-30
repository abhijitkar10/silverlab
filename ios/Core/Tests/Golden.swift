import Foundation
@testable import SilverCore

/// What the Kotlin engine made of the same invented scenes, written by src/test/kotlin/app/silverlab/GoldenTest.kt. The two files must stay in step.
struct Golden {
    private enum Entry { case colours([UInt8]), numbers([Float]), sensor([UInt16]), text(String) }
    private var entries: [String: (Entry, count: Int, every: Int)] = [:]
    private var tally: [(group: String, largest: Double, sum: Double, n: Int)] = []

    init(_ file: Data) {
        var at = 0
        func int(_ bytes: Int) -> Int { defer { at += bytes }; return (0..<bytes).reduce(0) { $0 << 8 | Int(file[at + $1]) } }
        func text(_ n: Int) -> String { defer { at += n }; return String(decoding: file[at..<at + n], as: UTF8.self) }
        while at < file.count {
            let name = text(int(2)), kind = int(1), count = int(4), every = int(4), n = (count + every - 1) / every
            let e: Entry = switch kind { case 0: .colours((0..<n * 3).map { _ in UInt8(int(1)) }); case 1: .numbers((0..<n).map { _ in Float(bitPattern: UInt32(truncatingIfNeeded: int(4))) }); case 2: .sensor((0..<n).map { _ in UInt16(int(2)) }); default: .text(text(n)) }
            entries[(kind == 3 ? "text " : "") + name] = (e, count, every)
        }
    }
    private mutating func take(_ name: String, _ count: Int) -> (Entry, every: Int)? {
        guard let e = entries.removeValue(forKey: name) else { check(false, "\(name) isn't in the golden file"); return nil }
        if e.count != count { check(false, "\(name) has \(count) values, not \(e.count)"); return nil }; return (e.0, e.every)
    }
    private mutating func note(_ group: String, _ d: [Double]) {
        if tally.last?.group != group { tally.append((group, 0, 0, 0)) }
        tally[tally.count - 1].largest = max(tally.last!.largest, d.max() ?? 0); tally[tally.count - 1].sum += d.reduce(0, +); tally[tally.count - 1].n += d.count
    }
    /// Levels out of 255. At most `limit` apart anywhere, and a twentieth of a level on average.
    mutating func colours(_ name: String, _ px: [UInt32], limit: Double = 2) {
        guard case (.colours(let want), let every)? = take(name, px.count) else { return }
        let d = want.indices.map { abs(Double(want[$0]) - Double(px[$0 / 3 * every] >> UInt32(16 - $0 % 3 * 8) & 255)) }
        note(name, d); check(d.max()! <= limit && d.reduce(0, +) / Double(d.count) < 0.05, "\(name) differs by up to \(d.max()!), \(d.reduce(0, +) / Double(d.count)) on average")
        check(px.allSatisfy { $0 >> 24 == 255 }, "\(name) has see-through pixels")
    }
    /// Within `near`, as a share of anything bigger than 1.
    mutating func numbers(_ name: String, _ v: [Float], near: Double = 1e-4) {
        guard case (.numbers(let want), let every)? = take(name, v.count) else { return }
        let d = want.indices.map { let a = Double(want[$0]), b = Double(v[$0 * every]); return a.isNaN && b.isNaN ? 0 : abs(a - b) / max(1, abs(a)) }
        note("numbers", d); let worst = d.indices.max { d[$0] < d[$1] }!; check(d[worst] <= near, "\(name) number \(worst * every) is \(v[worst * every]), not \(want[worst])")
    }
    mutating func sensor(_ name: String, _ v: [UInt16], limit: Double = 1) {
        guard case (.sensor(let want), let every)? = take(name, v.count) else { return }
        let d = want.indices.map { abs(Double(want[$0]) - Double(v[$0 * every])) }; note(name, d); check(d.max()! <= limit, "\(name) differs by up to \(d.max()!)")
    }
    mutating func text(_ name: String, _ v: String) { guard case (.text(let want), _)? = take("text " + name, v.utf8.count) else { print("   \(v.prefix(300))"); return }; check(want == v, "\(name) says \(v), not \(want)") }
    func finish() {
        check(entries.isEmpty, "never compared: \(entries.keys.sorted())")
        for t in tally { print("\(t.group.padding(toLength: 30, withPad: " ", startingAt: 0)) largest \(String(format: t.group == "numbers" ? "%.1e" : "%.0f", t.largest)), average \(String(format: "%.5f", t.sum / Double(max(1, t.n))))") }
    }
}

// Only sums, products and square roots, which come out the same everywhere.
private func wave(_ v: Int, _ long: Int) -> Float { Float(abs(v % long - long / 2)) / (Float(long) / 2) }
private let paint: [[Float]] = [[1, 1, 1], [1, 0.45, 0.3], [0.35, 0.8, 0.4], [0.3, 0.5, 1], [0.9, 0.7, 0.55]]
/// Gradients, coloured squares, fine texture, a light too bright for the sensor, thin dark lines, near-black, and something that moves to `ball`.
private func scene(_ x: Int, _ y: Int, _ w: Int, _ h: Int, _ c: Int, _ ball: Int) -> Float {
    if h / 2...h / 2 + 30 ~= y && ball...ball + 30 ~= x { return 0.4 * paint[1][c] }
    let dx = x - w * 4 / 5, dy = y - h / 5; if dx * dx + dy * dy < h * h / 144 { return 1.6 }
    if x < w / 6 && y > h * 2 / 3 { return 0.0008 }
    let u = Float(x) / Float(w), v = Float(y) / Float(h); var l = 0.004 + u * u * (0.9 - 0.7 * v)
    l *= paint[(x / 48 + y / 40) % 5][c] * (0.8 + 0.2 * wave(x * 3 + y * 7, 58)) * (0.7 + 0.3 * wave(x * 2 - y + 9000, 334)); return x % 96 < 3 ? l * 0.2 : l
}
private func mosaic(_ w: Int, _ h: Int, _ cfa: Int, _ black: Int, _ white: Int, _ light: Float, _ noise: Float, _ seed: Int, _ dx: Int = 0, _ dy: Int = 0, _ ball: Int = 200) -> [UInt16] {
    var rng = SplittableRandom(seed); let lamp: [Float] = [0.55, 1, 0.62]
    return (0..<w * h).map { let x = $0 % w, y = $0 / w, c = RawFrame.MOSAIC[cfa][(y & 1) * 2 + (x & 1)], a = rng.nextDouble(), b = rng.nextDouble(), grain = Float(a + b + rng.nextDouble() - 1.5)
        let v = scene(x + dx, y + dy, w, h, c, ball + dx) * light * lamp[c], full = (v + noise * (0.3 + v.squareRoot()) * grain) * Float(white - black) + Float(black) + 0.5
        return UInt16(min(max(Int(full), 0), white)) }
}
private let eye = Eye(light1: 21, forward1: nil, forward2: [0.7, 0.2, 0.06, 0.3, 0.7, 0, 0.02, 0.2, 0.6], colour1: [0.9, -0.3, -0.1, -0.35, 1.3, 0.1, -0.05, 0.2, 0.6], colour2: [1.1, -0.45, 0.1, -0.3, 1.2, 0.12, 0, 0.15, 0.62])
func day(_ w: Int, _ h: Int, _ rotation: Int, light: Float = 1, ev: Float = 9, noise: Float = 0.01) -> RawFrame {
    let f = RawFrame.balanced(data: mosaic(w, h, 2, 64, 1023, light, noise, 5), width: w, height: h, cfa: 2, black: [64, 64, 64, 64], white: 1023, eye: eye, ev: ev, rotation: rotation); f.seed = -1234567; return f
}
private func picture(_ w: Int, _ h: Int) -> PictureFrame {
    let f = PictureFrame(pixels: (0..<w * h).map { i in func code(_ c: Int) -> UInt32 { UInt32(min(1, scene(i % w, i / w, w, h, c, 200)).squareRoot() * 255 + 0.5) }; return 0xff000000 | code(0) << 16 | code(1) << 8 | code(2) }, width: w, height: h); f.seed = 77; return f
}

func compare(_ file: Data) {
    var g = Golden(file)
    g.text("films", (LOOKS + [ORIGINAL]).map { [$0.name, $0.like, $0.best, $0.avoid, $0.tip].joined(separator: "|") }.joined(separator: "\n"))
    g.text("shots", SHOTS.map { $0.0 + "|" + $0.1.name }.joined(separator: "\n")); g.text("grades", GRADES.map { $0.name + "|" + $0.about }.joined(separator: "\n")); g.text("scenes", SCENES.map { $0.0 + "|" + $0.1 }.joined(separator: "\n"))
    g.text("suggest", (-3...14).map { ev in [suggest(ev: Float(ev)), suggest(ev: Float(ev), faces: 1), suggest(ev: Float(ev), faces: 0, natural: true)].map { $0.map(\.name).joined(separator: ",") }.joined(separator: "|") }.joined(separator: "\n"))
    g.text("who", ((0...3).map { scenes(faces: $0, selfie: false) } + [scenes(faces: 0, selfie: true)]).map { $0.map(\.0).joined(separator: ",") }.joined(separator: "\n"))

    let f = day(640, 480, 90), dim = day(640, 480, 270, light: 0.08, ev: 2, noise: 0.03), big = day(2304, 896, 0), p = picture(480, 360)
    // Light
    g.numbers("eye", eye.greys.flatMap { [$0.0, $0.1] }); g.numbers("grid", RawFrame.grid(data: f.data, width: 640, height: 480, cfa: 2, black: f.black, white: f.white)); g.numbers("gains", f.gains + dim.gains + big.gains); g.numbers("matrix", f.matrix + dim.matrix + big.matrix)
    g.numbers("matrix17", Eye(light1: 17, forward1: eye.forward2, forward2: nil, colour1: eye.colour2!, colour2: eye.colour1).matrix(neutral: [0.7, 1, 0.5]) + Eye(light1: 21, forward1: nil, forward2: nil, colour1: eye.colour1, colour2: nil).matrix(neutral: [0.7, 1, 0.5]))
    g.numbers("change", [1, 0.05, 0.01, 6].map { k in Exposure.change(grid: (0..<48 * 36 * 3).map { min(1, k * scene($0 / 3 % 48 * 13, $0 / 144 * 13, 640, 480, $0 % 3, 200)) }) { Float($0 % 48) / 48 } })
    g.numbers("shutter", [0.0005, 0.005, 0.3, 0.6, 4, 20, 100, 5000].flatMap { let s = Exposure.shutter(light: $0, usual: 1 / 48, longest: 1 / 24, beat: 0.01, times: 1e-5...0.3, isos: 50...3200); return [Float(s.0), Float(s.1)] })
    // Looks
    for film in LOOKS {
        var numbers = Look.recipe(film: film).numbers; numbers["bits"] = nil
        g.text("numbers \(film.name)", numbers.keys.sorted().joined(separator: ",")); g.numbers("numbers \(film.name)", numbers.sorted { $0.key < $1.key }.flatMap(\.value))
        g.colours("ramp \(film.name)", (0..<300).map { let e = 0.0005 * powf(1.1, Float($0 / 3)); return Engine.patch(film: film, r: $0 % 3 == 1 ? 0 : e, g: e, b: $0 % 3 == 2 ? 0 : e) })
        func all(_ name: String, _ f: Frame) { let s = Engine.fit(f: f, film: film), gain = Engine.meter(f: s, film: film); g.numbers("meter \(name) \(film.name)", [gain]); g.colours("develop \(name) \(film.name)", Engine.develop(f: s, film: film, gain: gain)); if name == "day" { g.colours("proof \(film.name)", Engine.proof(f: s, film: film, gain: gain)) } }
        all("day", f); all("picture", p); if [PORTRAIT, NIGHT, STREET, CRISP, REEL, FUZZY].contains(film) { all("dim", dim) }
    }
    for film in CAMCORDERS + [CHROME, SUNNY] { let s = Engine.fit(f: big, film: film), light = dodge(f: s); g.numbers("dodge big \(film.name)", light); g.colours("develop big \(film.name)", Engine.develop(f: s, film: film, gain: Engine.meter(f: s, film: film), seed: 42, light: light)) }
    for film in [GOLDEN, SUNNY, FAMILY] { for (i, t) in Engine.speckles(film: film, width: Look.WIDTH).enumerated() { g.numbers("speckles \(film.name) \(i)", t) } }
    // Editing
    let light = dodge(f: p); g.numbers("dodge day", dodge(f: f)); g.numbers("dodge dim", dodge(f: dim, amount: 0.7)); g.numbers("dodge picture", light)
    g.colours("original", Engine.develop(f: p, film: ORIGINAL, gain: p.gain! * 1.3, light: light)); g.colours("original proof", Engine.proof(f: p, film: ORIGINAL, gain: p.gain!, light: light))
    for (name, s) in [("day", Scene(pixels: Engine.proof(f: f, film: GOLDEN, gain: 1), f: f, people: true)), ("dim", Scene(pixels: Engine.proof(f: dim, film: NIGHT, gain: 8), f: dim, people: false)), ("picture", Scene(pixels: p.pixels, f: p, people: false))] {
        g.numbers("scene \(name)", [s.night, s.warm, s.green, s.blue, s.bright, s.range, s.colour, s.vivid, s.low, s.high], near: 1e-3)
        let picks = recommend(s: s); g.text("picks \(name)", picks.map(\.grade.name).joined(separator: ",")); g.numbers("picks \(name)", picks.flatMap { [$0.strength, $0.score] }, near: 1e-3)
        for grade in GRADES { let lut = edit(s: s, grade: grade, strength: 0.8); g.numbers("lut \(name) \(grade.name)", lut.data, near: 1e-3); if name == "picture" { var px = p.pixels; lut.apply(px: &px); g.colours("edit \(grade.name)", px) } }
    }
    // Night bursts: hand shake, something moving, and for the second a sensor that cuts off everything below black.
    let shake = [(0, 0), (6, -4), (14, 10), (-22, 8), (30, -26)]
    for (name, black, noise) in [("burst", 64, Float(0.03)), ("cut", 0, 0.012)] {
        let shots = shake.enumerated().map { mosaic(768, 640, 1, black, 1023, 0.06, noise, $0 + 1, $1.0, $1.1, 200 + $0 * 50) }
        let first = RawFrame.balanced(data: shots[0], width: 768, height: 640, cfa: 1, black: [Float](repeating: Float(black), count: 4), white: 1023, eye: eye, ev: 1, rotation: 180), m = Merge(first: first)
        var rest = Array(shots.dropFirst()); m.addAll(frames: &rest); check(rest.isEmpty, "the burst should be let go"); let r = m.result(); r.seed = 9
        g.sensor("shot \(name)", shots[1], limit: 0); g.numbers("under \(name)", first.under); g.numbers("noise \(name)", first.noise); g.numbers("depth \(name)", [m.depth, r.white, r.black[0]]); g.sensor("merge \(name)", r.data)
        for film in [NIGHT, STREET, MELLOW] { g.colours("develop \(name) \(film.name)", Engine.develop(f: r, film: film, gain: Engine.meter(f: r, film: film))) }
    }
    g.numbers("place", [0, 90, 180, 270].flatMap { Look.place(rotation: $0) + Look.place(rotation: $0, mirror: true) + Look.along(turn: $0) })
    g.numbers("ease", [13, 14, 19].flatMap { mm in [true, false].flatMap { b in let e = Look.ease(mm: mm, back: b)!, q = Look.bend(e: e, x: 0.1, y: 0.9, w: 4000, h: 3000), r = Look.bend(e: e, x: 0.5, y: 0.5, w: 4000, h: 3000); return e + [q.0, q.1, r.0, r.1] } })
    g.finish()
}
