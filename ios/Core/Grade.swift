import Foundation

/// Makes a photo look edited. First `dodge` evens out the light before the film sees it, as a printer would with their hands under the
/// enlarger. Then `edit` builds a colour lookup table (LUT) for that one photo: levels, colour and a `Grade`.
final class Grade {
    let name: String, about: String, fit: (Scene) -> Float, paint: (inout Colour) -> Void
    init(_ name: String, _ about: String, _ fit: @escaping (Scene) -> Float, _ paint: @escaping (inout Colour) -> Void) { self.name = name; self.about = about; self.fit = fit; self.paint = paint }
}

/// What a photo looks like, from a small developed copy. The shares run from 0 to 1.
final class Scene {
    let people: Bool, sample: [UInt32]
    let night: Float
    let warm: Float, green: Float, blue: Float
    let bright: Float, range: Float
    /// Colour strength: the average, and what the most colourful tenth reaches.
    let colour: Float, vivid: Float
    /// Brightness (0 to 1, as on screen) that nearly everything is above, and below.
    let low: Float, high: Float
    init(pixels: [UInt32], f: Frame, people: Bool) {
        let size = min(pixels.count, 4000), n = Float(size); sample = (0..<size).map { pixels[Int(Int64($0) * Int64(pixels.count) / Int64(size))] }; self.people = people
        var w: Float = 0, g: Float = 0, b: Float = 0, c: [Float] = [], l: [Float] = []
        for p in sample {
            var lab = unpack(p); l.append(luma(lab)); lab = toLab(lab); let chroma = hypot(lab[1], lab[2]); c.append(chroma)
            if chroma > 0.035 { switch hue(lab) { case 20...105: w += 1; case 105...170: g += 1; case 190...290: b += 1; default: break } }
        }
        l.sort(); warm = w / n; green = g / n; blue = b / n; colour = Float(mean(c)); c.sort(); vivid = c[Int(n * 0.9)]
        low = l[Int(n * 0.005)]; high = l[Int(n * 0.995)]; bright = Float(mean(l)); range = l[Int(n * 0.95)] - l[Int(n * 0.05)]
        night = f.raw ? clamp((5 - f.ev) / 6, 0, 1) : step(0.36, 0.2, bright)     // finished pictures don't say how bright it was
    }
}

/// A colour lookup table: `size` steps each of red, green and blue, red fastest, as in a .cube file.
final class Lut {
    let size: Int, data: [Float]
    init(size: Int, data: [Float]) { precondition(size > 1 && data.count == size * size * size * 3); self.size = size; self.data = data }

    /// Looks up `c` (0 to 1) in place, blending the four nearest entries so greys stay grey.
    func paint(c: inout Colour) { data.withUnsafeBufferPointer { c = look($0.baseAddress!, c) } }
    @inline(__always) private func look(_ data: UnsafePointer<Float>, _ c: Colour) -> Colour {
        let n = size - 1, r = clamp(c.x, 0, 1) * Float(n), g = clamp(c.y, 0, 1) * Float(n), b = clamp(c.z, 0, 1) * Float(n)
        let ri = min(Int(r), n - 1), gi = min(Int(g), n - 1), bi = min(Int(b), n - 1)
        let fr = r - Float(ri), fg = g - Float(gi), fb = b - Float(bi), sr = 3, sg = size * 3, sb = size * size * 3
        let o = ri * sr + gi * sg + bi * sb, far = o + sr + sg + sb
        // Walk from the near corner to the far one along the strongest colour first.
        let hi = max(fr, max(fg, fb)), lo = min(fr, min(fg, fb)), mid = fr + fg + fb - hi - lo
        let first = hi == fr ? sr : hi == fg ? sg : sb
        let last = lo == fb && first != sb ? sb : lo == fg && first != sg ? sg : sr
        @inline(__always) func at(_ i: Int) -> Colour { Colour(data[i], data[i + 1], data[i + 2]) }
        return at(o) * (1 - hi) + at(o + first) * (hi - mid) + at(far - last) * (mid - lo) + at(far) * lo
    }

    /// Recolours finished pixels in place.
    func apply(px: inout [UInt32]) {
        px.withUnsafeMutableBufferPointer { px in data.withUnsafeBufferPointer { data in strips(px.count, 1 << 16) { a, b in
            for i in a..<b { let c = look(data.baseAddress!, unpack(px[i])); px[i] = 0xff000000 | code(c.x) << 16 | code(c.y) << 8 | code(c.z) }
        } } }
    }
    @inline(__always) private func code(_ v: Float) -> UInt32 { UInt32(clamp(v * 255 + 0.5, 0, 255)) }

    static func bake(size: Int = 33, paint: (inout Colour) -> Void) -> Lut {
        let n = size * size * size * 3
        return Lut(size: size, data: [Float](unsafeUninitializedCapacity: n) { data, count in
            let data = data; count = n
            strips(size, 1) { b, _ in for g in 0..<size { for r in 0..<size {
                var c = Colour(Float(r), Float(g), Float(b)) / Float(size - 1); paint(&c); for k in 0..<3 { data[((b * size + g) * size + r) * 3 + k] = c[k] } } } }
        })
    }

    /// Why a file can't be used, to show as it is.
    struct Refusal: LocalizedError { let errorDescription: String?; init(_ why: String) { errorDescription = why } }
    /// Reads a 3D .cube file. Throws a `Refusal` if it isn't one.
    static func read<S: Sequence>(lines: S) throws -> Lut where S.Element: StringProtocol {
        var size = 0, data: [Float] = [], lo: [Float] = [0, 0, 0], hi: [Float] = [1, 1, 1]
        for raw in lines {
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines.union(["\u{FEFF}"])); if line.isEmpty || line.hasPrefix("#") { continue }
            let w = line.split { $0 == " " || $0 == "\t" }
            if w[0] == "LUT_1D_SIZE" { throw Refusal("That LUT only changes brightness curves. Silverlab needs a 3D one.") }
            else if w[0] == "LUT_3D_SIZE" { size = w.count > 1 ? Int(w[1]) ?? 0 : 0; if !(2...129 ~= size) { throw Refusal("That LUT has a size Silverlab can't use") }; data.reserveCapacity(size * size * size * 3) }
            else if w[0] == "DOMAIN_MIN" || w[0] == "DOMAIN_MAX" {
                let v = w.dropFirst().prefix(3).compactMap { Float($0) }; if v.count < 3 { throw Refusal("That LUT file is damaged") }
                if w[0] == "DOMAIN_MIN" { lo = v } else { hi = v }
            }
            else if line.first!.isLetter { continue }      // titles and other notes
            else {
                if size == 0 || data.count + 3 > size * size * size * 3 || w.count < 3 { throw Refusal("That isn't a LUT file Silverlab can read") }
                for k in 0..<3 { guard let v = Float(w[k]), v.isFinite else { throw Refusal("That LUT file is damaged") }; data.append(clamp(v, -1, 2)) }
            }
        }
        if size == 0 { throw Refusal("That isn't a LUT file Silverlab can read") }; if data.count != size * size * size * 3 { throw Refusal("That LUT file is incomplete") }
        if lo != [0, 0, 0] || hi != [1, 1, 1] { throw Refusal("That LUT is made for special video footage, not photos") }
        return Lut(size: size, data: data)
    }
}

// ---- Colour tools. Colours are RGB from 0 to 1 as shown on screen, changed in place. ----

typealias Colour = SIMD3<Float>
@inline(__always) private func unpack(_ p: UInt32) -> Colour { let r = Float(p >> 16 & 255), g = Float(p >> 8 & 255), b = Float(p & 255); return Colour(r, g, b) / 255 }
private func luma(_ c: Colour) -> Float { 0.2126 * c.x + 0.7152 * c.y + 0.0722 * c.z }
private func linear(_ v: Float) -> Float { let v = clamp(v, 0, 1); return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
private func screen(_ v: Float) -> Float { let v = clamp(v, 0, 1); return v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1 / 2.4) - 0.055 }
private func step(_ a: Float, _ b: Float, _ v: Float) -> Float { let t = clamp((v - a) / (b - a), 0, 1); return t * t * (3 - 2 * t) }
private func each(_ c: inout Colour, _ f: (Float, Int) -> Float) { for k in 0..<3 { c[k] = f(c[k], k) } }

/// To Oklab: lightness, then two colour axes on which equal distances look about equally different.
private func toLab(_ c: Colour) -> Colour {
    let r = linear(c.x), g = linear(c.y), b = linear(c.z)
    let l = cbrt(0.4122215 * r + 0.5363325 * g + 0.0514460 * b), m = cbrt(0.2119035 * r + 0.6806995 * g + 0.1073970 * b), s = cbrt(0.0883025 * r + 0.2817188 * g + 0.6299787 * b)
    return Colour(0.2104543 * l + 0.7936178 * m - 0.0040720 * s, 1.9779985 * l - 2.4285922 * m + 0.4505937 * s, 0.0259040 * l + 0.7827718 * m - 0.8086758 * s)
}
private func fromLab(_ c: Colour) -> Colour {
    func cube(_ v: Float) -> Float { v * v * v }
    let l = cube(c.x + 0.3963378 * c.y + 0.2158038 * c.z), m = cube(c.x - 0.1055613 * c.y - 0.0638542 * c.z), s = cube(c.x - 0.0894842 * c.y - 1.2914855 * c.z)
    return Colour(screen(4.0767417 * l - 3.3077116 * m + 0.2309699 * s), screen(-1.2684380 * l + 2.6097574 * m - 0.3413194 * s), screen(-0.0041961 * l - 0.7034186 * m + 1.7076147 * s))
}
/// In whole degrees, 0 to 359.
private func hue(_ lab: Colour) -> Float { let d = Int(atan2(lab.z, lab.y) * 180 / .pi); return Float(d < 0 ? d + 360 : d) }

private func contrast(_ c: inout Colour, _ k: Float, _ pivot: Float = 0.45) { each(&c) { v, _ in let x = clamp(v, 0, 1)
    return x < pivot ? pivot * pow(x / pivot, k) : 1 - (1 - pivot) * pow((1 - x) / (1 - pivot), k) } }
private func colourful(_ c: inout Colour, _ k: Float) { let y = luma(c); each(&c) { v, _ in y + (v - y) * k } }
/// Like `colourful`, but leaves colours that are already strong alone, and is gentle on skin.
private func vibrance(_ c: inout Colour, _ k: Float) {
    let had = c.max() - c.min(), skin = 1 - step(0, 35, abs(hue(toLab(c)) - 55))
    colourful(&c, 1 + k * (1 - had) * (1 - 0.6 * skin))
}
private func balance(_ c: inout Colour, _ r: Float, _ b: Float) { let n = 0.2126 * r + 0.7152 + 0.0722 * b; c = Colour(screen(linear(c.x) * r / n), screen(linear(c.y) / n), screen(linear(c.z) * b / n)) }
/// Tints shadows and highlights separately without changing how bright they are.
private func split(_ c: inout Colour, _ shadows: Colour, _ lights: Colour, _ k: Float) {
    let y = luma(c), s = (1 - step(0, 0.6, y)) * k, h = step(0.4, 1, y) * k, a = luma(shadows), b = luma(lights)
    each(&c) { v, i in v + (shadows[i] - a) * s + (lights[i] - b) * h }
}
private func fade(_ c: inout Colour, _ black: Colour, _ white: Colour) { each(&c) { v, i in black[i] + (white[i] - black[i]) * clamp(v, 0, 1) } }
private func shoulder(_ c: inout Colour, _ from: Float, _ k: Float) { each(&c) { v, _ in
    let x = clamp(v, 0, 1); if x <= from { return x }; let t = (x - from) / (1 - from); return from + (1 - from) * (t - k * t * t * (1 - t)) } }
/// Changes how strong, and optionally how light, the colours around one hue are.
private func only(_ c: inout Colour, _ centre: Float, _ width: Float, _ k: Float, _ lighter: Float = 0) {
    var lab = toLab(c); let w = 1 - step(0, width, abs((hue(lab) - centre + 540).truncatingRemainder(dividingBy: 360) - 180)), m = 1 + (k - 1) * w
    lab.x += lighter * w * min(1, hypot(lab.y, lab.z) * 8); lab.y *= m; lab.z *= m; c = fromLab(lab)
}
/// Pulls every colour towards one hue or its opposite.
private func twoTone(_ c: inout Colour, _ hue: Float, _ k: Float) {
    let lab = toLab(c), chroma = hypot(lab.y, lab.z), a = atan2(lab.z, lab.y), t = a - k / 2 * sin(2 * (a - hue * .pi / 180))
    c = fromLab(Colour(lab.x, chroma * cos(t), chroma * sin(t)))
}
private func grey(_ c: inout Colour, _ r: Float, _ g: Float, _ b: Float) { c = Colour(repeating: screen(linear(c.x) * r + linear(c.y) * g + linear(c.z) * b)) }

// ---- The grades ----

/*
 Cinema, Moody, Vintage, Silver and Golden started from the LUT recipes in Remotion's @remotion/luts package
 (github.com/remotion-dev/remotion, by Jonny Burger, MIT licence; see assets/NOTICE.txt), then were retuned on photos from
 this app. The others are Silverlab's own.
 */
let GRADES: [Grade] = [
    Grade("Clean", "Clear and natural, just better light", { 0.55 + ($0.people ? 0.15 : 0) }, { _ in }),
    Grade("Cinema", "Teal shadows, warm skin and lights", { s in let v = 0.35 + 0.5 * min(s.warm, 0.5) + 0.3 * min(s.blue, 0.4) + 0.2 * s.night; return v + (s.people ? 0.15 : 0) - 0.5 * s.green }, { c in
        twoTone(&c, 52, 0.5); split(&c, [0.1, 0.42, 0.52], [1, 0.82, 0.6], 0.17); contrast(&c, 1.12); only(&c, 225, 70, 1.12); shoulder(&c, 0.72, 0.3) }),
    Grade("Golden", "Warm evening glow", { s in 0.25 + 0.7 * s.warm + 0.15 * s.green - 0.5 * s.night - 0.4 * s.blue }, { c in
        balance(&c, 1.10, 0.84); split(&c, [0.5, 0.42, 0.44], [1, 0.9, 0.7], 0.12); contrast(&c, 1.06); only(&c, 125, 45, 0.85); shoulder(&c, 0.7, 0.35) }),
    Grade("Moody", "Dark, muted greens, quiet colour", { s in 0.2 + 0.9 * s.green + 0.3 * (1 - s.bright) - 0.4 * s.night - 0.3 * s.blue }, { c in
        each(&c) { v, _ in pow(clamp(v, 0, 1), 1.14) }; contrast(&c, 1.14, 0.38); only(&c, 135, 60, 0.6, -0.02); only(&c, 255, 50, 0.78)
        split(&c, [0.26, 0.42, 0.42], [1, 0.9, 0.78], 0.11); fade(&c, [0.03, 0.038, 0.043], [0.96, 0.95, 0.93]) }),
    Grade("Airy", "Bright, soft and light", { s in 0.1 + 0.6 * step(0.35, 0.65, s.bright) + (s.people ? 0.3 : 0) - s.night }, { c in
        each(&c) { v, _ in pow(clamp(v, 0, 1), 0.82) }; only(&c, 125, 50, 0.8, 0.02); only(&c, 245, 55, 0.85, 0.03); colourful(&c, 0.92)
        fade(&c, [0.055, 0.055, 0.06], [1, 0.995, 0.985]); shoulder(&c, 0.7, 0.2) }),
    Grade("Alpine", "Deep skies, crisp whites", { s in 0.15 + 1.1 * s.blue + 0.3 * s.green - 0.5 * s.night - (s.people ? 0.3 : 0) }, { c in
        only(&c, 245, 55, 1.22, -0.045); only(&c, 130, 45, 1.08, -0.015); split(&c, [0.36, 0.42, 0.5], [1, 0.97, 0.9], 0.09); contrast(&c, 1.14, 0.5) }),
    Grade("Neon", "Magenta and cyan city nights", { s in 0.05 + 0.85 * s.night * step(0.04, 0.12, s.vivid) - 0.3 * s.green }, { c in
        split(&c, [0.34, 0.28, 0.62], [1, 0.82, 0.92], 0.14); only(&c, 330, 70, 1.25); only(&c, 225, 60, 1.25); only(&c, 100, 40, 0.8); contrast(&c, 1.12, 0.4) }),
    Grade("Vintage", "Faded print, soft warm whites", { s in 0.3 + 0.25 * s.warm - 0.2 * s.night - 0.2 * s.blue }, { c in
        balance(&c, 1.06, 0.88); fade(&c, [0.07, 0.066, 0.082], [0.97, 0.935, 0.84]); split(&c, [0.34, 0.44, 0.4], [1, 0.9, 0.66], 0.11); colourful(&c, 0.82); shoulder(&c, 0.6, 0.4) }),
    Grade("Silver", "Hard contrast, drained colour", { s in 0.1 + 0.5 * step(0.07, 0.03, s.vivid) + 0.15 * s.range - (s.people ? 0.1 : 0) }, { c in
        let y = luma(c); each(&c) { v, _ in let o = y < 0.5 ? 2 * v * y : 1 - 2 * (1 - v) * (1 - y); return v + (o - v) * 0.5 }
        colourful(&c, 0.55); split(&c, [0.4, 0.46, 0.5], [0.96, 0.98, 1], 0.06); shoulder(&c, 0.7, 0.3) }),
    Grade("Noir", "Black and white with deep skies", { s in 0.05 + 0.7 * step(0.045, 0.01, s.vivid) + 0.15 * s.range + 0.1 * s.night }, { c in
        grey(&c, 0.5, 0.42, 0.08); contrast(&c, 1.25, 0.44) }),
]

/// A grade that suits a photo, and how strongly to use it.
final class Pick { let grade: Grade, strength: Float, score: Float; init(_ grade: Grade, _ strength: Float, _ score: Float) { self.grade = grade; self.strength = strength; self.score = score } }

/// Levels and colour that suit this photo, before any grade.
private func basics(_ s: Scene) -> (inout Colour) -> Void {
    let low = min(s.low, 0.12) * 0.8, high = 1 - (1 - max(s.high, 0.82)) * (0.65 - 0.5 * s.night)     // a night stays a night
    let punch = 1 + 0.22 * step(0.75, 0.45, s.range), vivid = s.colour < 0.008 ? 0 : clamp((0.085 - s.colour) * 4, 0.04, 0.3)
    return { c in each(&c) { v, _ in (v - low) / (high - low) }; contrast(&c, punch); vibrance(&c, vivid) }
}

/// The LUT for one photo: `grade` mixed in by `strength` (1 is the full recipe) over levels made for the scene.
func edit(s: Scene, grade: Grade, strength: Float) -> Lut {
    let fix = basics(s)
    return Lut.bake { c in fix(&c); let b = c; grade.paint(&c); each(&c) { v, k in clamp(b[k] + (v - b[k]) * strength, 0, 1) } }
}

/**
 Tries every grade on the photo and ranks them, best first. A grade scores for suiting the scene and for setting colours further apart,
 and loses for crushing blacks, blowing whites or shifting skin. ponytail: rules and measurements tuned by eye on test photos; a model
 trained on people's choices would judge taste better.
 */
func recommend(s: Scene, grades: [Grade] = GRADES) -> [Pick] {
    let fix = basics(s), before = s.sample.map { p in var c = unpack(p); fix(&c); return c }, lab = before.map(toLab)
    func spread(_ l: [Colour]) -> Float {
        let n = Double(l.count), a = l.reduce(0.0) { $0 + Double($1.y) } / n, b = l.reduce(0.0) { $0 + Double($1.z) } / n
        return Float((l.reduce(0.0) { $0 + pow(Double($1.y) - a, 2) + pow(Double($1.z) - b, 2) } / n).squareRoot())
    }
    func lost(_ l: [Colour]) -> Float { Float(l.filter { $0.max() < 0.012 || $0.min() > 0.988 }.count) / Float(l.count) }
    let apart = spread(lab), gone = lost(before), skins = lab.map { 35...80 ~= hue($0) && 0.03...0.15 ~= hypot($0.y, $0.z) }
    return grades.map { g in
        let full = before.map { c in var c = c; g.paint(&c); return c }, fl = full.map(toLab)
        func moved(_ which: (Int) -> Bool) -> Float { var d = 0.0, n = 1.0; for i in lab.indices where which(i) { n += 1; let e = fl[i] - lab[i]; for k in 0..<3 { d += Double(e[k] * e[k]) } }; return Float((d / n).squareRoot()) }
        let all = moved { _ in true }, strength = all < 0.01 ? 1 : clamp((s.people ? 0.04 : 0.05) / all, 0.4, s.people ? 0.7 : 0.9)
        let skin = s.people ? moved { skins[$0] } : 0, wider = clamp(spread(fl) - apart, -0.03, 0.04)
        return Pick(g, strength, g.fit(s) + 4 * wider - 1.5 * max(0, lost(full) - gone) - 2.5 * skin)
    }.sorted { $0.score > $1.score }
}

/**
 How much more or less light each area should get, at 1/`Q` size: bright skies held back, shadows opened, fine texture lifted, corners
 slightly darker. Edges are respected, so there are no halos. `amount` 0 changes nothing.
 */
func dodge(f: Frame, amount: Float = 1) -> [Float] {
    let w = f.width / Q, h = f.height / Q, q = f.small, isRaw = f.raw
    let l = q.withUnsafeBufferPointer { q in Plane<Float>(w * h) { log2(max(0, 0.2627 * q[$0 * 3] + 0.678 * q[$0 * 3 + 1] + 0.0593 * q[$0 * 3 + 2]) + 2e-4) } }
    // An edge-aware blur (guided filter), worked out on a small copy.
    let sw = w / 4, sh = h / 4, n = sw * sh, r = max(2, max(sw, sh) / 20)
    let s = Plane<Float>(n) { var t: Float = 0; for j in 0..<4 { for i in 0..<4 { t += l[($0 / sw * 4 + j) * w + $0 % sw * 4 + i] } }; return t / 16 }
    let middle = box(s, sw, sh, r), square = box(Plane(n) { s[$0] * s[$0] }, sw, sh, r)
    let a = Plane<Float>(n) { let v = max(0, square[$0] - middle[$0] * middle[$0]); return v / (v + 0.35) }, b = box(Plane(n) { middle[$0] * (1 - a[$0]) }, sw, sh, r), slope = box(a, sw, sh, r)
    let all = (0..<n).map { s[$0] }, sorted = all.sorted(), lo = sorted[n / 20], hi = sorted[n * 19 / 20], centre = Float(mean(all))
    let night = clamp((5 - f.ev) / 6, 0, 1), raw: Float = isRaw ? 1 : 0.6         // finished pictures were evened out once already
    let even = clamp((hi - lo - 2.5) / max(hi - lo, 1), 0, 0.42) * raw
    let grey = log2(0.18 / Engine.meter(f: f, film: PORTRAIT)), lift: Float = isRaw ? 0.65 : 0.9
    return [Float](unsafeUninitializedCapacity: w * h) { out, count in
        let out = out; count = w * h
        strips(h, 16) { y0, y1 in for y in y0..<y1 { for x in 0..<w {
            let gx = clamp((Float(x) + 0.5) / 4 - 0.5, 0, Float(sw) - 1), gy = clamp((Float(y) + 0.5) / 4 - 0.5, 0, Float(sh) - 1), u = min(Int(gx), sw - 2), v = min(Int(gy), sh - 2), fx = gx - Float(u), fy = gy - Float(v)
            func at(_ m: Plane<Float>) -> Float { let p = m.p + v * sw + u; return (p[0] * (1 - fx) + p[1] * fx) * (1 - fy) + (p[sw] * (1 - fx) + p[sw + 1] * fx) * fy }
            let here = l[y * w + x], base = at(slope) * here + at(b); var stops = -even * (base - centre)
            let under = grey - base, seen = step(5, 2.6, under)                                        // 0 in black, 1 where there is something to see
            if stops > 0 { stops *= isRaw ? 1 - 0.65 * night : seen }                                  // dark stays dark, and quiet
            // People in dim places sit two or three stops under grey. Lift that, but not the black of a night sky.
            stops += lift * step(0.5, 1.8, under) * seen
            stops += 0.28 * raw * clamp(here - base, -1, 1) * (1 - 0.6 * night)
            let dx = Float(x) * 2 / Float(w) - 1, dy = Float(y) * 2 / Float(h) - 1; stops -= 0.22 * pow((dx * dx + dy * dy) / 2, 1.5)
            out[y * w + x] = exp2(clamp(stops, -1.6, 1.5) * amount)
        } } }
    }
}
private func box(_ src: Plane<Float>, _ w: Int, _ h: Int, _ r: Int) -> Plane<Float> {
    let t = Plane<Float>(w * h) { let x = $0 % w, row = $0 - x, a = max(0, x - r), b = min(w - 1, x + r); var s: Float = 0; for i in a...b { s += src[row + i] }; return s / Float(b - a + 1) }
    return Plane<Float>(w * h) { let x = $0 % w, y = $0 / w, a = max(0, y - r), b = min(h - 1, y + r); var s: Float = 0; for i in a...b { s += t[i * w + x] }; return s / Float(b - a + 1) }
}
