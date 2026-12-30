#if targetEnvironment(simulator) || DEBUG
import CoreGraphics
import CoreVideo
import Foundation

/// A drawn scene for the simulator, which has no camera, and for the tests: as viewfinder frames, and as the RAW file an iPhone would write.
enum TestScene {
    static let CAMS = [Cam(id: "wide", label: "0.5x", mm: 13, front: false, flash: true), Cam(id: "main", label: "1x", mm: 24, front: false, flash: true),
                       Cam(id: "far", label: "3x", mm: 77, front: false, flash: true), Cam(id: "front", label: "Front", mm: 23, front: true, flash: false)]

    /// Draws the scene as the sensor sees it, on its side: `w` x `h`, which must turn 90 degrees clockwise to be upright. In memory: B, G, R, A.
    private static func draw(_ to: UnsafeMutableRawPointer?, _ w: Int, _ h: Int, _ row: Int, _ cam: Cam) -> CGContext {
        let c = CGContext(data: to, width: w, height: h, bitsPerComponent: 8, bytesPerRow: row, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue)!
        func ink(_ r: Int, _ g: Int, _ b: Int) { c.setFillColor(red: CGFloat(r) / 255, green: CGFloat(g) / 255, blue: CGFloat(b) / 255, alpha: 1) }
        func box(_ x: Double, _ y: Double, _ w: Double, _ h: Double) { c.fill(CGRect(x: x, y: y, width: w, height: h)) }
        // Upright, 3 wide and 4 tall, y going up.
        c.concatenate(CGAffineTransform(a: 0, b: Double(h) / 3, c: -Double(w) / 4, d: 0, tx: Double(w), ty: 0)); ink(120, 165, 215); box(0, 0, 3, 4)
        let zoom = min(Double(cam.mm) / 24, 1.8); c.translateBy(x: 1.5, y: 2); c.scaleBy(x: zoom, y: zoom); c.translateBy(x: -1.5, y: -2)
        for i in 0..<60 { ink(120 + i, 165 + i, 215 + i / 3); box(-3, 4.5 - Double(i) * 0.06, 9, 0.07) }
        ink(255, 250, 235); c.fillEllipse(in: CGRect(x: 2.2, y: 3.2, width: 0.4, height: 0.4))
        ink(92, 122, 86); c.fillEllipse(in: CGRect(x: -2.4, y: 0.2, width: 4.6, height: 2)); ink(74, 104, 66); c.fillEllipse(in: CGRect(x: 0.6, y: 0, width: 4.8, height: 1.9))
        ink(112, 128, 78); box(-3, -2, 9, 3.2)
        ink(178, 92, 66); box(0.25, 1.1, 0.95, 0.75); ink(96, 58, 48); c.move(to: CGPoint(x: 0.15, y: 1.85)); c.addLine(to: CGPoint(x: 0.72, y: 2.3)); c.addLine(to: CGPoint(x: 1.3, y: 1.85)); c.fillPath()
        ink(240, 214, 140); box(0.4, 1.4, 0.2, 0.22); box(0.85, 1.4, 0.2, 0.22); ink(60, 44, 40); box(0.64, 1.1, 0.17, 0.32)
        ink(206, 160, 132); c.fillEllipse(in: CGRect(x: 1.78, y: 1.72, width: 0.34, height: 0.42)); ink(58, 42, 36); c.fillEllipse(in: CGRect(x: 1.76, y: 1.93, width: 0.38, height: 0.25))
        ink(44, 92, 150); box(1.66, 0.95, 0.58, 0.78); ink(48, 50, 62); box(1.72, 0.2, 0.2, 0.76); box(1.98, 0.2, 0.2, 0.76)
        for (i, v) in [(196, 60, 48), (232, 176, 40), (70, 148, 74), (52, 74, 156), (150, 70, 130), (40, 150, 168)].enumerated() { ink(v.0, v.1, v.2); box(0.2 + Double(i) * 0.22, 0.5, 0.2, 0.2) }
        for i in 0..<6 { let v = 20 + i * 45; ink(v, v, v); box(0.2 + Double(i) * 0.22, 0.28, 0.2, 0.2) }
        // Straight lines, to see what the very wide lens does to them.
        ink(236, 236, 230); for x in [-0.55, 0.06, 2.88, 3.5] { box(x, -2, 0.05, 8) }
        return c
    }

    static func frame(_ cam: Cam) -> CVPixelBuffer {
        var b: CVPixelBuffer?; CVPixelBufferCreate(nil, 1440, 1080, kCVPixelFormatType_32BGRA, [kCVPixelBufferMetalCompatibilityKey: true, kCVPixelBufferIOSurfacePropertiesKey: [:] as [String: Any]] as CFDictionary, &b)
        CVPixelBufferLockBaseAddress(b!, []); _ = draw(CVPixelBufferGetBaseAddress(b!), 1440, 1080, CVPixelBufferGetBytesPerRow(b!), cam); CVPixelBufferUnlockBaseAddress(b!, []); return b!
    }

    // As an iPhone 16 writes them.
    static let BLACK = 528, WHITE = 4095, SHADE = [2.99, -3.888, 14.199, -19.624, 9.303]
    static let WARM = [1.2538, -0.7877, 0.1287, -0.2124, 0.9944, 0.2549, 0.0145, 0.0587, 0.5726], DAY = [0.9796, -0.3834, -0.0927, -0.3873, 1.2329, 0.1704, -0.0644, 0.1653, 0.4853]

    /// The scene as RAW: what each point of the sensor would count, with noise, dark corners and, for the widest lens, bent lines, in a DNG file.
    static func dng(_ cam: Cam, light: Float, seed: Int, w: Int = 4032, h: Int = 3024) -> Data {
        let c = draw(nil, w, h, 0, cam), px = c.data!.assumingMemoryBound(to: UInt8.self), row = c.bytesPerRow
        let linear = (0..<256).map { let v = Float($0) / 255; return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        // sRGB light to what this sensor sees of it, in daylight.
        let xyz: [Float] = [0.4124, 0.3576, 0.1805, 0.2126, 0.7152, 0.0722, 0.0193, 0.1192, 0.9505], m = RawFrame.times(a: DAY.map { Float($0) }, b: xyz), top = Float(WHITE - BLACK) * 0.62
        // Dim scenes are lit by lamps, as rooms are.
        let lamp: [Float] = light < 7 ? [1.3, 0.95, 0.45] : [1, 1, 1], grey = (0..<3).map { i in (0..<3).reduce(Float(0)) { $0 + m[i * 3 + $1] * lamp[$1] } }
        let iso = Float(min(max(50 * exp2(9 - light), 50), 6400)), cfa = [2, 1, 1, 0], k = SHADE.map { Float($0) }, far = hypot(Float(w), Float(h)) / 2, bent = cam.mm < 20
        var data = [UInt16](repeating: 0, count: w * h)
        data.withUnsafeMutableBufferPointer { d in let d = d.baseAddress!
            strips(h, 32) { y0, y1 in for y in y0..<y1 {
                var r = UInt64(truncatingIfNeeded: y &* 7919 &+ seed &* 104729 &+ 1) &* 0x9E3779B97F4A7C15
                for x in 0..<w {
                    let i = cfa[y % 2 * 2 + x % 2] * 3, dx = (Float(x) + 0.5 - Float(w) / 2) / far, dy = (Float(y) + 0.5 - Float(h) / 2) / far, q = dx * dx + dy * dy
                    // Where the scene's light for this point would land without the bend that the notes below describe.
                    var u: Float = 1; if bent { for _ in 0..<4 { u = 1 + 0.12 * q * u * u } }
                    let p = px + min(max(Int(Float(h) / 2 + dy * u * far), 0), h - 1) * row + min(max(Int(Float(w) / 2 + dx * u * far), 0), w - 1) * 4
                    let v = (m[i] * lamp[0] * linear[Int(p[2])] + m[i + 1] * lamp[1] * linear[Int(p[1])] + m[i + 2] * lamp[2] * linear[Int(p[0])]) / (1 + q * (k[0] + q * (k[1] + q * (k[2] + q * (k[3] + q * k[4])))))
                    var bell: Float = -6; for _ in 0..<2 { r ^= r << 13; r ^= r >> 7; r ^= r << 17; for s in 0..<6 { bell += Float(r >> UInt64(s * 10) & 1023) / 1023 } }
                    d[y * w + x] = UInt16(min(max(Float(BLACK) + v * top + bell * (v * top * iso / 400 + 1).squareRoot() + 0.5, 0), Float(WHITE)))
                }
            } }
        }
        // The lens notes: opcode 14 (WarpRectilinear2) for the widest lens, and 3 (FixVignetteRadial) for all of them.
        var list = Data(); func big<T: FixedWidthInteger>(_ v: T) { withUnsafeBytes(of: v.bigEndian) { list.append(contentsOf: $0) } }; func number(_ v: Double) { big(v.bitPattern) }
        big(UInt32(bent ? 2 : 1))
        if bent { for v in [14, 0x01030000, 0, 4 + 19 * 8 + 16 + 4, 1] as [UInt32] { big(v) }; ([1.0, 0, 0.12] + [Double](repeating: 0, count: 14) + [0, 1, 0.5, 0.5]).forEach(number); big(UInt32(1)) }
        for v in [3, 0x01030000, 0, 56] as [UInt32] { big(v) }; (SHADE + [0.5, 0.5]).forEach(number)

        var tags: [(Int, Int, [Double])] = [(254, 4, [0]), (256, 4, [Double(w)]), (257, 4, [Double(h)]), (258, 3, [16]), (259, 3, [1]), (262, 3, [32803]), (274, 3, [6]), (277, 3, [1]), (278, 4, [Double(h)]), (279, 4, [Double(w * h * 2)]),
            (33421, 3, [2, 2]), (33422, 1, cfa.map(Double.init)), (33434, 5, [exp2(-Double(light)) * 1.78 * 1.78 * 100 / Double(iso)]), (33437, 5, [1.78]), (34855, 3, [Double(iso)]), (37386, 5, [Double(cam.mm) / 4.3]), (41989, 3, [Double(cam.mm)]),
            (50706, 1, [1, 6, 0, 0]), (50714, 3, [Double(BLACK)]), (50717, 3, [Double(WHITE)]), (50721, 10, WARM), (50722, 10, DAY), (50728, 5, grey.map { Double($0 / grey.max()!) }), (50778, 3, [17]), (50779, 3, [21]), (51022, 7, list.map(Double.init))]
        for (id, text) in [(271, "Silverlab"), (272, "Test picture"), (36867, "2026:01:01 12:00:00"), (50708, "Silverlab test")] { tags.append((id, 2, text.utf8.map(Double.init) + [0])) }
        tags.append((273, 4, [0])); tags.sort { $0.0 < $1.0 }
        var file = Data([0x49, 0x49, 42, 0, 8, 0, 0, 0]), extra = Data(); func little<T: FixedWidthInteger>(_ v: T, _ to: inout Data) { withUnsafeBytes(of: v.littleEndian) { to.append(contentsOf: $0) } }
        func bytes(_ t: (Int, Int, [Double])) -> Data { var d = Data(); for v in t.2 { switch t.1 { case 3: little(UInt16(v), &d); case 4: little(UInt32(v), &d); case 5: little(UInt32(v * 1e5), &d); little(UInt32(1e5), &d); case 10: little(Int32(v * 1e4), &d); little(Int32(1e4), &d); default: d.append(UInt8(v)) } }; return d }
        let start = 8 + 2 + tags.count * 12 + 4, pixels = start + tags.map { let n = bytes($0).count; return n > 4 ? n + n % 2 : 0 }.reduce(0, +)
        little(UInt16(tags.count), &file)
        for var t in tags {
            if t.0 == 273 { t.2 = [Double(pixels)] }; var d = bytes(t)
            little(UInt16(t.0), &file); little(UInt16(t.1), &file); little(UInt32(t.2.count), &file)
            if d.count > 4 { little(UInt32(start + extra.count), &file); if d.count % 2 == 1 { d.append(0) }; extra.append(d) } else { file.append(d + Data(count: 4 - d.count)) }
        }
        little(UInt32(0), &file); file.append(extra); data.withUnsafeBytes { file.append(contentsOf: $0) }; return file
    }
}
#endif
