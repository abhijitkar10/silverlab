import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// 0xAARRGGBB numbers as a picture, and back.
private let SRGB = CGColorSpace(name: CGColorSpace.sRGB)!, INK = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue
func picture(_ px: [UInt32], _ w: Int, _ h: Int) -> CGImage {
    let data = px.withUnsafeBytes { Data($0) }
    return CGImage(width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: w * 4, space: SRGB, bitmapInfo: CGBitmapInfo(rawValue: INK), provider: CGDataProvider(data: data as CFData)!, decode: nil, shouldInterpolate: true, intent: .defaultIntent)!
}
func pixels(_ image: CGImage, _ w: Int, _ h: Int) -> [UInt32] {
    var px = [UInt32](repeating: 0, count: w * h)
    px.withUnsafeMutableBytes { CGContext(data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: SRGB, bitmapInfo: INK)!.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h)) }
    return px
}

/**
 Turns a developed photo the right way up, shrinking it if its long edge is over `size`. `bend` says where a point of the picture, 0 to 1
 from its top left, comes from.
 ponytail: this bends the finished photo, so a camcorder's scan lines curve with it. Bend the scene before the look if that shows.
 */
func upright(_ px: [UInt32], _ w: Int, _ h: Int, turn: Int, size: Int = .max, bend: ((Float, Float) -> (Float, Float))? = nil) -> CGImage {
    var flat = px
    if let bend {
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
    }
    let k = min(1, Double(size) / Double(max(w, h))), tw = Int((Double(w) * k).rounded()), th = Int((Double(h) * k).rounded()), side = turn % 180 != 0; if turn == 0 && k == 1 { return picture(flat, w, h) }
    let c = CGContext(data: nil, width: side ? th : tw, height: side ? tw : th, bitsPerComponent: 8, bytesPerRow: 0, space: SRGB, bitmapInfo: INK)!; c.interpolationQuality = .high
    c.translateBy(x: CGFloat(c.width) / 2, y: CGFloat(c.height) / 2); c.rotate(by: -CGFloat(turn) * .pi / 180)
    c.draw(picture(flat, w, h), in: CGRect(x: -CGFloat(tw) / 2, y: -CGFloat(th) / 2, width: CGFloat(tw), height: CGFloat(th))); return c.makeImage()!
}

// ---- Files ----

/// Camera details worth keeping, by the names the engine uses, and where a picture file has them.
private let KEEP: [(String, CFString, CFString)] = [("Make", kCGImagePropertyTIFFDictionary, kCGImagePropertyTIFFMake), ("Model", kCGImagePropertyTIFFDictionary, kCGImagePropertyTIFFModel), ("DateTime", kCGImagePropertyTIFFDictionary, kCGImagePropertyTIFFDateTime),
    ("DateTimeOriginal", kCGImagePropertyExifDictionary, kCGImagePropertyExifDateTimeOriginal), ("ExposureTime", kCGImagePropertyExifDictionary, kCGImagePropertyExifExposureTime), ("FNumber", kCGImagePropertyExifDictionary, kCGImagePropertyExifFNumber),
    ("ISOSpeedRatings", kCGImagePropertyExifDictionary, kCGImagePropertyExifISOSpeedRatings), ("FocalLength", kCGImagePropertyExifDictionary, kCGImagePropertyExifFocalLength), ("FocalLengthIn35mmFilm", kCGImagePropertyExifDictionary, kCGImagePropertyExifFocalLenIn35mmFilm), ("Flash", kCGImagePropertyExifDictionary, kCGImagePropertyExifFlash)]

func jpeg(_ image: CGImage, exif: [String: String], about: String) -> Data? {
    var tiff: [CFString: Any] = [kCGImagePropertyTIFFSoftware: "Silverlab", kCGImagePropertyTIFFImageDescription: about, kCGImagePropertyTIFFOrientation: 1], extra: [CFString: Any] = [:]
    for (name, place, key) in KEEP { guard let v = exif[name] else { continue }
        if place == kCGImagePropertyTIFFDictionary { tiff[key] = v; continue }
        let parts = v.split(separator: "/").compactMap { Double($0) }, number = parts.count == 2 && parts[1] != 0 ? parts[0] / parts[1] : parts.first
        switch name { case "DateTimeOriginal": extra[key] = v; case "ISOSpeedRatings": extra[key] = number.map { [Int($0)] }; case "FocalLengthIn35mmFilm", "Flash": extra[key] = number.map { Int($0) }       // ImageIO drops them otherwise
        default: extra[key] = number }
    }
    let out = NSMutableData(); guard let d = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(d, image, [kCGImageDestinationLossyCompressionQuality: 0.95, kCGImagePropertyOrientation: 1, kCGImagePropertyTIFFDictionary: tiff, kCGImagePropertyExifDictionary: extra] as [CFString: Any] as CFDictionary)
    return CGImageDestinationFinalize(d) ? out as Data : nil
}

/// Any picture the system can open, upright and at most 4080 pixels long. One that Silverlab made says so in `about`.
func open(picture file: Data) -> PictureFrame? {
    guard let s = CGImageSourceCreateWithData(file as CFData, nil), let image = CGImageSourceCreateThumbnailAtIndex(s, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 4080] as CFDictionary),
          image.width >= 64 && image.height >= 64 else { return nil }
    let f = PictureFrame(pixels: pixels(image, image.width, image.height), width: image.width, height: image.height), all = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any] ?? [:]
    for (name, place, key) in KEEP { if let v = (all[place] as? [CFString: Any])?[key] { f.exif[name] = (v as? [Any]).map { "\($0.first ?? "")" } ?? "\(v)" } }
    if let t = all[kCGImagePropertyTIFFDictionary] as? [CFString: Any], t[kCGImagePropertyTIFFSoftware] as? String == "Silverlab" { f.about = t[kCGImagePropertyTIFFImageDescription] as? String }
    return f
}

/// A RAW photo ready to develop and how its lens bends, or nil if it can't be read. Several files are a burst, merged into one. `flash` says that the flash lit it.
func open(raw files: [Data], flash: Bool = false) -> (Frame, Lens)? {
    guard var f = Dng.read(file: files[0]) else { return nil }; let lens = Lens(dng: files[0])
    if files.count > 1, let first = f as? RawFrame {
        var rest = files.dropFirst().compactMap { (Dng.read(file: $0) as? RawFrame)?.data }.filter { $0.count == first.data.count }
        let m = Merge(first: first); m.addAll(frames: &rest); f = m.result(); f.exif = first.exif
    }
    // A flash lights its subject like daylight, however dark the room is, so its white balance must not expect lamps.
    if flash, f.ev < 10, let s = CGImageSourceCreateWithData(files[0] as CFData, nil), let d = (CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any])?[kCGImagePropertyDNGDictionary] as? [CFString: Any] {
        func numbers(_ key: CFString, _ n: Int) -> [Float]? { (d[key] as? [Double]).flatMap { $0.count == n ? $0.map { Float($0) } : nil } }
        let gain = numbers(kCGImagePropertyDNGAnalogBalance, 3) ?? [1, 1, 1]
        func colour(_ key: CFString) -> [Float]? { numbers(key, 9).map { m in (0..<9).map { m[$0] * gain[$0 / 3] } } }
        if let one = colour(kCGImagePropertyDNGColorMatrix1) {
            let shot = numbers(kCGImagePropertyDNGAsShotNeutral, 3).flatMap { n in n.allSatisfy { $0 > 0 } ? n : nil }, was = f
            let eye = Eye(light1: [3, 17, 24].contains(d[kCGImagePropertyDNGCalibrationIlluminant1] as? Int) ? 17 : 21, forward1: numbers(kCGImagePropertyDNGForwardMatrix1, 9), forward2: numbers(kCGImagePropertyDNGForwardMatrix2, 9), colour1: one, colour2: colour(kCGImagePropertyDNGColorMatrix2), shot: shot)
            if let r = f as? RawFrame { f = RawFrame.balanced(data: r.data, width: r.width, height: r.height, cfa: r.cfa, black: r.black, white: r.white, eye: eye, ev: 10, rotation: r.rotation) }
            else if let r = f as? FullFrame { f = FullFrame.balanced(data: r.data, width: r.width, height: r.height, black: r.black, white: r.white, eye: eye, ev: 10, rotation: r.rotation) }
            f.exif = was.exif
        }
    }
    if flash { f.exif["Flash"] = "1" }
    return (f, lens)
}
