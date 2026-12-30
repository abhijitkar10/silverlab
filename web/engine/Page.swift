import Foundation

// What the page can ask of the engine. worker.js is the other half. Memory the page fills comes from malloc and is let go here; memory
// handed back is let go by the page. Text is UTF-8 with a 0 at the end, one thing per line and tabs between its parts.

private var frame: Frame?, lens: Lens?, people = false
private var own: [Grade] = []
/// What editing the open photo needs, kept while only the edit changes.
private struct Desk { let film: Film, ev: Float, people: Bool, grades: Int, light: [Float], scene: Scene, picks: [Pick] }
private var desk: Desk?
private var width = 0, height = 0, about = ""

private func hand(_ s: String) -> UnsafeMutablePointer<CChar> { strdup(s) }
private func looks() -> [Film] { frame?.raw == false ? [ORIGINAL] + LOOKS : LOOKS }
private func film(_ name: UnsafeMutablePointer<CChar>) -> Film { defer { free(name) }; let n = String(cString: name); return (LOOKS + [ORIGINAL]).first { $0.name == n } ?? PORTRAIT }
private func show(_ f: Frame, _ l: Lens?) { frame = f; lens = l; desk = nil }

/// Every look: group, name, what it's like, best for, avoid, tip.
@_cdecl("allLooks") public func allLooks() -> UnsafeMutablePointer<CChar> {
    let groups = [("Films", FILMS), ("Digital cameras", DIGICAMS), ("Home movies", CAMCORDERS)]
    return hand(groups.flatMap { g in g.1.map { f in [g.0, f.name, f.like, f.best, f.avoid, f.tip].joined(separator: "\t") } }.joined(separator: "\n"))
}

/// Opens a RAW file. 0 means it can't be read.
@_cdecl("openRaw") public func openRaw(_ p: UnsafeMutableRawPointer, _ n: Int) -> Int32 {
    defer { free(p) }; frame = nil; desk = nil
    let file = Data(reading: UnsafeRawBufferPointer(start: p, count: n)); guard let f = Dng.read(file: file) else { return 0 }
    show(f, Lens(dng: file)); return 1
}
/// Opens a finished picture, as red, green, blue and see-through bytes from a canvas.
@_cdecl("openPicture") public func openPicture(_ p: UnsafeMutablePointer<UInt32>, _ w: Int, _ h: Int) {
    frame = nil; desk = nil
    let px = [UInt32](unsafeUninitializedCapacity: w * h) { out, n in for i in 0..<w * h { out[i] = swapped(p[i]) }; n = w * h }
    free(p); show(PictureFrame(pixels: px, width: w, height: h), nil)
}
/// Red and blue trade places, and nothing is see-through.
@inline(__always) private func swapped(_ p: UInt32) -> UInt32 { 0xff000000 | (p & 0xff) << 16 | p & 0xff00 | p >> 16 & 0xff }

/// About the open photo: whether it's RAW, the films that suit its light, and then its camera details.
@_cdecl("details") public func details() -> UnsafeMutablePointer<CChar> {
    guard let f = frame else { return hand("") }
    return hand((["raw\t\(f.raw ? 1 : 0)", "suits\t" + (f.raw ? suggest(ev: f.ev).map(\.name).joined(separator: ",") : "")] + f.exif.sorted { $0.key < $1.key }.map { "\($0.key)\t\($0.value.filter { !$0.isNewline && $0 != "\t" })" }).joined(separator: "\n"))
}

/// Adds a .cube file as a grade. Answers why it can't, or nothing.
@_cdecl("addLut") public func addLut(_ name: UnsafeMutablePointer<CChar>, _ text: UnsafeMutablePointer<CChar>) -> UnsafeMutablePointer<CChar> {
    defer { free(name); free(text) }
    do { let lut = try Lut.read(lines: String(cString: text).split(whereSeparator: \.isNewline)); own.append(Grade(String(cString: name), "Your LUT", { _ in 0.3 }, lut.paint)); return hand("") }
    catch { return hand((error as? LocalizedError)?.errorDescription ?? "That isn't a LUT file Silverlab can read") }
}

private func ready(_ f: Frame, _ film: Film, _ ev: Float) -> Desk {
    if let d = desk, d.film === film && d.ev == ev && d.people == people && d.grades == own.count { return d }
    let light = dodge(f: f), px = Engine.proof(f: f, film: film, gain: Engine.meter(f: f, film: film) * exp2(ev), light: light), s = Scene(pixels: px, f: f, people: people)
    let d = Desk(film: film, ev: ev, people: people, grades: own.count, light: light, scene: s, picks: recommend(s: s, grades: GRADES + own)); desk = d; return d
}

/// The edits for the open photo, best first: name, what it does, and how strong to use it.
@_cdecl("grades") public func grades(_ name: UnsafeMutablePointer<CChar>, _ ev: Float, _ withPeople: Int32) -> UnsafeMutablePointer<CChar> {
    let film = film(name); guard let f = frame else { return hand("") }; people = withPeople != 0
    return hand(ready(f, film, ev).picks.map { "\($0.grade.name)\t\($0.grade.about)\t\($0.strength)" }.joined(separator: "\n"))
}

/**
 Develops the open photo and hands back its pixels for a canvas, upright: `pictureWidth` x `pictureHeight` of them. `quick` makes a
 quarter-size one without grain. `grade` is an edit's name, "" for none. As `Model.develop` in the iPhone app.
 */
@_cdecl("develop") public func develop(_ name: UnsafeMutablePointer<CChar>, _ ev: Float, _ grade: UnsafeMutablePointer<CChar>, _ strength: Float, _ quick: Int32) -> UnsafeMutablePointer<UInt32>? {
    let film = film(name), edit = String(cString: grade); free(grade); guard let f = frame else { return nil }
    let gain = Engine.meter(f: f, film: film) * exp2(ev), g = (GRADES + own).last { $0.name == edit }, d = g.map { _ in ready(f, film, ev) }
    var px: [UInt32], w = f.width / Q, h = f.height / Q
    if quick != 0 { px = Engine.proof(f: f, film: film, gain: gain, light: d?.light) }
    else { let s = Engine.fit(f: f, film: film); w = s.width; h = s.height; px = Engine.develop(f: s, film: film, gain: gain, light: d.map { s === f ? $0.light : dodge(f: s) }) }
    if let g, let d { SilverPage.edit(s: d.scene, grade: g, strength: strength).apply(px: &px) }
    about = film.name + (ev == 0 ? "" : ", \(ev > 0 ? "+" : "-")\(Int((abs(ev) * 10).rounded()) / 10).\(Int((abs(ev) * 10).rounded()) % 10) EV") + (g.map { ", \($0.name) \(Int((strength * 100).rounded()))%" } ?? "")
    if let lens {
        let e = Look.ease(mm: Int(f.exif["FocalLengthIn35mmFilm"] ?? "") ?? 0)
        if e != nil || !lens.warp.isEmpty { px = straight(px, w, h) { x, y in let p = e.map { Look.bend(e: $0, x: x, y: y, w: Float(w), h: Float(h)) } ?? (x, y); return lens.bend(p.0, p.1, Float(w), Float(h)) } }
    }
    let turn = f.rotation, side = turn % 180 != 0; width = side ? h : w; height = side ? w : h
    let out = malloc(w * h * 4)!.bindMemory(to: UInt32.self, capacity: w * h)
    px.withUnsafeBufferPointer { px in for y in 0..<height {
        let (start, step) = switch turn { case 90: ((h - 1) * w + y, -w); case 180: ((h - 1 - y) * w + w - 1, -1); case 270: (w - 1 - y, w); default: (y * w, 1) }
        for x in 0..<width { out[y * width + x] = swapped(px[start + x * step]) }
    } }
    return out
}
@_cdecl("pictureWidth") public func pictureWidth() -> Int { width }
@_cdecl("pictureHeight") public func pictureHeight() -> Int { height }
@_cdecl("pictureAbout") public func pictureAbout() -> UnsafeMutablePointer<CChar> { hand(about) }
