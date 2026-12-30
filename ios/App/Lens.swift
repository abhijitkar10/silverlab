import Foundation

/**
 What an iPhone writes next to its RAW about the lens, and leaves for the reader to do: how much darker the corners are (up to two stops), and
 how a very wide lens bends straight lines. These are opcodes 3, 1 and 14 in list 3 of a DNG file, which `Dng` skips.
 */
struct Lens {
    private(set) var shade: [Double] = [], warp: [Double] = []
    private var inverse = false, dark = (0.5, 0.5), middle = (0.5, 0.5)

    init(dng: Data) { dng.withUnsafeBytes { try? read($0) } }

    private struct Short: Error {}
    private mutating func read(_ b: UnsafeRawBufferPointer) throws {
        func number<T: FixedWidthInteger>(_ at: Int, _ little: Bool, _: T.Type) throws -> T {
            guard at >= 0 && at + MemoryLayout<T>.size <= b.count else { throw Short() }
            let v = b.loadUnaligned(fromByteOffset: at, as: T.self); return little ? T(littleEndian: v) : T(bigEndian: v)
        }
        guard b.count > 8 else { return }; let little = b[0] == 0x49
        func short(_ at: Int) throws -> Int { Int(try number(at, little, UInt16.self)) }
        func long(_ at: Int) throws -> Int { Int(try number(at, little, UInt32.self)) }
        var folders = [try long(4)], list: Int?
        while let at = folders.popLast(), list == nil {
            for i in 0..<(try short(at)) { let p = at + 2 + i * 12, n = try long(p + 4)
                switch try short(p) {
                case 330: if n == 1 { folders.append(try long(p + 8)) } else { for k in 0..<min(n, 8) { folders.append(try long(try long(p + 8) + k * 4)) } }
                case 51022: list = try long(p + 8)
                default: break
                }
            }
        }
        // The list itself is always big-endian: how many, then for each its number, version, flags and length.
        guard var at = list else { return }
        func int(_ at: Int) throws -> Int { Int(try number(at, false, UInt32.self)) }
        func doubles(_ at: Int, _ n: Int) throws -> [Double] { try (0..<n).map { let v = Double(bitPattern: try number(at + $0 * 8, false, UInt64.self)); guard v.isFinite else { throw Short() }; return v } }
        let count = try int(at); at += 4
        for _ in 0..<min(count, 64) {
            let id = try int(at), p = at + 16; at = p + (try int(at + 12))
            if id == 3 { let v = try doubles(p, 7); shade = Array(v[0..<5]); dark = (v[5], v[6]) }
            // ponytail: every colour bends like the first one. Use one set per colour if fringes show at the edges.
            if id == 1 { let n = try int(p), k = try doubles(p + 4, 4), c = try doubles(p + 4 + n * 48, 2); warp = [k[0], 0, k[1], 0, k[2], 0, k[3]]; middle = (c[0], c[1]) }
            if id == 14 { let n = try int(p), k = try doubles(p + 4, 15), c = try doubles(p + 4 + n * 152, 2); warp = k; middle = (c[0], c[1]); inverse = try int(p + 4 + n * 152 + 16) != 0 }
        }
    }

    /// `f` with its corners as bright as its middle, and white where the sensor really stopped counting.
    func even(_ f: Frame) -> Frame {
        guard let f = f as? RawFrame else { return f }      // a merged RAW is even already
        let w = f.width, h = f.height, white = Self.full(f), k = shade.map { Float($0) }
        if k.isEmpty && white == f.white { return f }
        let cx = Float(dark.0) * Float(w), cy = Float(dark.1) * Float(h), far = hypot(max(cx, Float(w) - cx), max(cy, Float(h) - cy)); var data = f.data
        if !k.isEmpty { data.withUnsafeMutableBufferPointer { d in let d = d.baseAddress!
            strips(h, 32) { y0, y1 in for y in y0..<y1 { let dy = (Float(y) + 0.5 - cy) / far
                for x in 0..<w { let dx = (Float(x) + 0.5 - cx) / far, r = dx * dx + dy * dy, black = f.black[y % 2 * 2 + x % 2]
                    let gain = 1 + r * (k[0] + r * (k[1] + r * (k[2] + r * (k[3] + r * k[4])))), i = y * w + x
                    d[i] = UInt16(min(max((Float(d[i]) - black) * gain + black + 0.5, 0), white))
                }
            } }
        } }
        let new = RawFrame(data: data, width: w, height: h, cfa: f.cfa, black: f.black, white: white, gains: f.gains, matrix: f.matrix, ev: f.ev, rotation: f.rotation)
        new.exif = f.exif; new.seed = f.seed; return new
    }

    /**
     The number an overexposed pixel really gets. iPhones promise 4095 but some stop near 3570, and bright skies would turn pink.
     Overexposed pixels pile up on one number, with next to nothing above it.
     */
    static func full(_ f: RawFrame) -> Float {
        var count = [Int](repeating: 0, count: 65536); for i in stride(from: 0, to: f.data.count, by: 7) { count[Int(f.data[i])] += 1 }
        let from = Int(f.black[0] + (f.white - f.black[0]) * 0.75); guard from < Int(f.white) else { return f.white }
        let top = (from...Int(f.white)).max { count[$0] < count[$1] }!, above = count[(top + 1)...].reduce(0, +)
        return count[top] > f.data.count / 7 / 2000 && above < count[top] / 4 ? Float(top) : f.white
    }

    /// Where a point of the picture with straight lines, 0 to 1 from the top left of `w` x `h`, is on the sensor.
    func bend(_ x: Float, _ y: Float, _ w: Float, _ h: Float) -> (Float, Float) {
        if warp.isEmpty { return (x, y) }
        let cx = Float(middle.0), cy = Float(middle.1), far = hypot(max(cx, 1 - cx) * w, max(cy, 1 - cy) * h), r = min(hypot((x - cx) * w, (y - cy) * h) / far, 1)
        var k: Float = 0; for v in warp.reversed() { k = k * r + Float(v) }
        if inverse { k = 1 / k }; return k.isFinite ? (cx + (x - cx) * k, cy + (y - cy) * k) : (x, y)
    }
}
