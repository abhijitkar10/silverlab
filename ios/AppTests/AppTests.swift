import CoreVideo
import Metal
import XCTest
@testable import Silverlab

/// What the app adds to the engine, which has its own tests in Core/Tests.
final class AppTests: XCTestCase {
    private let cam = TestScene.CAMS[1]
    private func part(_ p: UInt32, _ c: Int) -> Int { Int(p >> UInt32(16 - c * 8) & 255) }

    func testRawFileFromTheTestCameraIsReadAndEvenedOut() throws {
        let file = TestScene.dng(cam, light: 12, seed: 1), plain = try XCTUnwrap(Dng.read(file: file) as? RawFrame), (frame, lens) = try XCTUnwrap(open(raw: [file])), f = try XCTUnwrap(frame as? RawFrame)
        XCTAssertEqual([f.width, f.height, f.rotation, f.cfa], [4032, 3024, 90, 3]); XCTAssertEqual(f.black, [528, 528, 528, 528]); XCTAssertEqual(f.ev, 12, accuracy: 0.01)
        XCTAssertEqual(lens.shade.count, 5); XCTAssertEqual(f.exif["FocalLengthIn35mmFilm"], "24")
        // An iPhone's corners are almost four times too dark, and its lens notes say so.
        func light(_ f: RawFrame, _ x: Int, _ y: Int) -> Float { var s: Float = 0; for j in 0..<40 { for i in 0..<40 { s += Float(f.data[(y + j) * f.width + x + i]) - 528 } }; return s }
        XCTAssertEqual(light(f, 0, 0) / light(plain, 0, 0), 3.9, accuracy: 0.1); XCTAssertEqual(light(f, 2000, 1500) / light(plain, 2000, 1500), 1, accuracy: 0.01)
    }

    func testGreysStayGrey() throws {
        let (f, _) = try XCTUnwrap(open(raw: [TestScene.dng(cam, light: 12, seed: 1)])), px = Engine.proof(f: f, film: PORTRAIT, gain: Engine.meter(f: f, film: PORTRAIT)), w = f.width / Q
        // The fourth grey square, upright at 0.96, 0.38 of a picture 3 wide and 4 tall.
        let up = pixels(upright(px, w, f.height / Q, turn: 90), f.height / Q, w), at = up[Int((4 - 0.38) / 4 * Double(w)) * (f.height / Q) + Int(0.96 / 3 * Double(f.height / Q))]
        XCTAssertLessThan((0..<3).map { part(at, $0) }.max()! - (0..<3).map { part(at, $0) }.min()!, 26, "\((0..<3).map { part(at, $0) })")
    }

    func testBurstIsCleanerThanOnePhoto() throws {
        let files = (0..<4).map { TestScene.dng(cam, light: 4, seed: $0, w: 1024, h: 768) }
        func noise(_ files: [Data]) throws -> Float {
            let f = try XCTUnwrap(open(raw: files)?.0 as? RawFrame); var v: [Float] = []
            for y in 0..<20 { for x in 0..<20 { v.append(Float(f.data[(380 + y * 2) * f.width + 40 + x * 2]) - f.black[0]) } }        // one colour, in the sky
            let m = v.reduce(0, +) / 400
            return v.reduce(0) { $0 + ($1 - m) * ($1 - m) }.squareRoot() / m
        }
        XCTAssertLessThan(try noise(files), try noise([files[0]]) * 0.7)
    }

    func testFlashIsTakenAsDaylight() throws {
        let file = TestScene.dng(cam, light: 3, seed: 1, w: 1024, h: 768), (f, _) = try XCTUnwrap(open(raw: [file], flash: true)); XCTAssertEqual(f.ev, 10); XCTAssertEqual(f.exif["Flash"], "1")
    }

    func testWhiteIsWhereTheSensorStops() {
        func frame(_ top: UInt16) -> RawFrame {
            var data = [UInt16](repeating: top, count: 640 * 480); for i in data.indices where i % 5 != 0 { data[i] = UInt16(600 + i % 900) }
            return RawFrame(data: data, width: 640, height: 480, cfa: 0, black: [528, 528, 528, 528], white: 4095, gains: [2, 1, 2], matrix: [1, 0, 0, 0, 1, 0, 0, 0, 1], ev: 10, rotation: 0)
        }
        XCTAssertEqual(Lens.full(frame(3567)), 3567); XCTAssertEqual(Lens.full(frame(4095)), 4095); XCTAssertEqual(Lens.full(frame(900)), 4095)
    }

    func testVeryWideLensIsStraightened() throws {
        let lens = Lens(dng: TestScene.dng(TestScene.CAMS[0], light: 12, seed: 0, w: 1024, h: 768)); XCTAssertEqual(lens.warp.count, 15)
        let (x, y) = lens.bend(0.5, 0.5, 4, 3); XCTAssertEqual(x, 0.5, accuracy: 1e-4); XCTAssertEqual(y, 0.5, accuracy: 1e-4)
        XCTAssertEqual(lens.bend(1, 1, 4, 3).0, 0.5 + 0.5 / 1.12, accuracy: 1e-3)          // at the corner the file says 1 + 0.12
        XCTAssertTrue(Lens(dng: Data([1, 2, 3])).warp.isEmpty); XCTAssertTrue(Lens(dng: Data(repeating: 0xff, count: 500)).shade.isEmpty)
    }

    func testPhotosTurnUpright() {
        var px = [UInt32](repeating: 0xff000000, count: 640 * 480); for y in 0..<100 { for x in 0..<100 { px[y * 640 + x] = 0xffff0000 } }       // red in the top left
        for (turn, w, h, x, y) in [(0, 640, 480, 50, 50), (90, 480, 640, 430, 50), (180, 640, 480, 590, 430), (270, 480, 640, 50, 590)] {
            for bend in [nil, { ($0, $1) }] as [((Float, Float) -> (Float, Float))?] {
                let i = upright(px, 640, 480, turn: turn, bend: bend); XCTAssertEqual([i.width, i.height], [w, h]); let out = pixels(i, w, h)
                XCTAssertGreaterThan(part(out[y * w + x], 0), 250, "turn \(turn)"); XCTAssertLessThan(part(out[(h - 1 - y) * w + w - 1 - x], 0), 5, "turn \(turn)")
            }
        }
        XCTAssertEqual(upright(px, 640, 480, turn: 90, size: 320).height, 320)
    }

    func testSavedPhotosRememberTheirFilm() throws {
        let exif = ["Make": "Apple", "Model": "iPhone", "DateTimeOriginal": "2026:01:02 03:04:05", "ExposureTime": "0.01", "FNumber": "1.6", "ISOSpeedRatings": "100", "FocalLength": "5960/1000", "FocalLengthIn35mmFilm": "26"]
        let file = try XCTUnwrap(jpeg(picture([UInt32](repeating: 0xff336699, count: 200 * 100), 200, 100), exif: exif, about: "Portrait 400, +0.3 EV")), f = try XCTUnwrap(open(picture: file))
        XCTAssertEqual(f.about, "Portrait 400, +0.3 EV"); XCTAssertEqual([f.width, f.height], [200, 100]); XCTAssertEqual(f.exif["DateTimeOriginal"], exif["DateTimeOriginal"]); XCTAssertEqual(f.exif["ISOSpeedRatings"], "100"); XCTAssertEqual(Double(f.exif["FocalLength"] ?? "") ?? 0, 5.96, accuracy: 0.01)
        XCTAssertLessThan((0..<3).map { abs(part(f.pixels[5050], $0) - [0x33, 0x66, 0x99][$0]) }.max()!, 4)
        XCTAssertNil(open(picture: Data([1, 2, 3]))); XCTAssertNil(open(raw: [Data([1, 2, 3])]).map { _ in 1 })
    }

    func testZoomNames() {
        for (mm, name) in [(13, "0.5x"), (24, "1x"), (48, "2x"), (77, "3x"), (100, "4x"), (120, "5x")] { XCTAssertEqual(Cam.label(mm, main: 24), name) }; XCTAssertEqual(Cam.label(14, main: 26), "0.5x")
    }

    /// The viewfinder must show what the photo will be.
    func testViewfinderMatchesTheEngine() throws {
        guard let chip = Chip() else { throw XCTSkip("No graphics chip here") }
        let t = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm, width: Chip.WIDE, height: Chip.TALL, mipmapped: false); t.usage = [.renderTarget, .shaderRead]; t.storageMode = .shared; let to = try XCTUnwrap(chip.device.makeTexture(descriptor: t))
        func linear(_ v: Int) -> Float { let c = Float(v) / 255; return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
        let m: [Float] = [0.6274, 0.3293, 0.0433, 0.0691, 0.9195, 0.0114, 0.0164, 0.0880, 0.8956]
        for colour in [[120, 120, 120], [180, 90, 60]] {
            var b: CVPixelBuffer?; CVPixelBufferCreate(nil, 960, 720, kCVPixelFormatType_32BGRA, [kCVPixelBufferMetalCompatibilityKey: true, kCVPixelBufferIOSurfacePropertiesKey: [:] as [String: Any]] as CFDictionary, &b); let frame = try XCTUnwrap(b)
            CVPixelBufferLockBaseAddress(frame, []); let p = CVPixelBufferGetBaseAddress(frame)!.assumingMemoryBound(to: UInt8.self); for i in 0..<CVPixelBufferGetBytesPerRow(frame) * 720 { p[i] = i % 4 == 3 ? 255 : UInt8(colour[2 - i % 4]) }; CVPixelBufferUnlockBaseAddress(frame, [])
            let l = colour.map(linear), w = (0..<3).map { j in 1.3 * (0..<3).reduce(Float(0)) { $0 + m[j * 3 + $1] * l[$1] } }
            for film in LOOKS {
                var grid: [Float] = []; chip.draw(frame, place: Look.place(rotation: 90), ease: nil, recipe: Look.recipe(film: film), gain: 1.3, along: [1, 0], seconds: 1, on: nil, to, measured: { grid = $0 }, wait: true)
                var px = [UInt32](repeating: 0, count: Chip.WIDE * Chip.TALL); to.getBytes(&px, bytesPerRow: Chip.WIDE * 4, from: MTLRegionMake2D(0, 0, Chip.WIDE, Chip.TALL), mipmapLevel: 0)
                let some = (0..<100_000).map { px[(300 + $0 / 320) * Chip.WIDE + 200 + $0 % 320] }, want = Engine.patch(film: film, r: w[0], g: w[1], b: w[2])
                for c in 0..<3 { XCTAssertEqual(Double(some.reduce(0) { $0 + part($1, c) }) / 100_000, Double(part(want, c)), accuracy: 8, "\(film.name) \(colour) \(c)") }
                XCTAssertEqual(grid.count, 48 * 36 * 3); XCTAssertEqual(grid[1000 * 3] * 1.3, w[0], accuracy: 0.01)
            }
        }
    }
}
