import Foundation
#if canImport(ImageIO)
import ImageIO
import os
#else
import SilverJxl          // browsers can't unpack more than 8 bits themselves, so web/engine brings libjxl
#endif

/**
 Reads RAW photos (DNG files) from any phone: what the sensor saw, or the merged RAW that phones make from several shots;
 uncompressed, in lossless JPEG or in JPEG XL. Big files are averaged down to 16 megapixels or less, which keeps their light and saves
 the memory.
 */
enum Dng {
    private static let CFA = 32803, LINEAR = 34892
    /// The longest edge to keep: enough for 16 megapixels, or 12 when the phone has little memory left for us.
    private static var long: Int {
        #if os(iOS)
        os_proc_available_memory() > 1_000_000_000 ? 4700 : 4300
        #else
        4700
        #endif
    }
    /// How a file's picture is packed: not at all, lossless JPEG, JPEG XL.
    private static let PLAIN = 1, JPEG = 7, JXL = 52546
    /// Exif codes for warm lamps.
    private static let LAMPS = [3, 17, 24]
    private static let SIZE = [0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8]

    /// Whole numbers only, and never so big that adding two of them is too much for a browser, which counts in 32 bits. No real file has them.
    private static func whole(_ v: Double) -> Int { v.isNaN ? 0 : Int(min(max(v, -536870912), 536870912)) }
    private static func whole(_ v: Float) -> Int { whole(Double(v)) }

    /// The bytes of a file, never read past their end.
    private struct Bytes {
        let b: UnsafeRawBufferPointer, little: Bool
        func number<T: FixedWidthInteger>(_ at: Int, as: T.Type) throws -> T {
            guard at >= 0 && at <= b.count - MemoryLayout<T>.size else { throw Damaged() }
            let v = b.loadUnaligned(fromByteOffset: at, as: T.self); return little ? T(littleEndian: v) : T(bigEndian: v)
        }
        func u16(_ at: Int) throws -> Int { Int(try number(at, as: UInt16.self)) }
        func u32(_ at: Int) throws -> Int { try whole(try number(at, as: UInt32.self)) }
        /// Browsers count in 32 bits, and no real file needs more.
        private func whole(_ v: UInt32) throws -> Int { guard v < 1 << 30 else { throw Damaged() }; return Int(v) }
        func part(_ at: Int, _ count: Int) throws -> UnsafeRawBufferPointer { guard at >= 0 && count >= 0 && at < b.count else { throw Damaged() }; return .init(rebasing: b[at..<at + min(b.count - at, count)]) }
    }
    private struct Tag {
        let type: Int, count: Int, at: Int, file: Bytes
        func value(_ i: Int = 0) throws -> Double {
            let p = at + i * SIZE[type]; func signed(_ at: Int) throws -> Double { Double(try file.number(at, as: Int32.self)) }; func unsigned(_ at: Int) throws -> Double { Double(try file.number(at, as: UInt32.self)) }
            switch type {
            case 3: return Double(try file.u16(p)); case 4: return try unsigned(p); case 9: return try signed(p)
            case 5: return try unsigned(p) / unsigned(p + 4); case 10: return try signed(p) / signed(p + 4)
            case 11: return Double(Float(bitPattern: try file.number(p, as: UInt32.self))); case 12: return Double(bitPattern: try file.number(p, as: UInt64.self))
            case 8: return Double(try file.number(p, as: Int16.self)); default: return Double(try file.number(p, as: UInt8.self))
            }
        }
        func floats(_ n: Int) throws -> [Float] { try (0..<n).map { Float(try value(min($0, count - 1))) } }
        func text() throws -> String { String(decoding: try file.part(at, min(max(count, 1), 200) - 1), as: UTF8.self).trimmingCharacters(in: ["\0", " "]) }
    }
    private typealias Folder = [Int: Tag]
    private static func folder(_ f: Bytes, _ at: Int) throws -> Folder {
        var tags = Folder(); for i in 0..<(try f.u16(at)) { let p = at + 2 + i * 12, t = try f.u16(p + 2), type = t == 13 ? 4 : min(t, 12), long = try f.number(p + 4, as: UInt32.self); if long == 0 || long > 1 << 26 { continue }; let n = Int(long)      // iPhones write some tags with nothing in them
            tags[try f.u16(p)] = Tag(type: type, count: n, at: SIZE[type] * n <= 4 ? p + 8 : try f.u32(p + 8), file: f) }
        return tags
    }
    private static func int(_ f: Folder, _ id: Int, _ other: Int = 0) throws -> Int { try f[id].map { whole(try $0.value()) } ?? other }

    /// The photo, or nil if it can't be read: some other kind of file, a packing we don't know, or damage.
    static func read(file: Data) -> Frame? { file.withUnsafeBytes { b in b.count > 8 ? try? open(Bytes(b: b, little: b[0] == 0x49)) : nil } }

    private static func open(_ b: Bytes) throws -> Frame? {
        guard b.b[0] == b.b[1], try b.u16(2) == 42 else { return nil }
        let root = try folder(b, try b.u32(4)); var folders = [root]
        if let t = root[330] { for i in 0..<min(t.count, 8) { folders.append(try folder(b, whole(try t.value(i)))) } }
        func area(_ f: Folder) throws -> Double { try Double(int(f, 256)) * Double(int(f, 257)) }
        guard let raw = try folders.filter({ try CFA...LINEAR ~= int($0, 262) && int($0, 254) & 1 == 0 }).max(by: { try area($0) < area($1) }) else { return nil }
        let w = try int(raw, 256), h = try int(raw, 257), kind = try int(raw, 262), full = kind == LINEAR, n = try int(raw, 277, 1), bits = try int(raw, 258, 16), packing = try int(raw, 259, 1)
        guard 64...20000 ~= w && 64...20000 ~= h && (full || kind == CFA) && n == (full ? 3 : 1) && 8...16 ~= bits, [PLAIN, JPEG, JXL].contains(packing), try int(raw, 339, 1) != 3 && int(raw, 284, 1) == 1 else { return nil }
        guard try int(raw, 50975, 1) == 1 && int(raw, 52547, 1) == 1 else { return nil }      // shuffled rows and columns
        guard root[50721] != nil, let cfa = full ? 0 : try raw[33422].flatMap({ cells in try RawFrame.MOSAIC.firstIndex { m in try cells.count == 4 && m.indices.allSatisfy { m[$0] == whole(try cells.value($0)) } } }) else { return nil }

        // The part meant to be seen, starting on a whole mosaic cell, and how many cells of it make one of ours.
        let seen = try raw[50829]?.floats(4) ?? [0, 0, Float(h), Float(w)], from = try raw[50719]?.floats(2) ?? [0, 0], size = try raw[50720]?.floats(2) ?? [Float(w), Float(h)]
        let top = whole(seen[0]) + whole(from[1]) & -2, left = whole(seen[1]) + whole(from[0]) & -2, cw = whole(min(size[0], seen[3] - Float(left))), ch = whole(min(size[1], seen[2] - Float(top)))
        guard 64...w ~= cw && 64...h ~= ch && top >= 0 && left >= 0 else { return nil }
        let long = long, k = (max(cw, ch) + long - 1) / long, cell = full ? 1 : 2, outW = cw / (k * cell) * cell, outH = ch / (k * cell) * cell
        let full16: Int = 1 << bits - 1, said: Double = try raw[50717]?.value() ?? Double(full16), limit: Float = clamp(Float(said), 1, 65535), most = UInt16(limit); var down = 0; while (Int(most) >> down) * k * k > 65535 { down += 1 }; let scale = Float(k * k) / Float(1 << down)
        let curve = try raw[50712].map { t in try (0..<min(max(t.count, 1), 65536)).map { UInt16(truncatingIfNeeded: whole(try t.value($0))) } }
        let tiled = raw[322] != nil; guard let starts = raw[tiled ? 324 : 273], let sizes = raw[tiled ? 325 : 279], starts.count > 0 else { return nil }
        let tw = tiled ? try int(raw, 322) : w, th = tiled ? try int(raw, 323) : clamp(try int(raw, 278, (h + starts.count - 1) / starts.count), 1, h)
        guard 1...20000 ~= tw && 1...20000 ~= th else { return nil }
        let across = (w + tw - 1) / tw, lock = NSLock(); var trouble = false

        var data = [UInt16](repeating: 0, count: outW * outH * n)
        data.withUnsafeMutableBufferPointer { data in let data = data.baseAddress!
            func put(_ x0: Int, _ y: Int, _ row: UnsafeMutablePointer<UInt16>) {
                if y < top || y >= top + outH * k { return }
                if let curve { for i in 0..<tw * n { row[i] = curve[min(Int(row[i]), curve.count - 1)] } }
                let a = max(left, x0), e = min(left + outW * k, x0 + tw); if a >= e { return }
                if k == 1 { (data + ((y - top) * outW + a - left) * n).update(from: row + (a - x0) * n, count: (e - a) * n); return }
                let to = data + ((y - top) / cell / k * cell + (y - top) % cell) * outW * n, small = down
                lock.withLock { for x in a..<e { let o = to + ((x - left) / cell / k * cell + (x - left) % cell) * n, i = row + (x - x0) * n; for c in 0..<n { o[c] &+= min(i[c], most) >> small } } }
            }
            strips(min(starts.count, across * ((h + th - 1) / th)), 1) { i, _ in
                do {
                    let x0 = i % across * tw, y0 = i / across * th, tall = min(th, h - y0), part = try b.part(whole(try starts.value(i)), whole(try sizes.value(i))); var y = y0
                    if packing == JPEG { try Ljpeg.read(part, wide: tw * n, tall: tall) { put(x0, y, $0); y += 1 } }
                    else if packing == JXL { try jxl(part, wide: tw, tall: tall, of: tiled ? th : tall, n) { put(x0, y, $0); y += 1 } }
                    else {
                        let row = Plane<UInt16>(tw * n), length = (tw * n * bits + 7) / 8
                        for r in 0..<min(tall, part.count / length) { let bytes = part.baseAddress! + r * length
                            if bits == 16 { for x in 0..<tw * n { let v = bytes.loadUnaligned(fromByteOffset: x * 2, as: UInt16.self); row[x] = b.little ? UInt16(littleEndian: v) : UInt16(bigEndian: v) } }
                            else { let mask: Int = 1 << bits - 1; var pool = 0, have = 0, p = 0; for x in 0..<tw * n { while have < bits { let next = Int(bytes.load(fromByteOffset: p, as: UInt8.self)); pool = (pool << 8 | next) & 0xffffff; p += 1; have += 8 }; have -= bits; row[x] = UInt16(pool >> have & mask) } }
                            put(x0, y0 + r, row.p)
                        }
                    }
                } catch { lock.withLock { trouble = true } }
            }
        }
        if trouble { throw Damaged() }

        var white = limit * scale; let grid = try raw[50713]?.floats(2) ?? (raw[50714]?.count == 4 ? [2, 2] : [1, 1]), gr = clamp(whole(grid[0]), 1, 8), gc = clamp(whole(grid[1]), 1, 8), dark = try raw[50714]?.floats(gr * gc * n) ?? [Float](repeating: 0, count: gr * gc * n)
        let black = full ? (0..<3).map { c in Float(mean((0..<gr * gc).map { dark[$0 * 3 + c] })) * scale } : (0..<4).map { dark[$0 / 2 % gr * gc + $0 % 2 % gc] * scale }
        if !full { white = clip(data, black: black[0], white: white) }
        for id in [51009, 51022] { guard let t = raw[id] else { continue }
            let over = seen[3] - seen[1], tall = seen[2] - seen[0]
            try shade(Bytes(b: try b.part(t.at, t.count), little: false), mosaic: id == 51009, &data, outW, outH, n, black, white, ((Float(left) - seen[1]) / over, (Float(top) - seen[0]) / tall, Float(k) / over, Float(k) / tall))
        }

        let extra = try root[34665].map { try folder(b, whole(try $0.value())) } ?? [:]; func find(_ id: Int) -> Tag? { extra[id] ?? root[id] ?? raw[id] }
        func number(_ id: Int) throws -> Double? { guard let v = try find(id)?.value(), v > 0 && v.isFinite else { return nil }; return v }
        let seconds = try number(33434), aperture = try number(33437), iso = try number(34855)
        // Each camera's own small differences from its model's matrix.
        func colour(_ id: Int, _ own: Int) throws -> [Float]? {
            guard let m = try root[id]?.floats(9) else { return nil }
            let gain = try root[50727]?.floats(3) ?? [1, 1, 1], by = try root[own]?.floats(9); return (by.map { RawFrame.times(a: $0, b: m) } ?? m).enumerated().map { $1 * gain[$0 / 3] }
        }
        let shot = try root[50728]?.floats(3)
        let eye = Eye(light1: LAMPS.contains(try int(root, 50778, 21)) ? 17 : 21, forward1: try root[50964]?.floats(9), forward2: try root[50965]?.floats(9), colour1: try colour(50721, 50723)!, colour2: try colour(50722, 50724),
                      shot: shot?.allSatisfy { $0 > 0 && $0.isFinite } == true ? shot : nil)
        let ev = seconds != nil && aperture != nil && iso != nil ? brightness(aperture: aperture!, seconds: seconds!, iso: iso!) : 8, turn = [3: 180, 6: 90, 8: 270][try int(root, 274)] ?? 0
        let f: Frame = full ? FullFrame.balanced(data: data, width: outW, height: outH, black: black, white: white, eye: eye, ev: ev, rotation: turn)
            : RawFrame.balanced(data: data, width: outW, height: outH, cfa: cfa, black: black, white: white, eye: eye, ev: ev, rotation: turn)
        for (id, name) in [271: "Make", 272: "Model", 306: "DateTime", 36867: "DateTimeOriginal"] { f.exif[name] = try find(id)?.text() }
        f.exif["ExposureTime"] = seconds.map { "\($0)" }; f.exif["FNumber"] = aperture.map { "\($0)" }; f.exif["ISOSpeedRatings"] = iso.map { "\(whole($0))" }
        f.exif["FocalLength"] = try number(37386).map { "\(whole($0 * 1000))/1000" }; f.exif["FocalLengthIn35mmFilm"] = try number(41989).map { "\(whole($0))" }
        return f
    }

    /// Unpacks a tile of JPEG XL with the system's own reader (libjxl in a browser), `wide` pixels of `n` numbers at a time. It hands back what was stored, without
    /// touching the colours, but stretched to fill 8, 10 or 16 bits.
    private static func jxl(_ file: UnsafeRawBufferPointer, wide: Int, tall: Int, of full: Int, _ n: Int, row: (UnsafeMutablePointer<UInt16>) -> Void) throws {
        #if os(WASI)
        guard let all = unpackJxl(file.bindMemory(to: UInt8.self).baseAddress!, file.count, UInt32(wide), UInt32(full), UInt32(n)) else { throw Damaged() }; defer { free(all) }
        for y in 0..<tall { row(all + y * wide * n) }
        #else
        guard let source = CGImageSourceCreateWithData(Data(file) as CFData, nil), CGImageSourceGetType(source) as String? == "public.jpeg-xl",
              let about = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let bits = about[kCGImagePropertyDepth] as? Int, 1...16 ~= bits, let image = CGImageSourceCreateImageAtIndex(source, 0, nil), image.width == wide && image.height >= tall,
              image.colorSpace?.numberOfComponents == n, !image.bitmapInfo.contains(.floatComponents), let data = image.dataProvider?.data as Data?, data.count >= image.bytesPerRow * image.height - (image.bytesPerRow - (wide * image.bitsPerPixel + 7) / 8) else { throw Damaged() }
        let deep = image.bitsPerComponent, order = image.byteOrderInfo, step = image.bitsPerPixel / deep, out = Plane<UInt16>(wide * n), shift = 16 - bits
        let packed = image.pixelFormatInfo == .RGB101010 && order == .order32Little && n == 3
        guard packed || image.pixelFormatInfo == .packed && step >= n && [.none, .noneSkipLast].contains(image.alphaInfo) && (deep == 8 || deep == 16 && order != .order32Little && order != .order32Big) else { throw Damaged() }
        data.withUnsafeBytes { d in for y in 0..<tall { let from = d.baseAddress! + y * image.bytesPerRow
            for x in 0..<wide { for c in 0..<n {
                let v: Int
                if packed { let t = Int(UInt32(littleEndian: from.loadUnaligned(fromByteOffset: x * 4, as: UInt32.self))) >> (20 - c * 10) & 1023; v = t << 6 | t >> 4 }
                else if deep == 8 { v = Int(from.load(fromByteOffset: x * step + c, as: UInt8.self)) * 257 }
                else { let t = from.loadUnaligned(fromByteOffset: (x * step + c) * 2, as: UInt16.self); v = Int(order == .order16Little ? UInt16(littleEndian: t) : UInt16(bigEndian: t)) }
                out[x * n + c] = UInt16(v >> shift)
            } }
            row(out.p)
        } }
        #endif
    }

    /// Where the sensor really stops. Some iPhones say 4095 but never get past about 3570, which would turn a white sky pink. It shows as
    /// many pixels at one bright number with next to nothing above, so look before the corners are evened out and those numbers spread.
    private static func clip(_ data: [UInt16], black: Float, white: Float) -> Float {
        var count = [Int](repeating: 0, count: 65536); for i in stride(from: 0, to: data.count, by: 7) { count[Int(data[i])] += 1 }
        let end = min(Int(white), 65535), from = Int(clamp(black + (white - black) * 0.75, 0, Float(end))), top = (from...end).max { count[$0] < count[$1] }!
        return count[top] > data.count / 7 / 2000 && count[(top + 1)...].reduce(0, +) < count[top] / 4 ? Float(top) : white
    }

    /**
     Evens out the darker corners every lens has, by the maps many phones keep in the file (DNG opcode 9, GainMap; only for the sensor's
     own values, so if `mosaic`) or the curve that iPhones do (opcode 3, FixVignetteRadial). `place` is where our first pixel sits in the
     picture they cover, across and down, and how far apart our pixels are there.
     ponytail: other opcodes are left out, such as the one that straightens a lens's 1 or 2% of bend. Two would change the colours, so
     those files are refused.
     */
    private static func shade(_ o: Bytes, mosaic: Bool, _ data: inout [UInt16], _ w: Int, _ h: Int, _ n: Int, _ black: [Float], _ white: Float, _ place: (Float, Float, Float, Float)) throws {
        @inline(__always) func lift(_ data: UnsafeMutableBufferPointer<UInt16>, _ x: Int, _ y: Int, _ c: Int, _ g: Float) {
            let at = (y * w + x) * n + c, dark = n == 1 ? black[y % 2 * 2 + x % 2] : black[c]; data[at] = UInt16(truncatingIfNeeded: Int(clamp((Float(data[at]) - dark) * g + dark + 0.5, 0, white)))
        }
        var at = 4
        for _ in 0..<min(try o.u32(0), 64) {
            let id = try o.u32(at), next = at + 16 + (try o.u32(at + 12)), p = at + 16; at = next; if id == 7 || id == 8 { throw Damaged() }      // values stored on a curve, as Adobe does
            if id == 3 {
                let k = try (0..<7).map { Float(Double(bitPattern: try o.number(p + $0 * 8, as: UInt64.self))) }, k0 = k[0], k1 = k[1], k2 = k[2], k3 = k[3], k4 = k[4], cx = k[5], cy = k[6]
                let wide = place.3 / place.2, far = Float(hypot(Double(max(cx, 1 - cx) * wide), Double(max(cy, 1 - cy))))
                data.withUnsafeMutableBufferPointer { data in strips(h, 32) { y0, y1 in for y in y0..<y1 {
                    let v = (place.1 + (Float(y) + 0.5) * place.3 - cy) / far
                    for x in 0..<w { let u = (place.0 + (Float(x) + 0.5) * place.2 - cx) * wide / far, r = u * u + v * v
                        let g: Float = 1 + r * (k0 + r * (k1 + r * (k2 + r * (k3 + r * k4)))); for c in 0..<n { lift(data, x, y, c, g) } }
                } } }
            }
            guard id == 9 && mosaic else { continue }
            func int(_ i: Int) throws -> Int { try o.u32(p + i * 4) }
            func double(_ i: Int) throws -> Double { Double(bitPattern: try o.number(p + 40 + i * 8, as: UInt64.self)) }
            let top = try int(0), left = try int(1), plane = try int(4), planes = try int(5), down = try int(6), over = try int(7), mv = try int(8), mh = try int(9), mp = try o.u32(p + 72)
            let sv = try double(0), sh = try double(1), ov = try double(2), oh = try double(3)
            guard 1...1000 ~= mv && 1...1000 ~= mh && 1...4 ~= mp && 1...2 ~= down && 1...2 ~= over && p + 76 + mv * mh * mp * 4 <= o.b.count else { throw Damaged() }
            let map = try (0..<mv * mh * mp).map { Float(bitPattern: try o.number(p + 76 + $0 * 4, as: UInt32.self)) }
            func near(_ at: Double, _ count: Int) -> Float { Float(min(max(0, at), Double(count - 1))) }
            data.withUnsafeMutableBufferPointer { data in strips(h, 32) { y0, y1 in let line = Plane<Float>(mh)
                for y in y0..<y1 where down == 1 || y % 2 == top % 2 { for c in plane..<max(plane, min(plane + planes, n)) {
                    let v = near((Double(place.1) + (Double(y) + 0.5) * Double(place.3) - ov) / sv, mv), a = Int(v), b = min(a + 1, mv - 1), q = min(c - plane, mp - 1)
                    for i in 0..<mh { line[i] = map[(a * mh + i) * mp + q] * (1 - v + Float(a)) + map[(b * mh + i) * mp + q] * (v - Float(a)) }
                    for x in stride(from: over == 1 ? 0 : left % 2, to: w, by: over) {
                        let u = near((Double(place.0) + (Double(x) + 0.5) * Double(place.2) - oh) / sh, mh), l = Int(u), g = line[l] + (line[min(l + 1, mh - 1)] - line[l]) * (u - Float(l))
                        lift(data, x, y, c, g)
                    }
                } }
            } }
        }
    }
}
