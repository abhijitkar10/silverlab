import Foundation

/// Undoes the lossless JPEG most phones pack RAW files with (ITU T.81, process 14). It has nothing to do with ordinary JPEG photos.
struct Ljpeg {
    private let file: UnsafeRawBufferPointer
    private var at = 0, bits: UInt64 = 0, have = 0, broken = false
    private func u8(_ i: Int) throws -> Int { guard i >= 0 && i < file.count else { throw Damaged() }; return Int(file[i]) }
    private func u16(_ i: Int) throws -> Int { try u8(i) << 8 | u8(i + 1) }

    private static let FAST = 11
    /// Which bit pattern stands for which size of step. Codes up to `FAST` bits are looked up in one go.
    private struct Codes {
        let fast = Plane<Int>(1 << FAST), end = Plane<Int>(18), shift = Plane<Int>(18), sizes: Plane<Int>
        init(_ counts: [Int], _ sizes: [Int]) throws {
            var code = 0, k = 0; self.sizes = Plane(sizes.count) { sizes[$0] }; end[17] = .max
            for len in 1...16 { shift[len] = k - code
                if code + counts[len - 1] > 1 << len { throw Damaged() }
                for _ in 0..<counts[len - 1] { if len <= FAST { for i in 0..<1 << (FAST - len) { fast[code << (FAST - len) + i] = len << 8 | sizes[k] } }; code += 1; k += 1 }
                end[len] = code << (16 - len); code <<= 1 }
        }
    }

    private mutating func fill() { while have <= 48 {
        var b: UInt8 = at < file.count ? file[at] : 0
        if b == 255 { if at + 1 < file.count && file[at + 1] == 0 { at += 2 } else { b = 0 } } else { at += 1 }      // a real marker ends the data: carry on with zeros
        bits = bits << 8 | UInt64(b); have += 8
    } }
    @inline(__always) private mutating func step(_ c: Codes) -> Int {
        if have < 32 { fill() }
        let v = c.fast[Int(truncatingIfNeeded: bits >> UInt64(have - Ljpeg.FAST)) & (1 << Ljpeg.FAST - 1)], size: Int
        if v != 0 { have -= v >> 8; size = v & 255 } else {
            let peek = Int(truncatingIfNeeded: bits >> UInt64(have - 16)) & 0xffff; var len = Ljpeg.FAST + 1; while peek >= c.end[len] { len += 1 }
            let i = peek >> max(0, 16 - len) + c.shift[len]; if len > 16 || i < 0 || i >= c.sizes.count { broken = true; return 0 }
            have -= len; size = c.sizes[i]
        }
        if size == 0 { return 0 }; if size >= 16 { return 32768 }
        have -= size; let x = Int(truncatingIfNeeded: bits >> UInt64(have)) & (1 << size - 1); return x < 1 << (size - 1) ? x - 1 << size + 1 : x
    }

    private mutating func decode(_ wide: Int, _ tall: Int, _ row: (UnsafeMutablePointer<UInt16>) -> Void) throws {
        var codes = [Codes?](repeating: nil, count: 4), deep = 0, h = 0, w = 0, n = 0, every = 0, use: [Codes] = [], guess = 0, low = 0; at = 2
        while use.isEmpty {
            while try u8(at) != 255 || u8(at + 1) == 255 { at += 1 }
            let kind = try u8(at + 1); at += 2; let size = try u16(at)
            switch kind {
            case 0xc3: deep = try u8(at + 2); h = try u16(at + 3); w = try u16(at + 5); n = try u8(at + 7)
            case 0xc4: var p = at + 2; while p < at + size { let counts = try (1...16).map { try u8(p + $0) }, sizes = try (0..<counts.reduce(0, +)).map { try u8(p + 17 + $0) }; codes[try u8(p) & 3] = try Codes(counts, sizes); p += 17 + sizes.count }
            case 0xdd: every = try u16(at + 2)
            case 0xda: let m = try u8(at + 2); guard 1...4 ~= n && m == n else { throw Damaged() }
                use = try (0..<n).map { guard let c = codes[try u8(at + 4 + $0 * 2) >> 4 & 3] else { throw Damaged() }; return c }; guess = try u8(at + 3 + m * 2); low = try u8(at + 5 + m * 2) & 15
            case 0xc0, 0xc1, 0xc2, 0xd9: throw Damaged()      // not lossless JPEG
            default: break
            }
            at += size
        }
        guard 2...16 ~= deep && low < deep && 1...7 ~= guess && w > 0 && w * n <= wide * 4 && every % w == 0 else { throw Damaged() }
        let a = Plane<Int>(w * n), b = Plane<Int>(w * n), out = Plane<UInt16>(wide); var last = a.p, now = b.p, o = 0, done = 0
        for y in 0..<h {
            let fresh = y == 0 || every > 0 && y % (every / w) == 0
            if fresh && y > 0 { have = 0; bits = 0; while try u8(at) != 255 || !(0xd0...0xd7 ~= u8(at + 1)) { at += 1 }; at += 2 }
            for x in 0..<w * n {
                let left = x >= n ? now[x - n] : 0, from: Int
                if fresh { from = x < n ? 1 << (deep - low - 1) : left } else if x < n { from = last[x] } else {
                    switch guess { case 1: from = left; case 2: from = last[x]; case 3: from = last[x - n]
                    case 4: from = left + last[x] - last[x - n]; case 5: from = left + (last[x] - last[x - n]) >> 1; case 6: from = last[x] + (left - last[x - n]) >> 1; default: from = (left + last[x]) >> 1 }
                }
                let v = (from + step(use[n == 1 ? 0 : x % n])) & 0xffff; now[x] = v; out[o] = UInt16(truncatingIfNeeded: v << low); o += 1
                if o == wide { row(out.p); o = 0; done += 1; if done == tall { return } }
            }
            if broken { throw Damaged() }
            swap(&last, &now)
        }
    }

    /// Unpacks `file` and hands over `wide` values at a time, `tall` times at most, always in the same place.
    static func read(_ file: UnsafeRawBufferPointer, wide: Int, tall: Int, row: (UnsafeMutablePointer<UInt16>) -> Void) throws { var j = Ljpeg(file: file); try j.decode(wide, tall, row) }
    private init(file: UnsafeRawBufferPointer) { self.file = file }
}
/// A file that says one thing and does another.
struct Damaged: Error {}
