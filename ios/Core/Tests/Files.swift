import Foundation
@testable import SilverCore

/// Whole numbers of any size, in the order a file wants them.
private struct Writer {
    var bytes: [UInt8]; let little: Bool
    mutating func put(_ at: Int, _ v: Double) { for i in 0..<8 { bytes[at + i] = UInt8(truncatingIfNeeded: v.bitPattern >> UInt64((little ? i : 7 - i) * 8)) } }
    mutating func put(_ at: Int, _ v: Int, _ size: Int) { for i in 0..<size { bytes[at + i] = UInt8(truncatingIfNeeded: v >> ((little ? i : size - 1 - i) * 8)) } }
}

/// A small DNG, 80 x 64, with the tags phones write. `tiles` hold `n` colours a pixel, each a strip of `rows` rows.
private func dng(little: Bool = true, packing: Int = 1, n: Int = 1, bits: Int = 16, rows: Int = 32, tiles: [[UInt8]], extra: [Int: [Int]] = [:], ratios: [Int: [Double]] = [:], maps: [UInt8]? = nil, corners: [UInt8]? = nil) -> Data {
    var w = Writer(bytes: [UInt8](repeating: 0, count: 20000 + tiles.reduce(0) { $0 + $1.count }), little: little), free = 1000, tags: [Int: (Int) -> Void] = [:]
    w.bytes[0] = little ? 0x49 : 0x4d; w.bytes[1] = w.bytes[0]; w.put(2, 42, 2); w.put(4, 8, 4)
    func tag(_ id: Int, _ type: Int, _ size: Int, _ v: [Int]) { tags[id] = { p in w.put(p + 2, type, 2); w.put(p + 4, v.count, 4); var at = p + 8; if v.count * size > 4 { w.put(p + 8, free, 4); at = free; free += v.count * size }
        for (i, x) in v.enumerated() { if type == 5 || type == 10 { w.put(at + i * 8, x, 4); w.put(at + i * 8 + 4, type == 5 ? -1 : 10000, 4) } else { w.put(at + i * size, x, size) } } } }
    func ratio(_ id: Int, _ v: Double...) { ratio(id, v) }; func ratio(_ id: Int, _ v: [Double]) { tag(id, 10, 8, v.map { Int(($0 * 10000).rounded()) }) }
    var at = 20000; let starts = tiles.map { t in defer { at += t.count }; w.bytes.replaceSubrange(at..<at + t.count, with: t); return at }
    for (id, v) in [256: [80], 257: [64], 258: [bits], 259: [packing], 262: [n == 1 ? 32803 : 34892], 277: [n], 273: starts, 278: [rows], 279: tiles.map(\.count), 274: [6], 50714: [Int](repeating: 64, count: n == 1 ? 4 : 3), 50713: n == 1 ? [2, 2] : [1, 1], 50717: [1023], 34855: [100]] { tag(id, 4, 4, v) }
    tag(33422, 1, 1, [1, 2, 0, 1]); tag(272, 2, 1, "Cam\0".utf8.map(Int.init)); ratio(33437, 1.8); tag(33434, 5, 8, [42949673])      // 1/100 s over 2^32 - 1, as some phones write it
    ratio(50728, 0.5, 1, 0.6); ratio(50721, 0.9, -0.3, -0.1, -0.4, 1.3, 0.1, -0.05, 0.2, 0.6); ratio(50964, 0.6, 0.3, 0.06, 0.3, 0.7, 0, 0.02, 0.1, 0.7)
    if let maps { tag(51009, 7, 1, maps.map(Int.init)) }; if let corners { tag(51022, 7, 1, corners.map(Int.init)) }; for (id, v) in extra { tag(id, 4, 4, v) }; for (id, v) in ratios { ratio(id, v) }
    w.put(8, tags.count, 2); for (i, t) in tags.sorted(by: { $0.key < $1.key }).enumerated() { w.put(10 + i * 12, t.key, 2); t.value(10 + i * 12) }
    return Data(w.bytes)
}
private func plain(_ v: [Int], little: Bool = true) -> [UInt8] { v.flatMap { little ? [UInt8($0 & 255), UInt8($0 >> 8)] : [UInt8($0 >> 8), UInt8($0 & 255)] } }
private func numbers(_ f: Frame?) -> [Int] { ((f as? RawFrame)?.data ?? (f as? FullFrame)?.data ?? []).map(Int.init) }

/// Lossless JPEG as phones write it: `n` values side by side, each guessed from its left and upper neighbours by rule `guess`, starting afresh every `every` rows if that isn't 0.
private func ljpeg(_ v: [Int], _ w: Int, _ n: Int, _ guess: Int, every: Int = 0) -> [UInt8] {
    let h = v.count / w / n; var out: [UInt8] = []; func put(_ x: Int...) { out += x.map { UInt8(truncatingIfNeeded: $0) } }
    put(0xff, 0xd8, 0xff, 0xc3, 0, 8 + 3 * n, 14, h >> 8, h, w >> 8, w, n); for i in 0..<n { put(i, 0x11, 0) }
    put(0xff, 0xc4, 0, 19 + 16, 0, 0, 0, 0, 0, 15, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0); for i in 0..<16 { put(i) }     // sizes 0 to 14 take 5 bits, 15 takes 13
    if every > 0 { put(0xff, 0xdd, 0, 4, (every * w) >> 8, every * w) }
    put(0xff, 0xda, 0, 6 + 2 * n, n); for i in 0..<n { put(i, 0) }; put(guess, 0, 0)
    var pool = 0, have = 0; func bits(_ x: Int, _ count: Int) { pool = (pool << count | x & (1 << count - 1)) & 0xffffff; have += count; while have >= 8 { have -= 8; let b = pool >> have & 255; put(b); if b == 255 { put(0) } } }
    for y in 0..<h {
        let fresh = y == 0 || every > 0 && y % every == 0; if fresh && y > 0 { if have > 0 { bits(-1, 8 - have) }; put(0xff, 0xd0 + (y / every - 1) % 8) }
        for x in 0..<w { for c in 0..<n {
            func at(_ dx: Int, _ dy: Int) -> Int { v[((y - dy) * w + x - dx) * n + c] }
            let g = fresh ? (x == 0 ? 1 << 13 : at(1, 0)) : x == 0 ? at(0, 1) : [at(1, 0), at(0, 1), at(1, 1), at(1, 0) + at(0, 1) - at(1, 1), at(1, 0) + (at(0, 1) - at(1, 1)) >> 1, at(0, 1) + (at(1, 0) - at(1, 1)) >> 1, (at(1, 0) + at(0, 1)) >> 1][guess - 1]
            let d = at(0, 0) - g, size = Int.bitWidth - abs(d).leadingZeroBitCount; if size < 15 { bits(size, 5) } else { bits(15 << 8, 13) }; if size > 0 { bits(d < 0 ? d - 1 : d, size) }
        } }
    }
    bits(-1, 7); put(0xff, 0xd9); return out
}

func files(_ folder: String) {
    var rng = SplittableRandom(2); func any(_ n: Int) -> Int { Int(rng.nextDouble() * Double(n)) }
    let mosaic = (0..<80 * 64).map { $0 % 960 }, colours = (0..<80 * 64 * 3).map { $0 % 7 == 0 ? any(1024) : 300 + $0 / 40 + any(90) }
    for little in [true, false] {
        guard let f = Dng.read(file: dng(little: little, tiles: [plain(Array(mosaic[..<2560]), little: little), plain(Array(mosaic[2560...]), little: little)])) as? RawFrame else { check(false, "a plain DNG won't open"); continue }
        check([f.width, f.height, f.cfa, f.rotation] == [80, 64, 2, 90] && f.white == 1023 && f.black == [64, 64, 64, 64] && numbers(f) == mosaic, "a plain DNG is read wrong")
        check(abs(f.gains.min()! - 1) < 1e-4 && f.gains.max()! < 4 && abs(f.ev - brightness(aperture: 1.8, seconds: 0.01, iso: 100)) < 0.01 && f.exif["Model"] == "Cam" && f.exif["ISOSpeedRatings"] == "100", "a plain DNG has the wrong settings")
    }
    // Packed bits run on from one number to the next, most significant first.
    for bits in [10, 12, 14] { var out: [UInt8] = [], pool = 0, have = 0; for v in mosaic { pool = (pool << bits | v) & 0xffffff; have += bits; while have >= 8 { have -= 8; out.append(UInt8(pool >> have & 255)) } }
        check(numbers(Dng.read(file: dng(bits: bits, rows: 64, tiles: [out]))) == mosaic, "\(bits) bits are read wrong") }
    // Lossless JPEG, in every form: phones pack a mosaic as if it were two or four pictures side by side.
    let v = (0..<48 * 40 * 3).map { $0 % 7 == 0 ? any(16384) : 3000 + $0 / 9 + any(90) }
    for guess in 1...7 { for n in 1...3 { for every in [0, 8] { var got: [Int] = []
        ljpeg(v, v.count / 40 / n, n, guess, every: every).withUnsafeBytes { b in do { try Ljpeg.read(b, wide: 144, tall: 40) { r in got += (0..<144).map { Int(r[$0]) } } } catch { check(false, "rule \(guess) stopped") } }
        check(got == v, "rule \(guess), \(n) side by side, afresh every \(every)") } } }
    check(numbers(Dng.read(file: dng(packing: 7, n: 3, rows: 32, tiles: [ljpeg(Array(colours[..<7680]), 80, 3, 1), ljpeg(Array(colours[7680...]), 80, 3, 6)]))) == colours, "a merged DNG in lossless JPEG is read wrong")
    // JPEG XL, made with cjxl -d 0 from the numbers below, so nothing may change. The system stretches 10 and 12 bits to 16, and packs 10-bit colours into one number. A file may say 16 bits and hold 12.
    for (name, n, bits, said) in [("rgb10", 3, 10, 10), ("rgb12", 3, 12, 12), ("rgb12", 3, 12, 16), ("rgb16", 3, 16, 16), ("grey14", 1, 14, 14)] {
        let want = (0..<80 * 64 * n).map { ($0 * 7919 + $0 / 240 * 31) % (1 << bits) }, tile = [UInt8](try! Data(contentsOf: URL(fileURLWithPath: "\(folder)/\(name).jxl")))
        check(numbers(Dng.read(file: dng(packing: 52546, n: n, bits: said, rows: 64, tiles: [tile]))) == want, "\(name) in JPEG XL is read wrong") }
    // A lens map that leaves light alone at the left edge and triples it at the right.
    var map = Writer(bytes: [UInt8](repeating: 0, count: 104), little: false); for (at, x) in [(0, 1), (4, 9), (16, 84), (20, 0), (28, 64), (32, 80), (40, 1), (44, 1), (48, 1), (52, 1), (56, 2), (92, 1)] { map.put(at, x, 4) }
    map.put(60, 1.0); map.put(68, 1.0); map.put(96, Int(Float(1).bitPattern), 4); map.put(100, Int(Float(3).bitPattern), 4)
    let evened = numbers(Dng.read(file: dng(rows: 64, tiles: [plain(mosaic)], maps: map.bytes)))
    check(evened.count == mosaic.count && evened.indices.allSatisfy { i in let far = (Double(i % 80) + 0.5) / 80, want = Double(mosaic[i] - 64) * (1 + 2 * far) + 64; return abs(Double(evened[i]) - max(0, min(1023, want))) <= 0.51 }, "the lens map is used wrong")
    // What some phones write: tags with nothing in them, shuffled rows, and how they balanced colours without how this phone differs from its model.
    let halves = [plain(Array(mosaic[..<2560])), plain(Array(mosaic[2560...]))]; func photo(_ extra: [Int: [Int]] = [:], _ ratios: [Int: [Double]] = [:]) -> RawFrame? { Dng.read(file: dng(tiles: halves, extra: extra, ratios: ratios)) as? RawFrame }
    check(numbers(photo([50712: []])) == mosaic, "a tag with nothing in it should be ignored"); check(photo([50975: [2]]) == nil && photo([52547: [2]]) == nil, "shuffled rows were accepted")
    let model = [0.9, -0.3, -0.1, -0.4, 1.3, 0.1, -0.05, 0.2, 0.6], by = [1.2, 1, 0.8], told = photo([:], [50727: by])!.gains, done = photo([:], [50721: model.indices.map { model[$0] * by[$0 / 3] }])!.gains
    check(zip(told, done).allSatisfy { abs($0 - $1) < 2e-3 } && told != photo()!.gains, "colours the camera already scaled are balanced wrong")
    // The phone's own white balance counts only when ours is far off.
    func grey(_ shot: [Float]?) -> [Float] { White.estimate(grid: (0..<300).map { [0.2, 0.4, 0.25][$0 % 3] }, ev: 12, eye: Eye(light1: 21, forward1: nil, forward2: nil, colour1: model.map { Float($0) }, colour2: nil, shot: shot)) }
    let ours = grey(nil), moved = grey([ours[0] * 4, 2, ours[2] * 2]); check(grey([ours[0] * 2.6, 2, ours[2] * 2]) == ours && abs(moved[0] - ours[0] * 2) < 1e-5 && moved[1] == 1 && abs(moved[2] - ours[2]) < 1e-5, "the phone's white balance is used wrong")
    // Opcode 3: the corners get twice the light, and the middle keeps its own. Opcodes 7 and 8 would change colours, so they're refused.
    var bend = Writer(bytes: [UInt8](repeating: 0, count: 76), little: false); for (at, x) in [(0, 1), (4, 3), (8, 0x01030000), (16, 56)] { bend.put(at, x, 4) }
    for (i, x) in [1, 0, 0, 0, 0, 0.5, 0.5].enumerated() { bend.put(20 + i * 8, x) }
    let lit = numbers(Dng.read(file: dng(tiles: halves, corners: bend.bytes))); func gain(_ x: Int, _ y: Int) -> Double { let i = y * 80 + x; return Double(lit[i] - 64) / Double(mosaic[i] - 64) }
    check(lit.count == mosaic.count && abs(gain(40, 32) - 1) < 0.01 && abs(gain(79, 1) - 2) < 0.15 && abs(gain(60, 32) - 1 - 20.5 * 20.5 / 2624) < 0.02, "an iPhone's corners are evened out wrong")
    for id: UInt8 in [7, 8] { check(Dng.read(file: dng(tiles: halves, maps: [0, 0, 0, 1, 0, 0, 0, id] + [UInt8](repeating: 0, count: 12))) == nil, "values on a curve were accepted") }
    // A sensor that stops before the white level it claims: a third of the picture sits at 900 or 1023, with a little noise above in one of them.
    func sky(_ top: Int, _ over: Int = 0) -> RawFrame? { Dng.read(file: dng(rows: 64, tiles: [plain(mosaic.indices.map { $0 % 3 == 0 ? top : $0 < over ? 1000 : mosaic[$0] % 700 })], corners: bend.bytes)) as? RawFrame }
    check(sky(900)?.white == 900 && sky(900, 40)?.white == 900 && sky(900, 2000)?.white == 1023 && sky(1023)?.white == 1023 && sky(500)?.white == 1023, "where the sensor stops is found wrong")
    // Files that can't be read say so, and damaged ones never stop the app.
    check(Dng.read(file: dng(packing: 8, rows: 64, tiles: [plain(mosaic)])) == nil && Dng.read(file: Data(repeating: 255, count: 64)) == nil && Dng.read(file: Data()) == nil, "a strange file was accepted")
    for good in [dng(tiles: halves, maps: map.bytes, corners: bend.bytes), dng(packing: 7, n: 3, rows: 64, tiles: [ljpeg(colours, 80, 3, 4, every: 8)])] { for i in 0..<3000 {
        var bad = good; if i % 3 == 0 { bad = bad.prefix(1 + any(bad.count - 1)) }
        for _ in 0..<5 { let at = i % 2 == 0 ? any(min(1500, bad.count)) : bad.count > 20100 ? 20000 + any(100) : any(bad.count); bad[at] = UInt8(any(256)) }
        if let f = Dng.read(file: bad) { _ = Engine.proof(f: f, film: PORTRAIT, gain: Engine.meter(f: f, film: PORTRAIT)) }
    } }

    // LUT files
    func cube(_ size: Int, rows: Int? = nil, head: String? = nil) -> [String] { ["\u{FEFF}TITLE \"Test\"", "# a note", "LUT_3D_SIZE \(size)", head ?? "", ""] + (0..<(rows ?? size * size * size)).map { i -> String in let n = Float(size - 1), r = Float(i % size) / n, g = Float(i / size % size) / n, b = Float(i / size / size) / n; return "\(r)\t\(g)  \(b)" } }
    func refuses(_ why: String, _ lines: [String]) { do { _ = try Lut.read(lines: lines); check(false, "a LUT that \(why) was accepted") } catch { check(error.localizedDescription.contains(why), "\(error.localizedDescription) should say \(why)") } }
    refuses("3D", ["LUT_1D_SIZE 16", "0 0 0"]); refuses("incomplete", cube(5, rows: 100)); refuses("damaged", cube(2, rows: 7) + ["0.1 nan 0.2"]); refuses("isn't a LUT", ["hello"]); refuses("isn't a LUT", []); refuses("isn't a LUT", cube(2, rows: 9))
    refuses("size", ["LUT_3D_SIZE 100000"]); refuses("video", cube(2, head: "DOMAIN_MAX 4 4 4"))
    let px = (0..<5000).map { i -> UInt32 in let r = i * 7 % 256, g = i * 13 % 256, b = i * 29 % 256; return 0xff000000 | UInt32(r << 16 | g << 8 | b) }
    for lut in [Lut.bake { _ in }, try! Lut.read(lines: cube(2)), try! Lut.read(lines: cube(17).joined(separator: "\r\n").split(whereSeparator: \.isNewline))] { var p = px; lut.apply(px: &p); check(p == px, "a LUT that changes nothing changed something") }

    // Small things
    check(poses(list: "a\tMen\tLean\tLook away\n\nb\tCafé\tSit\tSmile\r\n").map(\.scene) == ["Men", "Café"], "poses are read wrong")
    let e = Eye(light1: 21, forward1: nil, forward2: nil, colour1: [0.9, -0.3, -0.1, -0.35, 1.3, 0.1, -0.05, 0.2, 0.6], colour2: [1, 0, 0, 0, 1, 0, 0, 0, 1.5]), back = Eye.of(text: e.description)
    check(back.colour1 == e.colour1 && back.colour2 == e.colour2 && back.forward1 == nil && back.light1 == 21, "a camera's description changes on the way to a file and back")
    check(natural(pixels: [UInt32](repeating: 0x406020, count: 100)) && !natural(pixels: [UInt32](repeating: 0xB08060, count: 100)), "greens are missed")
    let m = Look.moment(film: REEL, seconds: 3); check(m["at0"]!.count == 2 && m["shake"]!.count == 3 && abs(m["shake"]![2] - 1) < 0.2 && Look.moment(film: PORTRAIT, seconds: 3)["shake"]! == [0, 0, 1], "a frame's own numbers are wrong")
    let r = Look.recipe(film: GOLDEN), tiles = Engine.speckles(film: GOLDEN, width: Look.WIDTH); check(r.grain.count == 512 * 512 * 4 && (0..<1000).allSatisfy { abs((Float(r.grain[$0 * 4 + 1]) / 255 - 0.5) * r.numbers["bits"]![0] - tiles[1][$0]) < r.numbers["bits"]![0] / 254 }, "the grain tile is wrong")
}
