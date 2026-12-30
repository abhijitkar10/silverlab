import Foundation
@testable import SilverCore

setvbuf(stdout, nil, _IOLBF, 0)
var failures = 0
func check(_ ok: Bool, _ what: @autoclosure () -> String) { if !ok { failures += 1; print("FAILED: \(what())") } }

/// Times something `n` times. The first is what someone waits for just after opening the app.
func speed(_ name: String, _ n: Int = 6, _ work: () -> Void) {
    let t = (0..<n).map { _ in let t = DispatchTime.now().uptimeNanoseconds; work(); return (DispatchTime.now().uptimeNanoseconds - t) / 1_000_000 }
    print("speed \(name): first \(t[0]) ms, best \(t.min()!) ms")
}

let args = CommandLine.arguments
if args.count > 2 && args[1] == "dng" {      // Check dng a.dng b.dng: what the reader makes of real files
    for path in args.dropFirst(2) { var f: Frame?
        speed(path.components(separatedBy: "/").last!, 3) { f = Dng.read(file: try! Data(contentsOf: URL(fileURLWithPath: path), options: .mappedIfSafe)) }
        print("   ", f.map { "\(type(of: $0)) \($0.width)x\($0.height) ev \($0.ev) turn \($0.rotation) \($0.exif)" } ?? "can't be read") }
    exit(0)
}
if args.count > 1 && args[1] == "speed" {      // the same as GoldenTest.speed
    let f = day(4000, 3000, 90), dim = day(4000, 3000, 90, light: 0.08, ev: 2, noise: 0.03); _ = f.small; _ = dim.small
    for film in [PORTRAIT, STREET, CRISP, FUZZY] { speed("develop \(film.name)") { _ = Engine.develop(f: Engine.fit(f: f, film: film), film: film, gain: 1) } }
    speed("develop dim \(NIGHT.name)") { _ = Engine.develop(f: dim, film: NIGHT, gain: 8) }
    speed("quarter size") { _ = RawFrame(data: f.data, width: 4000, height: 3000, cfa: 2, black: f.black, white: f.white, gains: f.gains, matrix: f.matrix, ev: 9, rotation: 0).small }
    speed("dodge") { _ = dodge(f: f) }; let s = Scene(pixels: Engine.proof(f: f, film: PORTRAIT, gain: 1), f: f, people: true); speed("proof") { _ = Engine.proof(f: f, film: PORTRAIT, gain: 1) }; speed("recommend") { _ = recommend(s: s) }
    var px = Engine.develop(f: f, film: PORTRAIT, gain: 1); speed("edit and apply") { edit(s: s, grade: GRADES[1], strength: 0.7).apply(px: &px) }
    let m = Merge(first: dim); speed("merge one frame") { m.add(data: dim.data) }; speed("merge finish") { _ = m.result() }
    exit(0)
}

let golden = URL(fileURLWithPath: #filePath).deletingLastPathComponent().path + "/golden"
files(golden)
compare(try Data(contentsOf: URL(fileURLWithPath: args.count > 2 && args[1] == "golden" ? args[2] : golden + "/golden.bin")))
if failures > 0 { print("\(failures) checks failed"); exit(1) }
print("All good")
