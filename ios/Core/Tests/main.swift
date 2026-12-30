import Foundation
@testable import SilverCore

setvbuf(stdout, nil, _IOLBF, 0)
var failures = 0
func check(_ ok: Bool, _ what: @autoclosure () -> String) { if !ok { failures += 1; print("FAILED: \(what())") } }
func time<T>(_ name: String, _ work: () -> T) -> T { let t = DispatchTime.now().uptimeNanoseconds, v = work(); print("\(name): \((DispatchTime.now().uptimeNanoseconds - t) / 1_000_000) ms"); return v }

let args = CommandLine.arguments
if args.count > 2 && args[1] == "dng" {
    for path in args.dropFirst(2) { let d = try Data(contentsOf: URL(fileURLWithPath: path), options: .mappedIfSafe)
        let f = time(path.components(separatedBy: "/").last!) { Dng.read(file: d) }
        print("   ", f.map { "\(type(of: $0)) \($0.width)x\($0.height) ev \($0.ev) turn \($0.rotation) \($0.exif)" } ?? "can't be read") }
    exit(0)
}

compare(try Data(contentsOf: URL(fileURLWithPath: args.count > 2 && args[1] == "golden" ? args[2] : URL(fileURLWithPath: #filePath).deletingLastPathComponent().path + "/golden/golden.bin")))
if failures > 0 { print("\(failures) checks failed"); exit(1) }
print("All good")
