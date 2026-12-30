import Foundation

/// The random numbers of java.util.SplittableRandom, so that grain falls in the same places as on Android.
struct SplittableRandom {
    private var seed: UInt64
    init(_ seed: Int) { self.init(Int64(seed)) }
    init(_ seed: Int64) { self.seed = UInt64(bitPattern: seed) }
    private mutating func next() -> UInt64 { seed &+= 0x9e3779b97f4a7c15; return seed }
    mutating func nextInt() -> Int32 {
        var z = next(); z = (z ^ z >> 33) &* 0x62a9d9ed799705f5; return Int32(truncatingIfNeeded: ((z ^ z >> 28) &* 0xcb24d0a5c88c35b3) >> 32)
    }
    mutating func nextDouble() -> Double {
        var z = next(); z = (z ^ z >> 30) &* 0xbf58476d1ce4e5b9; z = (z ^ z >> 27) &* 0x94d049bb133111eb; z ^= z >> 31; return Double(z >> 11) * 0x1p-53
    }
}

/**
 Light -> film: exposure, halation, crystal development, edge effects, dye couplers, grain, scan.

 "x" below is a layer's density measured from a grey card's, scaled so it moves roughly one unit per factor of ten in light. Working
 in x lets layers with different curves be compared and mixed.
 */
enum Engine {
    private static let APERTURE = Double.pi * 24 * 24               // granularity is measured through a 48um hole
    private static let SIZES: [Float] = [1, 0.75, 0.55]             // fast crystals are bigger than slow ones
    private static let SLIDE_GREY: Float = 0.745                    // density at which a slide shows 18% grey
    private static let TO_SRGB: [Float] = [1.6605, -0.5876, -0.0728, -0.1246, 1.1329, -0.0083, -0.0182, -0.1006, 1.1187]

    // Tables indexed by the top bits of the exposure's float: 512 steps per stop, 2^-20..2^10.
    private static let SHIFT = 14, BASE = (127 - 20) << 23, STEPS = 30 * 512
    @inline(__always) private static func slot(_ e: Float) -> Int { e <= 1e-6 ? 0 : min((Int(e.bitPattern) - BASE) >> SHIFT, STEPS - 1) }
    /// The light in the middle of a step.
    private static func middle(_ slot: Int) -> Float { Float(bitPattern: UInt32(BASE + slot << SHIFT + 1 << (SHIFT - 1))) }

    private static let X_MIN: Float = -4, X_STEP: Float = 8.5 / 16384
    private static let srgb = Plane<UInt32>(1 << 16) {
        let v = Double($0) / 65535, code: Double = v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1 / 2.4) - 0.055
        return UInt32(255 * code + 0.5)
    }

    /// A film's curves, ready to use.
    final class Stock {
        let film: Film, layers: Int
        /// Log exposure of grey per layer: 0, except slides are nudged so grey lands at the same density in each.
        private(set) var anchor: [Float]
        private(set) var grey: [Float]
        private(set) var slope: [Float]
        /// Grain strength per layer, for crystals that each read 1 through the granularity aperture.
        private(set) var rough: [Float]
        let table: Plane<Float>               // per layer and exposure: x, then grain strength of each crystal size
        private let print: Plane<Float>

        /// Scan to screen: colour mix, then brightness codes for light from 0 to 1.
        private let mix: (Float, Float, Float, Float, Float, Float, Float, Float, Float), codes: Plane<UInt32>
        @inline(__always) private func tone(_ v: Float) -> UInt32 { codes[Int(clamp(v, 0, 1) * 65535)] }

        private static func developed(_ film: Film, _ c: Int, _ j: Int, _ lx: Double) -> Double { let f = film.curves[c]; return 1 / (1 + exp(-(lx - Double(f[j * 3 + 1])) / Double(f[j * 3 + 2]))) }
        private static func density(_ film: Film, _ c: Int, _ lx: Double) -> Double { (0..<3).reduce(0) { $0 + Double(film.curves[c][$1 * 3]) * developed(film, c, $1, lx) } }
        /// Density above clear film at log10 exposure `lx` from grey, as in the maker's chart.
        func density(c: Int, lx: Double) -> Double { Stock.density(film, c, lx) }

        init(_ film: Film) {
            let layers = film.curves.count; var anchor = [Float](repeating: 0, count: layers), grey = anchor, slope = anchor, rough = anchor
            func developed(_ c: Int, _ j: Int, _ lx: Double) -> Double { Stock.developed(film, c, j, lx) }
            func density(_ c: Int, _ lx: Double) -> Double { Stock.density(film, c, lx) }
            func reach(_ c: Int, _ d: Double) -> Double { var a = -4.0, b = 6.0; for _ in 0..<50 { let m = (a + b) / 2; if density(c, m) < d { a = m } else { b = m } }; return a }
            func all(_ c: Int) -> Double { (0..<3).reduce(0) { $0 + Double(film.curves[c][$1 * 3]) } }

            for c in 0..<layers {
                if film.digital != nil { slope[c] = 1; rough[c] = 0.1 * film.rms[c]; continue }
                if film.reversal { anchor[c] = Float(reach(c, all(c) - Double(SLIDE_GREY / film.contrast[c]))) }
                grey[c] = Float(density(c, Double(anchor[c])))
                slope[c] = film.reversal ? 1 : Float((density(c, 0.4) - density(c, -0.4)) / 0.8)
            }
            if layers == 3 && !film.reversal && film.digital == nil {
                // Balance the layers over the whole useful range, as a scanner does, so whites and shadows
                // stay neutral where one layer's curve wobbles. Half way, so mid-greys stay neutral too.
                let at = (-8...10).map { Double($0) / 10 }, mid = at.reduce(0, +) / Double(at.count), spread = at.reduce(0) { $0 + ($1 - mid) * ($1 - mid) }
                for c in 0..<3 {
                    let b = at.reduce(0) { $0 + ($1 - mid) * density(c, $1) } / spread
                    slope[c] = Float(b); grey[c] = Float(at.reduce(0) { $0 + density(c, $1) } / Double(at.count) - b * mid)
                }
                let off: [Double] = (0..<3).map { c in (density(c, 0) - Double(grey[c])) / Double(slope[c]) }, lift = Float(off.reduce(0, +) / 3)
                for c in 0..<3 { grey[c] = (grey[c] + lift * slope[c] + Float(density(c, 0))) / 2 }
            }
            func spread(_ c: Int, _ j: Int, _ lx: Double) -> Double { let p = developed(c, j, lx); return (Double(film.curves[c][j * 3]) * p * (1 - p)).squareRoot() * Double(SIZES[j]) }
            var k = [Double](repeating: 0, count: layers)
            if film.digital == nil { for c in 0..<layers {
                // Granularity is quoted at density 1 above clear film.
                let at = reach(c, film.reversal ? all(c) - 1 : 1), read = (0..<3).reduce(0) { $0 + pow(spread(c, $1, at), 2) }.squareRoot()
                k[c] = Double(film.rms[c] / 1000) / read / Double(slope[c]); rough[c] = Float(k[c])
            } }
            table = Plane(layers * STEPS * 4) { i in
                let c = i / (STEPS * 4), j = i % 4, e = middle(i / 4 % STEPS)
                if let d = film.digital {
                    // A digital sensor counts light until it's full. The fewer the counts, the more they scatter.
                    return j == 0 ? log10(min(e, d.clip) / 0.18) : e > d.clip ? 0 : min(0.3, rough[c] * (0.18 / e + pow(0.03 / e, 2)).squareRoot())
                }
                let lx = log10(Double(e) / 0.18) + Double(anchor[c])
                return Float(j == 0 ? (density(c, lx) - Double(grey[c])) / Double(slope[c]) : spread(c, j - 1, lx) * k[c])
            }
            print = Plane(layers * 16384) { i in
                let c = i / 16384, x = Double(X_MIN) + (Double(i % 16384) + 0.5) * Double(X_STEP), g = Double(film.contrast[c])
                if let d = film.digital { return Float(pow(10, x) * 0.18 / Double(d.clip)) }
                if film.reversal { return Float(min(1, pow(10, g * x - Double(SLIDE_GREY)))) }
                return Float(1 / (1 + (1 / 0.18 - 1) * pow(10, -g * x)))
            }
            codes = film.digital.map { d in Plane(1 << 16) { UInt32(min(255, max(0, 255 * density(0, log10((Double($0) + 0.5) / 65535 * Double(d.clip) / 0.18)) + 0.5))) } } ?? srgb
            let m = film.digital?.mix ?? TO_SRGB; mix = (m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
            self.film = film; self.layers = layers; self.anchor = anchor; self.grey = grey; self.slope = slope; self.rough = rough
        }

        @inline(__always) func x(_ c: Int, _ e: Float) -> Float { table[(c * STEPS + slot(e)) * 4] }
        @inline(__always) private func scan(_ c: Int, _ x: Float) -> Float { print[c * 16384 + Int(clamp((x - X_MIN) / X_STEP, 0, 16383))] }

        @inline(__always) func mono(_ x: Float) -> UInt32 { tone(scan(0, x)) &* 0x10101 | 0xff000000 }
        /// Dye couplers push the layers apart, then grain (n) is added and the result scanned.
        @inline(__always) func colour(_ r: Float, _ g: Float, _ b: Float, _ nr: Float, _ ng: Float, _ nb: Float) -> UInt32 {
            let s = film.sat, m = (r + g + b) / 3, k = mix
            let pr = scan(0, r + s * (r - m) + nr), pg = scan(1, g + s * (g - m) + ng), pb = scan(2, b + s * (b - m) + nb)
            let red = tone(k.0 * pr + k.1 * pg + k.2 * pb), green = tone(k.3 * pr + k.4 * pg + k.5 * pb), blue = tone(k.6 * pr + k.7 * pg + k.8 * pb)
            return 0xff000000 | red << 16 | green << 8 | blue
        }
    }

    /// Patches of simulated crystals, one per crystal size: discs of varied radius dropped at random, so they overlap and clump.
    /// Scaled so each reads 1 through the granularity aperture.
    final class Grain {
        static let N = 512
        let tiles: [Plane<Float>]
        init(_ film: Film, _ um: Float) {
            let t = (0..<3).map { _ in Plane<Float>(Grain.N * Grain.N) }; tiles = t
            strips(3, 1) { j, _ in Grain.fill(t[j], film.grainUm * SIZES[j], um, j + 1) }
        }

        private static func fill(_ out: Plane<Float>, _ radiusUm: Float, _ um: Float, _ seed: Int) {
            var rng = SplittableRandom(seed); let n = N * 3, r0 = radiusUm / um * 3, all = N * N
            func gauss() -> Double { let a = (-2 * log(1 - rng.nextDouble())).squareRoot(); return a * cos(2 * .pi * rng.nextDouble()) }
            if r0 < 0.6 { for i in 0..<all { out[i] = Float(gauss()) } }      // crystals far smaller than a pixel
            else {
                for _ in 0..<Int(1.5 * Double(n) * Double(n) / (.pi * Double(r0) * Double(r0) * 1.28)) {
                    let r = r0 * Float(exp(0.35 * gauss())), cx = Float(rng.nextDouble() * Double(n)), cy = Float(rng.nextDouble() * Double(n))
                    let top = Int((cy - r).rounded(.up)), end = Int((cy + r).rounded(.down)); if top > end { continue }
                    for y in top...end {
                        let half = max(0, r * r - (Float(y) - cy) * (Float(y) - cy)).squareRoot(), row = wrap(y, n) / 3 * N
                        let left = Int((cx - half).rounded(.up)), right = Int((cx + half).rounded(.down)); if left > right { continue }
                        for x in left...right { out[row + wrap(x, n) / 3] += 1 }
                    }
                }
                // The scanner lens softens the finest detail a little.
                for step in [1, N] { let src = Plane<Float>(all) { out[$0] }
                    for i in 0..<all { out[i] = 0.8 * src[i] + 0.1 * (src[(i + step) & (all - 1)] + src[(i - step) & (all - 1)]) } }
            }
            var sum = 0.0; for i in 0..<all { sum += Double(out[i]) }
            let middle = Float(sum / Double(all)); for i in 0..<all { out[i] -= middle }
            let k = 1 / aperture(out, um); for i in 0..<all { out[i] *= k }
        }
        private static func wrap(_ v: Int, _ n: Int) -> Int { let r = v % n; return r < 0 ? r + n : r }
        /// What a 48um microdensitometer would read, estimated from averages over 8x8-pixel blocks.
        static func aperture(_ t: Plane<Float>, _ um: Float) -> Float {
            var b = [Float](repeating: 0, count: N * N / 64); for i in 0..<N * N { b[i / N / 8 * (N / 8) + i % N / 8] += t[i] / 64 }
            let m = mean(b), spread = b.reduce(0.0) { $0 + (Double($1) - m) * (Double($1) - m) }
            return Float((spread / Double(b.count) * Double(64 * um * um) / APERTURE).squareRoot())
        }
    }

    private struct Patch: Hashable { let film: Film, um: Float }
    private static let lock = NSLock(), making = NSLock()
    nonisolated(unsafe) private static var stocks: [Film: Stock] = [:], grains: [Patch: Grain] = [:]
    static func stock(film: Film) -> Stock { lock.withLock { if let s = stocks[film] { return s }; let s = Stock(film); stocks[film] = s; return s } }
    private static func grain(_ film: Film, _ um: Float) -> Grain { making.withLock {
        let key = Patch(film: film, um: um); if let g = grains[key] { return g }
        if grains.count > 6 { grains = [:] }        // 3 MB each
        let g = Grain(film, um); grains[key] = g; return g
    } }
    /// Works out a film's tables and crystals, so they are ready for the first photo.
    static func prepare(film: Film, longEdge: Int) { _ = stock(film: film); _ = grain(film, film.frameUm / Float(film.soft > 0 ? min(longEdge, film.width) : longEdge)) }
    /// The frame to hand to `develop`: small film and camcorders start from a smaller, softer one.
    static func fit(f: Frame, film: Film) -> Frame { film.soft > 0 ? SoftFrame(f: f, film: film) : f }

    /// Exposure gain: keeps dark scenes dark and stops bright areas running far past what `film` can hold.
    static func meter(luma: [Float], ev: Float, film: Film) -> Float {
        let t = clamp((ev + 2) / 5, 0, 1), u = clamp((ev - 3) / 5, 0, 1)
        // The floor stops pitch-black areas from swinging the exposure. It's higher at night, so a black sky stays black.
        let floor = mean(luma) * (0.15 - 0.13 * Double(u)) + 1e-5, sum = luma.reduce(0.0) { $0 + log(Double($1) + floor) }
        let key: Float = 0.05 + 0.04 * t + 0.09 * u, high: Int = Int(Float(luma.count) * 0.98), top = luma.sorted()[min(high, luma.count - 1)]
        return clamp(min(key / Float(exp(sum / Double(luma.count))), film.headroom / max(top, 1e-4)), 0.25, 64)
    }
    static func meter(f: Frame, film: Film) -> Float {
        if let gain = f.gain { return gain }
        let q = f.small, n = q.count / 3, step = max(1, n / 50000)
        return meter(luma: (0..<n / step).map { let i = $0 * step * 3; return luma(q[i], q[i + 1], q[i + 2]) }, ev: f.ev, film: film)
    }

    /// Lights that filled the sensor were really brighter than recorded. In a finished picture, white is mostly just white.
    @inline(__always) private static func unclip(_ raw: Bool, _ r: Float, _ g: Float, _ b: Float) -> Float {
        let c = clamp((max(r, max(g, b)) - 0.9) * 10, 0, 1); return 1 + (raw ? 4 : 1) * c * c
    }

    static func blur(_ src: Plane<Float>, _ w: Int, _ h: Int, _ sigma: Float) -> Plane<Float> {
        let r = Int((sigma * 3).rounded(.up)); var k = (0...r).map { let d = Float($0) / sigma; return exp(-0.5 * (d * d)) }
        let total = k[0] + 2 * k.dropFirst().reduce(0, +); k = k.map { $0 / total }
        let tmp = Plane<Float>(w * h), out = Plane<Float>(w * h)
        strips(h, 32) { a, b in
            let wide = Plane<Float>(w + 2 * r), mid = wide.p + r                    // a row with its ends repeated
            for y in a..<b { let from = src.p + y * w, to = tmp.p + y * w
                mid.update(from: from, count: w); for i in 0..<r { wide[i] = from[0]; mid[w + i] = from[w - 1] }
                for x in 0..<w { to[x] = mid[x] * k[0] }
                for i in 1..<r + 1 { let s = k[i], left = mid - i, right = mid + i; for x in 0..<w { to[x] += s * (left[x] + right[x]) } }
            }
        }
        strips(h, 32) { a, b in for y in a..<b { let from = tmp.p + y * w, to = out.p + y * w
            for x in 0..<w { to[x] = from[x] * k[0] }
            for i in 1..<r + 1 { let s = k[i], up = tmp.p + max(0, y - i) * w, down = tmp.p + min(h - 1, y + i) * w; for x in 0..<w { to[x] += s * (up[x] + down[x]) } }
        } }
        return out
    }

    /// The slow, spreading processes, worked out at 1/`Q` size.
    private struct Bath {
        let w: Int, h: Int, stock: Stock, px: Float
        /// Halation: light bounced back off the film base into each layer, or nil where there is none.
        let glow: [Plane<Float>?]
        /// Local density of each layer.
        let x: [Plane<Float>]
        init(_ f: Frame, _ film: Film, _ gain: Float, _ light: [Float]?) {
            let w = f.width / Q, h = f.height / Q, stock = Engine.stock(film: film), px = Float(max(f.width, f.height)) / film.frameUm / Float(Q), raw = f.raw, q = f.small
            precondition(light == nil || light!.count == w * h, "The light map is for another frame size")
            // Pixels are read through plain pointers: counting references to a shared object from every thread takes longer than the sums.
            let map = light.map { l in Plane(w * h) { l[$0] } }, lit = map?.p; defer { withExtendedLifetime(map) {} }
            let exposed = q.withUnsafeBufferPointer { q in (0..<3).map { c in let balance = film.balance[c]
                return Plane<Float>(w * h) { let o = $0 * 3; return q[o + c] * unclip(raw, q[o], q[o + 1], q[o + 2]) * gain * (lit?[$0] ?? 1) * balance } } }
            glow = (0..<3).map { c in
                let k = film.halation[c], e = exposed[c]; if k == 0 { return nil }
                let near = blur(e, w, h, max(0.3, 70 * px)), far = blur(e, w, h, max(0.3, 260 * px))
                let g = near; for i in 0..<w * h { g[i] = 0.6 * near[i] + 0.4 * far[i] }
                for i in 0..<w * h { e[i] = (e[i] + k * g[i]) / (1 + k) }
                return g
            }
            let r = exposed[0].p, g = exposed[1].p, b = exposed[2].p
            if let m = film.bw { let m0 = m[0], m1 = m[1], m2 = m[2]; x = [Plane(w * h) { stock.x(0, m0 * r[$0] + m1 * g[$0] + m2 * b[$0]) }] }
            else { x = (0..<3).map { c in let e = exposed[c].p; return Plane(w * h) { stock.x(c, e[$0]) } } }
            withExtendedLifetime(exposed) {}
            self.w = w; self.h = h; self.stock = stock; self.px = px
        }
        /// `x` after developer has diffused about 35um sideways.
        func spent() -> [Plane<Float>] { x.map { blur($0, w, h, max(0.3, 35 * px)) } }
    }

    /// Quick 1/`Q`-size version without grain, for comparing films.
    static func proof(f: Frame, film: Film, gain: Float, light: [Float]? = nil) -> [UInt32] {
        if film == ORIGINAL { return original(f as! PictureFrame, gain, light, Q) }
        let b = Bath(f, film, gain, light), x = b.x.map(\.p), stock = b.stock, r = x[0], g = x.count > 1 ? x[1] : r, u = x.last!, mono = film.bw != nil
        var out = Plane(b.w * b.h) { mono ? stock.mono(r[$0]) : stock.colour(r[$0], g[$0], u[$0], 0, 0, 0) }.array
        withExtendedLifetime(b) {}
        if let t = film.digital?.tape { out.withUnsafeMutableBufferPointer { tape($0.baseAddress!, b.w, b.h, f.rotation, t, f.seed) } }
        return out
    }

    private static let linear: [Float] = (0..<256).map { let v = Float($0) / 255; return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
    /// Where row or column `i` of a big picture falls between two of the `n` in a small copy, `scale` times smaller.
    @inline(__always) private static func between(_ i: Float, _ scale: Float, _ n: Int) -> (Int, Int, Float) {
        let g = clamp((i + 0.5) / scale - 0.5, 0, Float(n) - 1), a = Int(g); return (a, min(a + 1, n - 1), g - Float(a))
    }
    /// A finished picture with only its light changed, taking every `step`th pixel. White stays white.
    private static func original(_ f: PictureFrame, _ gain: Float, _ light: [Float]?, _ step: Int) -> [UInt32] {
        let w = f.width / step, h = f.height / step, gw = f.width / Q, gh = f.height / Q
        precondition(light == nil || light!.count == gw * gh, "The light map is for another frame size")
        return [UInt32](unsafeUninitializedCapacity: w * h) { out, n in
            let out = out; n = w * h
            strips(h, 64) { a, b in f.pixels.withUnsafeBufferPointer { px in linear.withUnsafeBufferPointer { linear in for y in a..<b {
                let (v0, v1, fy) = between(Float(y * step), Float(Q), gh)
                for x in 0..<w {
                    let p = px[y * step * f.width + x * step]; var k = gain / f.gain!
                    if let light {
                        let (u0, u1, fx) = between(Float(x * step), Float(Q), gw)
                        k *= (light[v0 * gw + u0] * (1 - fx) + light[v0 * gw + u1] * fx) * (1 - fy) + (light[v1 * gw + u0] * (1 - fx) + light[v1 * gw + u1] * fx) * fy
                    }
                    func lit(_ shift: UInt32) -> UInt32 { let v: Float = linear[Int(p >> shift & 255)], to: Float = v * k / (1 + v * (k - 1)); return srgb[Int(clamp(to * 65535 + 0.5, 0, 65535))] << shift }
                    out[y * w + x] = k == 1 ? p : 0xff000000 | lit(16) | lit(8) | lit(0)
                }
            } } } }
        }
    }

    /// Colour of a large flat patch, without grain.
    static func patch(film: Film, r: Float, g: Float, b: Float) -> UInt32 {
        let s = stock(film: film), k = film.balance
        if let m = film.bw { return s.mono(s.x(0, m[0] * r + m[1] * g + m[2] * b)) }
        return s.colour(s.x(0, r * k[0]), s.x(1, g * k[1]), s.x(2, b * k[2]), 0, 0, 0)
    }

    /// Dim RAW frames speckle in every colour, which film never does. This finds the colour of each area (light relative to its
    /// brightness) and how far to trust it over single pixels: 0 where the frame is clean, 1 where it's mostly noise.
    private static func calm(_ f: Frame) -> [Plane<Float>]? {
        guard let f = f as? RawFrame, f.ev < 7 else { return nil }
        let w = f.width / Q, h = f.height / Q, noise = f.noise, q = f.small
        let soft = q.withUnsafeBufferPointer { q in (0..<3).map { c in blur(Plane(w * h) { q[$0 * 3 + c] }, w, h, 2) } }
        let s0 = soft[0].p, s1 = soft[1].p, s2 = soft[2].p, y = Plane(w * h) { luma(s0[$0], s1[$0], s2[$0]) }
        let trust = Plane(w * h) { let y = max(1e-6, y[$0]); return clamp((noise[f.step(light: y)] / y - 0.04) * 8, 0, 1) }
        for i in 0..<w * h { s0[i] -= y[i]; s1[i] -= y[i]; s2[i] -= y[i] }
        return soft + [trust]
    }
    @inline(__always) private static func luma(_ r: Float, _ g: Float, _ b: Float) -> Float { 0.2627 * r + 0.678 * g + 0.0593 * b }
    private static func settle(_ rgb: UnsafeMutablePointer<Float>, _ calm: [Plane<Float>], _ w: Int, _ h: Int, _ y0: Int, _ y1: Int, _ across: Across) {
        let gw = w / Q, gh = h / Q, line = Lines(calm, gw, gh), l = line.p, at = across.u.p, share = across.fx.p
        for y in y0..<y1 {
            line.move(to: y)
            for x in 0..<w {
                let k = across.mix(l + 3 * (gw + 1), x); if k == 0 { continue }
                let i = ((y - y0) * w + x) * 3, bright = luma(rgb[i], rgb[i + 1], rgb[i + 2])
                for c in 0..<3 { let u = l + c * (gw + 1) + at[x], fx = share[x]; rgb[i + c] = max(0, rgb[i + c] * (1 - k) + k * (bright + u[0] * (1 - fx) + u[1] * fx)) }
            }
        }
    }

    /// Where each column of a picture falls in its 1/`Q`-size maps.
    private struct Across {
        let u: Plane<Int>, fx: Plane<Float>
        init(_ w: Int) { let gw = w / Q; u = Plane(w) { between(Float($0), Float(Q), gw).0 }; fx = Plane(w) { between(Float($0), Float(Q), gw).2 } }
        @inline(__always) func mix(_ line: UnsafePointer<Float>, _ x: Int) -> Float { let l = line + u[x], f = fx[x]; return l[0] * (1 - f) + l[1] * f }
    }
    /// One row of each of several 1/`Q`-size maps, as seen from a row of the full picture.
    private struct Lines {
        let maps: [Plane<Float>?], w: Int, h: Int, row: Plane<Float>
        var p: UnsafeMutablePointer<Float> { row.p }
        init(_ maps: [Plane<Float>?], _ w: Int, _ h: Int) { self.maps = maps; self.w = w; self.h = h; row = Plane(maps.count * (w + 1)) }
        func move(to y: Int) {
            let (v0, v1, fy) = between(Float(y), Float(Q), h)
            for (i, m) in maps.enumerated() { guard let m else { continue }
                let a = m.p + v0 * w, b = m.p + v1 * w, l = p + i * (w + 1)
                for u in 0..<w { l[u] = a[u] * (1 - fy) + b[u] * fy }
                l[w] = l[w - 1]
            }
        }
    }

    /// Develops a frame to ARGB pixels, in sensor orientation. `light` can give each area more or less exposure, at 1/`Q` size.
    static func develop(f: Frame, film: Film, gain: Float, seed: Int? = nil, light: [Float]? = nil) -> [UInt32] {
        if film == ORIGINAL { return original(f as! PictureFrame, gain, light, 1) }
        let w = f.width, h = f.height, seed = seed ?? f.seed, raw = f.raw
        let bath = Bath(f, film, gain, light), stock = bath.stock, n = stock.layers, glow = bath.glow, spent = bath.spent()
        let crystals = grain(film, film.frameUm / Float(max(w, h))), tiles = crystals.tiles.map(\.p), t0 = tiles[0], t1 = tiles[1], t2 = tiles[2], gw = bath.w, gh = bath.h, across = Across(w), calm = Engine.calm(f)
        // Digital cameras ease off sharpening in the dark, where it would mostly sharpen noise.
        let edge = film.digital != nil && raw ? film.edge * clamp(f.ev / 7, 0.2, 1) : film.edge
        let hal = film.halation, h0 = hal[0], h1 = hal[1], h2 = hal[2], b0 = film.balance[0], b1 = film.balance[1], b2 = film.balance[2], mono = film.bw != nil
        let mix = film.bw ?? [0, 0, 0], m0 = mix[0], m1 = mix[1], m2 = mix[2], N = Grain.N, table = stock.table.p
        let maps = glow + spent + [light.map { l in Plane(gw * gh) { l[$0] } }]
        var out = [UInt32](unsafeUninitializedCapacity: w * h) { out, count in
            let out = out.baseAddress!; count = w * h
            strips(h, 64) { y0, y1 in
                var rgb = f.rows(y0: y0, y1: y1)
                // Each 64x64 block reads the crystal patches from its own random place, so nothing repeats.
                var r = SplittableRandom(Int64(seed) &* 1_000_003 &+ Int64(y0)); let places = Plane<Int>((w / 64 + 1) * n * 3), at = places.p; for i in 0..<places.count { at[i] = Int(r.nextInt()) }
                let lines = Lines(maps, gw, gh), line = lines.p, stride = gw + 1
                let small = Plane<Float>(9), x = small.p, noise = x + 3, e = x + 6; defer { withExtendedLifetime((small, places, lines)) {} }
                rgb.withUnsafeMutableBufferPointer { rgb in let rgb = rgb.baseAddress!
                    if let calm { settle(rgb, calm, w, h, y0, y1, across) }
                    for y in y0..<y1 {
                        lines.move(to: y)
                        for px in 0..<w {
                            let i = ((y - y0) * w + px) * 3; var k = unclip(raw, rgb[i], rgb[i + 1], rgb[i + 2]) * gain
                            if light != nil { k *= across.mix(line + (3 + n) * stride, px) }
                            e[0] = rgb[i] * k * b0; e[1] = rgb[i + 1] * k * b1; e[2] = rgb[i + 2] * k * b2
                            if h0 != 0 { e[0] = (e[0] + h0 * across.mix(line, px)) / (1 + h0) }
                            if h1 != 0 { e[1] = (e[1] + h1 * across.mix(line + stride, px)) / (1 + h1) }
                            if h2 != 0 { e[2] = (e[2] + h2 * across.mix(line + 2 * stride, px)) / (1 + h2) }
                            if mono { e[0] = m0 * e[0] + m1 * e[1] + m2 * e[2] }
                            for c in 0..<n {
                                let t = table + (c * STEPS + slot(e[c])) * 4, l = line + (3 + c) * stride + across.u[px], fx = across.fx[px]
                                // Edge effect: developer worn out by dense areas seeps next door, fresh developer seeps back.
                                x[c] = t[0] + clamp(edge * (t[0] - l[0] * (1 - fx) - l[1] * fx), -0.25, 0.25)
                                let a = at + (px / 64 * n + c) * 3
                                @inline(__always) func bit(_ j: Int, _ tile: UnsafeMutablePointer<Float>) -> Float { t[1 + j] * tile[((y + a[j] >> 16) & (N - 1)) * N + (px + a[j]) & (N - 1)] }
                                noise[c] = 0 + bit(0, t0) + bit(1, t1) + bit(2, t2)
                            }
                            out[y * w + px] = mono ? stock.mono(x[0] + noise[0]) : stock.colour(x[0], x[1], x[2], noise[0], noise[1], noise[2])
                        }
                    }
                }
            }
        }
        withExtendedLifetime(crystals) {}
        if let t = film.digital?.tape { out.withUnsafeMutableBufferPointer { tape($0.baseAddress!, w, h, f.rotation, t, seed) } }
        return out
    }

    /// Average over `r` samples either side, twice, which spreads a point into a triangle.
    private static func smooth(_ a: inout [Float], _ r: Int) { if r > 0 { for _ in 0..<2 {
        let n = a.count, old = a; var s: Float = 0; for i in -r...r { s += old[clamp(i, 0, n - 1)] }
        for i in 0..<n { a[i] = s / Float(2 * r + 1); s += old[min(n - 1, i + r + 1)] - old[max(0, i - r)] }
    } } }
    /// How far to average so that a sharp edge spreads over `d` 720ths of a picture `s` times that size.
    private static func reach(_ d: Float, _ s: Float) -> Int { max(0, nearest(d * s / 1.106 / 2 - 0.5)) }

    /// One line of tape noise, streaky because tape can't change quickly along a line: brightness, then two colours.
    private static func streaks(_ t: Tape, _ s: Float, _ n: Int, _ seed: Int64) -> [[Float]] {
        var rng = SplittableRandom(seed)
        return (0..<3).map { c in
            var a = (0..<n).map { _ in let r = Float((-2 * log(1 - rng.nextDouble())).squareRoot()); return r * Float(cos(2 * .pi * rng.nextDouble())) }
            smooth(&a, reach(c == 0 ? t.soft : t.smear * 0.6, s)); let k = (c == 0 ? t.noise : t.speckle) / Float((a.reduce(0.0) { $0 + Double($1 * $1) } / Double(n)).squareRoot())
            return a.map { $0 * k }
        }
    }
    /// A patch of a film's crystals, or of a tape's noise, for pictures `width` across.
    static func speckles(film: Film, width: Int) -> [[Float]] {
        guard let t = film.digital?.tape else { return Grain(film, film.frameUm / Float(width)).tiles.map(\.array) }
        let s = Float(width) / 720, size = Grain.N, lines = nearest(Float(size) / s), rows = (0..<lines).map { streaks(t, s, size, Int64($0 + 1)) }
        return (0..<3).map { c in (0..<size * size).map { i in
            let v = Float(i / size) / s, k = Int(v), f = v - Float(k); return rows[k % lines][c][i % size] * (1 - f) + rows[(k + 1) % lines][c][i % size] * f
        } }
    }

    /// Records finished pixels to tape and plays them back. Lines run across the picture as it will be seen, so `rotation` matters.
    private static func tape(_ px: UnsafeMutablePointer<UInt32>, _ w: Int, _ h: Int, _ rotation: Int, _ t: Tape, _ seed: Int) {
        let side = rotation % 180 != 0, n = side ? h : w, lines = side ? w : h, s = Float(max(w, h)) / 720
        strips(lines, 32) { l0, l1 in
            var y = [Float](repeating: 0, count: n), u = y, v = y, at = -1, above: [[Float]] = [], below = above
            for l in l0..<l1 {
                let (start, step) = switch rotation { case 90: ((h - 1) * w + l, -w); case 180: ((h - 1 - l) * w + w - 1, -1); case 270: (w - 1 - l, w); default: (l * w, 1) }
                for i in 0..<n { let c = px[start + i * step], r = Float(c >> 16 & 255), g = Float(c >> 8 & 255), b = Float(c & 255)
                    y[i] = 0.299 * r + 0.587 * g + 0.114 * b; u[i] = b - y[i]; v[i] = r - y[i] }
                smooth(&y, reach(t.soft, s)); smooth(&u, reach(t.smear, s)); smooth(&v, reach(t.smear, s))
                let row = Float(l) / s, k = Int(row), f = row - Float(k)
                if k != at { above = k == at + 1 && at >= 0 ? below : streaks(t, s, n, Int64(seed) &* 100_003 &+ Int64(k)); below = streaks(t, s, n, Int64(seed) &* 100_003 &+ Int64(k + 1)); at = k }
                let shift = nearest(t.sway * s * (sin(row * 0.045 + Float(seed % 7)) + 0.25 * (above[0][0] * (1 - f) + below[0][0] * f) / t.noise))
                let late = nearest(t.late * s), out = nearest(t.soft * s)
                for i in 0..<n {
                    let j = clamp(i + shift, 0, n - 1), q = max(0, j - late)
                    let l2 = y[j] + t.ring * (y[j] - (y[max(0, j - out)] + y[min(n - 1, j + out)]) / 2) + above[0][i] * (1 - f) + below[0][i] * f
                    let u2 = u[q] + above[1][i] * (1 - f) + below[1][i] * f, v2 = v[q] + above[2][i] * (1 - f) + below[2][i] * f
                    func code(_ x: Float) -> UInt32 { UInt32(clamp(x + 0.5, 0, 255)) }
                    px[start + i * step] = 0xff000000 | code(l2 + v2) << 16 | code(l2 - 0.1942 * u2 - 0.5094 * v2) << 8 | code(l2 + u2)
                }
            }
        }
    }
}
