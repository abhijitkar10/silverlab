import Foundation

/// How a very wide lens bends straight lines, which an iPhone writes next to its RAW and leaves for the reader to undo: opcodes 1 and 14 in list 3 of a DNG file. `Dng` does the rest of that list.
struct Lens {
    private(set) var warp: [Double] = []
    private var inverse = false, middle = (0.5, 0.5)

    init(dng: Data) { dng.withUnsafeBytes { try? read($0) } }

    private struct Short: Error {}
    private mutating func read(_ b: UnsafeRawBufferPointer) throws {
        func number<T: FixedWidthInteger>(_ at: Int, _ little: Bool, _: T.Type) throws -> T {
            guard at >= 0 && at <= b.count - MemoryLayout<T>.size else { throw Short() }
            let v = b.loadUnaligned(fromByteOffset: at, as: T.self); return little ? T(littleEndian: v) : T(bigEndian: v)
        }
        guard b.count > 8 else { return }; let little = b[0] == 0x49
        func short(_ at: Int) throws -> Int { Int(try number(at, little, UInt16.self)) }
        func whole(_ v: UInt32) throws -> Int { guard v < 1 << 29 else { throw Short() }; return Int(v) }          // browsers count in 32 bits
        func long(_ at: Int) throws -> Int { try whole(try number(at, little, UInt32.self)) }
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
        func int(_ at: Int) throws -> Int { try whole(try number(at, false, UInt32.self)) }
        func doubles(_ at: Int, _ n: Int) throws -> [Double] { try (0..<n).map { let v = Double(bitPattern: try number(at + $0 * 8, false, UInt64.self)); guard v.isFinite else { throw Short() }; return v } }
        let count = try int(at); at += 4
        for _ in 0..<min(count, 64) {
            let id = try int(at), p = at + 16; at = p + (try int(at + 12))
            // ponytail: every colour bends like the first one. Use one set per colour if fringes show at the edges.
            if id == 1 { let n = try int(p), k = try doubles(p + 4, 4), c = try doubles(p + 4 + n * 48, 2); warp = [k[0], 0, k[1], 0, k[2], 0, k[3]]; middle = (c[0], c[1]) }
            if id == 14 { let n = try int(p), k = try doubles(p + 4, 15), c = try doubles(p + 4 + n * 152, 2); warp = k; middle = (c[0], c[1]); inverse = try int(p + 4 + n * 152 + 16) != 0 }
        }
    }

    /// Where a point of the picture with straight lines, 0 to 1 from the top left of `w` x `h`, is on the sensor.
    func bend(_ x: Float, _ y: Float, _ w: Float, _ h: Float) -> (Float, Float) {
        if warp.isEmpty { return (x, y) }
        let cx = Float(middle.0), cy = Float(middle.1), far = hypot(max(cx, 1 - cx) * w, max(cy, 1 - cy) * h), r = min(hypot((x - cx) * w, (y - cy) * h) / far, 1)
        var k: Float = 0; for v in warp.reversed() { k = k * r + Float(v) }
        if inverse { k = 1 / k }; return k.isFinite ? (cx + (x - cx) * k, cy + (y - cy) * k) : (x, y)
    }
}

/// A picture moved so that each point, 0 to 1 from the top left, comes from where `bend` says.
/// ponytail: this bends the finished photo, so a camcorder's scan lines curve with it. Bend the scene before the look if that shows.
func straight(_ px: [UInt32], _ w: Int, _ h: Int, bend: (Float, Float) -> (Float, Float)) -> [UInt32] {
    var flat = px
    // Worked out on a 64 x 48 grid, and in straight steps between.
    let spots = (0..<65 * 49).map { i in let p = bend(Float(i % 65) / 64, Float(i / 65) / 48); return SIMD2(p.0 * Float(w) - 0.5, p.1 * Float(h) - 0.5) }
    px.withUnsafeBufferPointer { px in flat.withUnsafeMutableBufferPointer { out in let px = px.baseAddress!, out = out.baseAddress!
        func part(_ v: UInt32) -> SIMD3<Float> { SIMD3(Float(v >> 16 & 255), Float(v >> 8 & 255), Float(v & 255)) }
        strips(h, 32) { y0, y1 in for y in y0..<y1 { let gy = (Float(y) + 0.5) / Float(h) * 48, j = min(Int(gy), 47), fy = gy - Float(j)
            for x in 0..<w { let gx = (Float(x) + 0.5) / Float(w) * 64, i = min(Int(gx), 63), fx = gx - Float(i), k = j * 65 + i
                let p = (spots[k] * (1 - fx) + spots[k + 1] * fx) * (1 - fy) + (spots[k + 65] * (1 - fx) + spots[k + 66] * fx) * fy
                let sx = clamp(p.x, 0, Float(w - 1)), sy = clamp(p.y, 0, Float(h - 1)), a = min(Int(sx), w - 2), b = min(Int(sy), h - 2), u = sx - Float(a), v = sy - Float(b), at = b * w + a
                let c = (part(px[at]) * (1 - u) + part(px[at + 1]) * u) * (1 - v) + (part(px[at + w]) * (1 - u) + part(px[at + w + 1]) * u) * v + 0.5
                out[y * w + x] = 0xff000000 | UInt32(c.x) << 16 | UInt32(c.y) << 8 | UInt32(c.z)
            }
        } }
    } }
    return flat
}
