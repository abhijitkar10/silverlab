import Foundation

let Q = 4   // slow, blurry effects are computed at 1/4 size

func strips(_ rows: Int, _ size: Int, _ work: (Int, Int) -> Void) {
    #if os(WASI)
    for a in stride(from: 0, to: rows, by: size) { work(a, min(rows, a + size)) }          // a web page's worker has one thread
    #else
    DispatchQueue.concurrentPerform(iterations: (rows + size - 1) / size) { work($0 * size, min(rows, ($0 + 1) * size)) }
    #endif
}

/// Not a number becomes `lo`, so the answer is always safe to turn into an Int.
@inline(__always) func clamp(_ v: Float, _ lo: Float, _ hi: Float) -> Float { min(max(lo, v), hi) }
@inline(__always) func clamp(_ v: Int, _ lo: Int, _ hi: Int) -> Int { min(max(lo, v), hi) }
/// Halves go up, as in Kotlin.
func nearest(_ v: Float) -> Int { Int((Double(v) + 0.5).rounded(.down)) }
func mean(_ v: [Float]) -> Double { v.reduce(0.0) { $0 + Double($1) } / Double(v.count) }

/// Numbers in memory that stays put, so that many threads can fill and read them without the checks an array makes.
final class Plane<T: ExpressibleByIntegerLiteral> {
    let p: UnsafeMutablePointer<T>, count: Int
    init(_ count: Int) { self.count = count; p = .allocate(capacity: max(1, count)); p.initialize(repeating: 0, count: count) }
    /// Filled by several threads at once.
    convenience init(_ count: Int, _ value: (Int) -> T) { self.init(count); strips(count, 1 << 14) { a, b in for i in a..<b { p[i] = value(i) } } }
    deinit { p.deallocate() }
    @inline(__always) subscript(i: Int) -> T { get { p[i] } set { p[i] = newValue } }
    var array: [T] { Array(UnsafeBufferPointer(start: p, count: count)) }
}

/// Something worked out the first time it's needed, safely from any thread.
final class Once<T> {
    private let lock = NSLock(); private var value: T?
    func get(_ make: () -> T) -> T { lock.withLock { if let value { return value }; let v = make(); value = v; return v } }
}

/// Scene brightness from the camera settings, in stops (EV at ISO 100).
func brightness(aperture: Double, seconds: Double, iso: Double) -> Float { Float(log2(aperture * aperture / seconds * 100 / iso)) }

/// A scene to develop, as linear Rec.2020 light where 1 is the brightest the camera could record.
class Frame {
    let width: Int, height: Int, ev: Float, rotation: Int
    /// Whether this is what the sensor saw, not a finished picture.
    let raw: Bool
    /// Exposure for frames that shouldn't be metered.
    let gain: Float?
    /// Picks the grain. Fixed per photo, so changing film or exposure doesn't reshuffle it.
    var seed = Int(Int32.random(in: .min ... .max))
    /// Camera details to keep with the photo, by Exif name.
    var exif: [String: String] = [:]
    private let shrunk = Once<[Float]>()

    init(width: Int, height: Int, ev: Float, rotation: Int, raw: Bool, gain: Float? = nil) {
        self.width = width; self.height = height; self.ev = ev; self.rotation = rotation; self.raw = raw; self.gain = gain
    }

    /// Interleaved RGB for rows `y0` until `y1`.
    func rows(y0: Int, y1: Int) -> [Float] { fatalError("every frame has its own") }

    /// The whole frame at 1/`Q` size, interleaved.
    var small: [Float] { shrunk.get(shrink) }

    fileprivate func shrink() -> [Float] {
        let w = width / Q, h = height / Q
        return [Float](unsafeUninitializedCapacity: w * h * 3) { out, n in
            let out = out; n = w * h * 3; out.initialize(repeating: 0)
            strips(h, 16) { a, b in
                rows(y0: a * Q, y1: b * Q).withUnsafeBufferPointer { src in
                    for y in 0..<(b - a) * Q { for x in 0..<w * Q { for c in 0..<3 {
                        out[((y / Q + a) * w + x / Q) * 3 + c] += src[(y * width + x) * 3 + c] / Float(Q * Q)
                    } } }
                }
            }
        }
    }
}

/// `f` shrunk to `Film.width` and blurred by `Film.soft`, as light reaches small film or a small sensor.
final class SoftFrame: Frame {
    private let planes: [Plane<Float>]
    init(f: Frame, film: Film) {
        let scale = min(1, Float(film.width) / Float(max(f.width, f.height))), width = nearest(Float(f.width) * scale), height = nearest(Float(f.height) * scale)
        let big = max(f.width, f.height) >= 2000            // big frames have detail to spare, so their quarter-size copy will do
        let sw = big ? f.width / Q : f.width, sh = big ? f.height / Q : f.height
        planes = (big ? f.small : f.rows(y0: 0, y1: f.height)).withUnsafeBufferPointer { src in (0..<3).map { c in
            let out = Plane<Float>(width * height)
            strips(height, 32) { y0, y1 in for y in y0..<y1 {
                let v = clamp((Float(y) + 0.5) * Float(sh) / Float(height) - 0.5, 0, Float(sh) - 1), a = Int(v), b = min(a + 1, sh - 1), fy = v - Float(a)
                for x in 0..<width {
                    let u = clamp((Float(x) + 0.5) * Float(sw) / Float(width) - 0.5, 0, Float(sw) - 1), l = Int(u), r = min(l + 1, sw - 1), fx = u - Float(l)
                    func at(_ row: Int) -> Float { src[(row * sw + l) * 3 + c] * (1 - fx) + src[(row * sw + r) * 3 + c] * fx }
                    out[y * width + x] = at(a) * (1 - fy) + at(b) * fy
                }
            } }
            return Engine.blur(out, width, height, max(0.3, film.soft / 2.56 * Float(max(width, height)) / 720))      // an edge spreads over 2.56 sigma
        } }
        super.init(width: width, height: height, ev: f.ev, rotation: f.rotation, raw: f.raw)
        seed = f.seed
    }
    override func rows(y0: Int, y1: Int) -> [Float] {
        let n = (y1 - y0) * width, r = planes[0].p + y0 * width, g = planes[1].p + y0 * width, b = planes[2].p + y0 * width
        return [Float](unsafeUninitializedCapacity: n * 3) { out, count in
            for i in 0..<n { out[i * 3] = r[i]; out[i * 3 + 1] = g[i]; out[i * 3 + 2] = b[i] }
            count = n * 3
        }
    }
}

/// An ordinary finished picture. The phone already added contrast, so some is taken back out first.
final class PictureFrame: Frame {
    let pixels: [UInt32]
    /// The film and exposure Silverlab already gave it, or nil if another camera made it.
    var about: String?
    init(pixels: [UInt32], width: Int, height: Int) {
        precondition(pixels.count == width * height, "A picture needs exactly width x height pixels")
        self.pixels = pixels
        super.init(width: width, height: height, ev: 9, rotation: 0, raw: false, gain: 0.75)      // already exposed: leaves middle grey where it was
    }
    override func rows(y0: Int, y1: Int) -> [Float] {
        let n = (y1 - y0) * width, from = y0 * width
        return pixels.withUnsafeBufferPointer { px in PictureFrame.LINEAR.withUnsafeBufferPointer { lin in
            [Float](unsafeUninitializedCapacity: n * 3) { out, count in
                for i in 0..<n {
                    let p = px[from + i], r = lin[Int(p >> 16 & 255)], g = lin[Int(p >> 8 & 255)], b = lin[Int(p & 255)]
                    out[i * 3] = 0.6274 * r + 0.3293 * g + 0.0433 * b
                    out[i * 3 + 1] = 0.0691 * r + 0.9195 * g + 0.0114 * b
                    out[i * 3 + 2] = 0.0164 * r + 0.0880 * g + 0.8956 * b
                }
                count = n * 3
            }
        } }
    }
    private static let LINEAR: [Float] = (0..<256).map { let v = Float($0) / 255; return pow(v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4), 0.8) }
}

/// A RAW photo the phone merged from several shots, with all three colours at every pixel. The numbers mean the same as in `RawFrame`.
final class FullFrame: Frame {
    let data: [UInt16], black: [Float], white: Float, gains: [Float], matrix: [Float]
    init(data: [UInt16], width: Int, height: Int, black: [Float], white: Float, gains: [Float], matrix: [Float], ev: Float, rotation: Int) {
        precondition(data.count == width * height * 3, "A merged RAW frame needs exactly width x height x 3 numbers")
        self.data = data; self.black = black; self.white = white; self.gains = gains; self.matrix = matrix
        super.init(width: width, height: height, ev: ev, rotation: rotation, raw: true)
    }
    override func rows(y0: Int, y1: Int) -> [Float] {
        let n = (y1 - y0) * width, from = y0 * width * 3, m = matrix, k = (0..<3).map { gains[$0] / (white - black[$0]) }
        let m0 = m[0], m1 = m[1], m2 = m[2], m3 = m[3], m4 = m[4], m5 = m[5], m6 = m[6], m7 = m[7], m8 = m[8], k0 = k[0], k1 = k[1], k2 = k[2], b0 = black[0], b1 = black[1], b2 = black[2]
        return data.withUnsafeBufferPointer { data in [Float](unsafeUninitializedCapacity: n * 3) { out, count in
            let d = data.baseAddress! + from, o = out.baseAddress!; count = n * 3
            for i in 0..<n {
                let r = min((Float(d[i * 3]) - b0) * k0, 1), g = min((Float(d[i * 3 + 1]) - b1) * k1, 1), b = min((Float(d[i * 3 + 2]) - b2) * k2, 1)
                o[i * 3] = max(0, m0 * r + m1 * g + m2 * b); o[i * 3 + 1] = max(0, m3 * r + m4 * g + m5 * b); o[i * 3 + 2] = max(0, m6 * r + m7 * g + m8 * b)
            }
        } }
    }
    /// A frame with our own white balance, as `RawFrame.balanced`.
    static func balanced(data: [UInt16], width: Int, height: Int, black: [Float], white: Float, eye: Eye, ev: Float, rotation: Int) -> FullFrame {
        var grid = [Float](repeating: 0, count: 48 * 36 * 3); let bw = width / 48, bh = height / 36, skip = max(1, bw / 10)
        for i in 0..<48 * 36 { var n: Float = 0
            for y in stride(from: 0, to: bh, by: skip) { for x in stride(from: 0, to: bw, by: skip) { n += 1; let at = ((i / 48 * bh + y) * width + i % 48 * bw + x) * 3
                for c in 0..<3 { grid[i * 3 + c] += (Float(data[at + c]) - black[c]) / (white - black[c]) } } }
            for c in 0..<3 { grid[i * 3 + c] /= n }
        }
        let grey = White.estimate(grid: grid, ev: ev, eye: eye)
        return FullFrame(data: data, width: width, height: height, black: black, white: white, gains: RawFrame.gains(neutral: grey), matrix: eye.matrix(neutral: grey), ev: ev, rotation: rotation)
    }
}

/// One RAW sensor frame. `gains` white-balance it; `matrix` takes balanced camera RGB to linear Rec.2020.
final class RawFrame: Frame {
    let data: [UInt16], cfa: Int, black: [Float], white: Float, gains: [Float], matrix: [Float]
    private let mosaic: [Int], shadow = Once<[Float]>(), grain = Once<[Float]>()

    init(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float, gains: [Float], matrix: [Float], ev: Float, rotation: Int) {
        precondition(data.count == width * height, "A RAW frame needs exactly width x height numbers")
        self.data = data; self.cfa = cfa; self.black = black; self.white = white; self.gains = gains; self.matrix = matrix; mosaic = RawFrame.MOSAIC[cfa]
        super.init(width: width, height: height, ev: ev, rotation: rotation, raw: true)
    }

    /**
     Some phones take black off before handing RAW over and cut whatever falls below it to 0. Only the bright half of the noise is
     left in deep shadow, which white balance then turns purple. Where about half the pixels are 0, the lost half mirrors the half
     that's left, so this is what a 0 most likely was, per mosaic position.
     */
    var under: [Float] { shadow.get { data.withUnsafeBufferPointer { data in
        (0..<4).map { s in
            if black[s] > 0 { return 0 }
            var sum = 0.0, n = 0
            for by in stride(from: 0, to: height / 16, by: 2) { for bx in stride(from: 0, to: width / 16, by: 2) {
                var zeros = 0, t = 0
                for y in 0..<8 { for x in 0..<8 { let v = Int(data[((by * 8 + y) * 2 + s / 2) * width + (bx * 8 + x) * 2 + s % 2]); if v == 0 { zeros += 1 } else { t += v } } }
                if 23...41 ~= zeros { sum += Double(t); n += 64 - zeros }
            } }
            return n < 200 ? 0 : Float(-sum / Double(n))
        }
    } } }

    /// How to turn sensor numbers into light above black, per mosaic position: what 0 stands for, black, and how far white is above it.
    /// Light can be slightly negative, so that noise averages out to nothing.
    private struct Level {
        let nought: Float, black: Float, span: Float
        @inline(__always) func callAsFunction(_ v: UInt16) -> Float { (v == 0 ? nought : Float(v) - black) / span }
    }
    private var levels: [Level] { let under = under; return (0..<4).map { Level(nought: under[$0] - black[$0], black: black[$0], span: white - black[$0]) } }

    /**
     How noisy a green pixel is, for 16 steps of brightness (evenly spaced in square root). The two greens of a mosaic cell see
     almost the same light, so what sets them apart is noise.
     */
    var noise: [Float] { grain.get {
        let g = mosaic.firstIndex(of: 1)!, one = levels[g], two = levels[3 - g]; var d = [[Float]](repeating: [], count: 16)
        for y in stride(from: 0, to: height / 2, by: 3) { for x in stride(from: 0, to: width / 2, by: 5) {
            let a = one(data[(y * 2 + g / 2) * width + x * 2 + g % 2]), b = two(data[(y * 2 + 1 - g / 2) * width + x * 2 + 1 - g % 2])
            d[step(light: (a + b) / 2)].append(abs(a - b))
        } }
        var last: Float = 0
        return d.map { if $0.count > 100 { last = $0.sorted()[$0.count / 2] * 1.05 }; return last }      // median gap to standard deviation
    } }
    @inline(__always) func step(light: Float) -> Int { Int(clamp(max(0, light).squareRoot() * 15.99, 0, 15)) }

    override func shrink() -> [Float] {
        let w = width / Q, h = height / Q, m = matrix, width = width, levels = levels, mosaic = mosaic, gains = gains
        return data.withUnsafeBufferPointer { data in [Float](unsafeUninitializedCapacity: w * h * 3) { out, n in
            let out = out; n = w * h * 3
            strips(h, 32) { y0, y1 in
                // One row of cells at a time, and one mosaic position after another, so that the chip can do several at once.
                let sum = Plane<Float>(w * 3)
                for y in y0..<y1 {
                    sum.p.update(repeating: 0, count: w * 3)
                    for j in 0..<Q { for i in 0..<2 {
                        let s = (j & 1) * 2 + i, ch = mosaic[s], level = levels[s], gain = gains[ch], share: Float = ch == 1 ? 8 : 4
                        let row = data.baseAddress! + (y * Q + j) * width + i, c = sum.p + ch * w
                        for x in 0..<w { c[x] = c[x] + min(level(row[x * Q]) * gain, 1) / share + min(level(row[x * Q + 2]) * gain, 1) / share }
                    } }
                    for x in 0..<w { let r = sum[x], g = sum[w + x], b = sum[2 * w + x]
                        for k in 0..<3 { out[(y * w + x) * 3 + k] = max(0, m[k * 3] * r + m[k * 3 + 1] * g + m[k * 3 + 2] * b) } }
                }
            }
        } }
    }

    /// Malvar-He-Cutler demosaic of a white-balanced strip.
    override func rows(y0: Int, y1: Int) -> [Float] {
        let w = width, h = height, bw = w + 4, levels = levels, buffer = Plane<Float>(bw * (y1 - y0 + 4)), b = buffer.p   // 2-pixel mirrored border
        data.withUnsafeBufferPointer { data in
            for y in y0 - 2..<y1 + 2 {
                let sy = y < 0 ? -y : y >= h ? 2 * h - 2 - y : y, row = data.baseAddress! + sy * w, to = b + (y - y0 + 2) * bw + 2
                for i in 0..<2 { let s = (sy & 1) * 2 + i, level = levels[s], gain = gains[mosaic[s]]
                    for x in 0..<(w + 1 - i) / 2 { to[x * 2 + i] = min(level(row[x * 2 + i]) * gain, 1) } }
                to[-1] = to[1]; to[-2] = to[2]; to[w] = to[w - 2]; to[w + 1] = to[w - 3]
            }
        }
        let m = matrix, m0 = m[0], m1 = m[1], m2 = m[2], m3 = m[3], m4 = m[4], m5 = m[5], m6 = m[6], m7 = m[7], m8 = m[8]
        return [Float](unsafeUninitializedCapacity: (y1 - y0) * w * 3) { out, n in
            n = (y1 - y0) * w * 3
            for y in y0..<y1 {
                let row = b + (y - y0 + 2) * bw + 2, to = out.baseAddress! + (y - y0) * w * 3
                let first = mosaic[(y & 1) * 2] == 1 ? 1 : 0                 // where this row's own colour starts
                let red = mosaic[(y & 1) * 2 + first] == 0
                @inline(__always) func put(_ x: Int, _ own: Float, _ green: Float, _ other: Float) {
                    let r = min(red ? own : other, 1), g = min(green, 1), bl = min(red ? other : own, 1), o = to + x * 3
                    o[0] = max(0, m0 * r + m1 * g + m2 * bl)
                    o[1] = max(0, m3 * r + m4 * g + m5 * bl)
                    o[2] = max(0, m6 * r + m7 * g + m8 * bl)
                }
                for i in 0..<(w + 1 - first) / 2 { let x = i * 2 + first, p = row + x, c = p[0]
                    let far = p[-2] + p[2], vfar = p[-2 * bw] + p[2 * bw], diag = p[-bw - 1] + p[-bw + 1] + p[bw - 1] + p[bw + 1]
                    put(x, c, (4 * c + 2 * (p[-1] + p[1] + (p[-bw] + p[bw])) - far - vfar) / 8, (6 * c + 2 * diag - 1.5 * (far + vfar)) / 8)
                }
                for i in 0..<(w + first) / 2 { let x = i * 2 + 1 - first, p = row + x, c = p[0]
                    let far = p[-2] + p[2], vfar = p[-2 * bw] + p[2 * bw], diag = p[-bw - 1] + p[-bw + 1] + p[bw - 1] + p[bw + 1]
                    put(x, (5 * c + 4 * (p[-1] + p[1]) - far - diag + 0.5 * vfar) / 8, c, (5 * c + 4 * (p[-bw] + p[bw]) - vfar - diag + 0.5 * far) / 8)
                }
            }
        }
    }

    /// Colour (0 red, 1 green, 2 blue) of each pixel in the 2x2 mosaic: RGGB, GRBG, GBRG, BGGR.
    static let MOSAIC = [[0, 1, 1, 2], [1, 0, 2, 1], [1, 2, 0, 1], [2, 1, 1, 0]]

    // Bradford-adapted D50 XYZ -> D65 -> linear Rec.2020
    private static let XYZ_D50_TO_REC2020: [Float] = [1.6473, -0.3936, -0.2360, -0.6826, 1.6476, 0.0128, 0.0297, -0.0629, 1.2531]
    private static let D65_TO_D50: [Float] = [1.0479, 0.0229, -0.0502, 0.0296, 0.9905, -0.0171, -0.0092, 0.0151, 0.7517]

    static func times(a: [Float], b: [Float]) -> [Float] { (0..<9).map { let r = $0 / 3 * 3, c = $0 % 3; return a[r] * b[c] + a[r + 1] * b[c + 3] + a[r + 2] * b[c + 6] } }
    private static func inverse(_ m: [Float]) -> [Float] {
        func minor(_ r: Int, _ c: Int) -> Float { m[(r + 1) % 3 * 3 + (c + 1) % 3] * m[(r + 2) % 3 * 3 + (c + 2) % 3] - m[(r + 1) % 3 * 3 + (c + 2) % 3] * m[(r + 2) % 3 * 3 + (c + 1) % 3] }
        let parts: [Double] = (0..<3).map { c in Double(m[c] * minor(0, c)) }, det = Float(parts.reduce(0, +))
        return (0..<9).map { minor($0 % 3, $0 / 3) / det }
    }
    /// Forward matrices are optional; the daylight one can be worked out from the colour matrix.
    private static func forward(_ colour: [Float]) -> [Float] {
        let m = times(a: D65_TO_D50, b: inverse(colour))
        return (0..<9).map { (i: Int) -> Float in
            let c = i % 3 * 3, x: Float = colour[c] * 0.9505, z: Float = colour[c + 2] * 1.089
            return m[i] * (x + colour[c + 1] + z)
        }
    }

    /**
     Balanced camera RGB -> linear Rec.2020, blending the daylight (D65) and tungsten (A) calibrations by how warm the light was, as
     the DNG spec does. `neutral` is what grey looks like to the camera and `light1` the Exif code of the first calibration's lamp.
     */
    static func colour(neutral: [Float], light1: Int, dayForward: [Float]?, warmForward: [Float]?, dayColour: [Float]?, warmColour: [Float]?) -> [Float] {
        if light1 == 17, let warmColour {      // tungsten listed first
            return colour(neutral: neutral, light1: 21, dayForward: warmForward, warmForward: dayForward, dayColour: warmColour, warmColour: dayColour)
        }
        var fwd = dayForward ?? forward(dayColour!)
        if let warmForward, let dayColour, let warmColour {
            func ratio(_ m: [Float], _ x: Float, _ z: Float) -> Float { log((m[0] * x + m[1] + m[2] * z) / (m[6] * x + m[7] + m[8] * z)) }
            let day = ratio(dayColour, 0.9505, 1.089), warm = ratio(warmColour, 1.0985, 0.3558), k = (log(neutral[0] / neutral[2]) - warm) / (day - warm)
            let t = k.isNaN ? 1 : clamp(k, 0, 1)
            fwd = (0..<9).map { fwd[$0] * t + warmForward[$0] * (1 - t) }
        }
        return times(a: XYZ_D50_TO_REC2020, b: fwd)
    }

    /// A frame with our own white balance, judged from the picture itself.
    static func balanced(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float, eye: Eye, ev: Float, rotation: Int) -> RawFrame {
        let n = White.estimate(grid: grid(data: data, width: width, height: height, cfa: cfa, black: black, white: white), ev: ev, eye: eye)
        return RawFrame(data: data, width: width, height: height, cfa: cfa, black: black, white: white, gains: gains(neutral: n), matrix: eye.matrix(neutral: n), ev: ev, rotation: rotation)
    }
    /// A 48 x 36 picture in the camera's own RGB, for judging its light.
    static func grid(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float) -> [Float] {
        var out = [Float](repeating: 0, count: 48 * 36 * 3); let bw = width / 96, bh = height / 72, mosaic = MOSAIC[cfa], skip = max(1, bw / 10)
        for i in 0..<48 * 36 { var n: Float = 0
            for y in stride(from: 0, to: bh, by: skip) { for x in stride(from: 0, to: bw, by: skip) { n += 1; let at = ((i / 48 * bh + y) * width + i % 48 * bw + x) * 2
                for s in 0..<4 { out[i * 3 + mosaic[s]] += (Float(data[at + s / 2 * width + s % 2]) - black[s]) / (white - black[s]) / (mosaic[s] == 1 ? 2 : 1) } } }
            for c in 0..<3 { out[i * 3 + c] /= n }
        }
        return out
    }

    /// Gains from the neutral point, scaled so the strongest channel keeps gain 1 and clipped lights stay white.
    static func gains(neutral: [Float]) -> [Float] { neutral.map { neutral.max()! / max($0, 1e-3) } }
}
