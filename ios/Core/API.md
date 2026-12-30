# Silverlab's photo engine in Swift

The Kotlin engine, with the same names. Argument labels are the Kotlin parameter names. Compile `ios/Core/*.swift` straight
into the app and leave out `ios/Core/Tests`. Everything has internal access, so there is nothing to import.

- Pictures are `[UInt32]`, `0xAARRGGBB`, row by row from the top left. In memory that is B, G, R, A: for a `CGImage` use
  `CGBitmapInfo.byteOrder32Little` with `CGImageAlphaInfo.noneSkipFirst`.
- Sensor data is `[UInt16]`, without padding at the end of rows: exactly `width * height` numbers. Wrong sizes stop the app.
- `Engine.develop` answers in the frame's own orientation. `Frame.rotation` is how far to turn it clockwise.
- Every call blocks, uses all cores, and may be made from any thread. Keep them off the main one.
- Use an optimised build to judge speed: without optimisation the engine is many times slower.
- `film` is compared by identity: always pass `PORTRAIT`, `LOOKS[i]` and so on.

Two names that meet others inside SwiftUI files: `Scene` here is the class below, so write `some SwiftUI.Scene` for the app's
body, and inside a `View` the global `brightness(aperture:seconds:iso:)` needs the module name in front of it.

## Frame.swift

```swift
let Q = 4                                                   // light maps and proofs are 1/4 size
func brightness(aperture: Double, seconds: Double, iso: Double) -> Float        // EV at ISO 100

class Frame {                                               // abstract
    let width: Int, height: Int, ev: Float, rotation: Int
    var seed: Int                                           // picks the grain; random within Int32
    var raw: Bool { get }                                   // from the sensor, not a finished picture
    var exif: [String: String]
    var gain: Float? { get }                                // exposure for frames that shouldn't be metered
    var small: [Float] { get }                              // interleaved linear Rec.2020, width / Q x height / Q
    func rows(y0: Int, y1: Int) -> [Float]
}
final class SoftFrame: Frame { }                            // what Engine.fit makes for small film and camcorders
final class PictureFrame: Frame {
    let pixels: [UInt32]
    var about: String?                                      // film and exposure Silverlab already gave it
    init(pixels: [UInt32], width: Int, height: Int)
}
final class RawFrame: Frame {
    let data: [UInt16], cfa: Int, black: [Float], white: Float, gains: [Float], matrix: [Float]
    init(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float, gains: [Float], matrix: [Float], ev: Float, rotation: Int)
    static let MOSAIC: [[Int]]                              // cfa 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR; black is in the same 2x2 order
    static func balanced(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float, eye: Eye, ev: Float, rotation: Int) -> RawFrame
    static func grid(data: [UInt16], width: Int, height: Int, cfa: Int, black: [Float], white: Float) -> [Float]     // 48 x 36 RGB, for White and Exposure
    static func gains(neutral: [Float]) -> [Float]
    static func colour(neutral: [Float], light1: Int, dayForward: [Float]?, warmForward: [Float]?, dayColour: [Float]?, warmColour: [Float]?) -> [Float]
    static func times(a: [Float], b: [Float]) -> [Float]    // 3x3
}
```

```swift
final class FullFrame: Frame {                              // three colours at every pixel: ProRAW and other merged RAW. raw is true
    let data: [UInt16], black: [Float], white: Float, gains: [Float], matrix: [Float]
    init(data: [UInt16], width: Int, height: Int, black: [Float], white: Float, gains: [Float], matrix: [Float], ev: Float, rotation: Int)     // data is RGBRGB, black has 3
    static func balanced(data: [UInt16], width: Int, height: Int, black: [Float], white: Float, eye: Eye, ev: Float, rotation: Int) -> FullFrame
}
```

To ask whether a photo came from the sensor use `f.raw`, never `f is RawFrame`.

## Dng.swift

```swift
enum Dng { static func read(file: Data) -> Frame? }
```

Opens DNG files from any phone, as a `RawFrame` or a `FullFrame` with `rotation`, `ev` and `exif` (Android's Exif names: `Make`, `Model`,
`DateTime`, `DateTimeOriginal`, `ExposureTime`, `FNumber`, `ISOSpeedRatings`, `FocalLength` as `6810/1000`, `FocalLengthIn35mmFilm`). nil means it can't be
read, whatever the reason: another kind of file, a packing we don't know, or damage. Fall back to the system's picture then. Load big
files with `Data(contentsOf: url, options: .mappedIfSafe)`. Big photos come back averaged down to 16 megapixels or less, or 12 when
the phone has under 1 GB of memory left for the app.

## Engine.swift

```swift
enum Engine {
    static func prepare(film: Film, longEdge: Int)          // warms up tables and crystals; call in the background when a film is picked
    static func fit(f: Frame, film: Film) -> Frame          // first of all, before meter, dodge, proof and develop
    static func meter(f: Frame, film: Film) -> Float        // the gain
    static func meter(luma: [Float], ev: Float, film: Film) -> Float
    static func proof(f: Frame, film: Film, gain: Float, light: [Float]? = nil) -> [UInt32]                      // width / Q x height / Q, no grain
    static func develop(f: Frame, film: Film, gain: Float, seed: Int? = nil, light: [Float]? = nil) -> [UInt32]  // seed nil means f.seed
    static func patch(film: Film, r: Float, g: Float, b: Float) -> UInt32
    static func speckles(film: Film, width: Int) -> [[Float]]                                                    // three 512 x 512 tiles
    static func stock(film: Film) -> Stock
}
```

`ORIGINAL` only works with a `PictureFrame`. A photo from the sensor, start to finish:

```swift
let raw = RawFrame.balanced(data: ..., eye: eye, ev: ev, rotation: rotation)
let f = Engine.fit(f: raw, film: film)
let light = dodge(f: f)                                                                 // only for Auto edit
let gain = Engine.meter(f: f, film: film) * exp2(stops)
var px = Engine.develop(f: f, film: film, gain: gain, light: light)                     // f.width x f.height
let scene = Scene(pixels: Engine.proof(f: f, film: film, gain: gain, light: light), f: f, people: faces > 0)
let pick = recommend(s: scene)[0]
edit(s: scene, grade: pick.grade, strength: pick.strength).apply(px: &px)
```

## Films.swift

```swift
final class Film: Hashable {
    let name, like, best, avoid, tip: String
    let curves: [[Float]], rms: [Float], grainUm: Float, edge: Float, contrast: [Float], sat: Float, balance: [Float], halation: [Float]
    let bw: [Float]?, reversal: Bool, digital: Digital?, frameUm: Float, width: Int, soft: Float
    var headroom: Float { get }
}
final class Digital { let mix: [Float], clip: Float, tape: Tape? }
final class Tape { let soft, smear, late, ring, noise, speckle, sway: Float }

let PORTRAIT, GOLDEN, VIVID, NIGHT, CHROME, STREET, CRISP, PUNCHY, SUNNY, MELLOW, REEL, FUZZY, FAMILY, TAPE, ORIGINAL: Film
let FILMS, DIGICAMS, CAMCORDERS, LOOKS: [Film]
let SHOTS: [(String, Film)]
func natural(pixels: [UInt32]) -> Bool
func suggest(ev: Float, faces: Int = 0, natural: Bool = false) -> [Film]
```

## Light.swift

```swift
final class Eye: CustomStringConvertible {
    let light1: Int, forward1, forward2: [Float]?, colour1: [Float], colour2, shot: [Float]?
    init(light1: Int, forward1: [Float]?, forward2: [Float]?, colour1: [Float], colour2: [Float]?, shot: [Float]? = nil)
                    // light1 is an Exif lamp code: 17 or 21. shot is the file's AsShotNeutral, three numbers above 0
    func matrix(neutral: [Float]) -> [Float]
    static func of(text: String) -> Eye                     // reads back `description`
}
enum White { static func estimate(grid: [Float], ev: Float, eye: Eye) -> [Float] }
enum Exposure {
    static func change(grid: [Float], weight: (Int) -> Float = { _ in 1 }) -> Float
    static func mains(zone: String) -> Double               // TimeZone.current.identifier
    static func shutter(light: Double, usual: Double, longest: Double, beat: Double, times: ClosedRange<Double>, isos: ClosedRange<Int>) -> (Double, Int)
}
```

## Merge.swift

```swift
final class Merge {
    init(first: RawFrame)
    func add(data: [UInt16])
    func addAll(frames: inout [[UInt16]])                   // empties the list as it goes, to save memory
    func result() -> RawFrame
    var depth: Float { get }
    static func frames(ev: Float) -> Int
}
```

## Grade.swift

```swift
final class Grade { let name: String, about: String }
let GRADES: [Grade]
final class Scene { init(pixels: [UInt32], f: Frame, people: Bool); let people: Bool; let night, warm, green, blue, bright, range, colour, vivid, low, high: Float }
final class Pick { let grade: Grade, strength: Float, score: Float }
final class Lut {
    let size: Int, data: [Float]                            // size^3 x 3, red fastest
    init(size: Int, data: [Float])
    func apply(px: inout [UInt32])
    func paint(c: inout SIMD3<Float>)
    static func bake(size: Int = 33, paint: (inout SIMD3<Float>) -> Void) -> Lut
    static func read<S: Sequence>(lines: S) throws -> Lut where S.Element: StringProtocol
}
func dodge(f: Frame, amount: Float = 1) -> [Float]          // f.width / Q x f.height / Q
func edit(s: Scene, grade: Grade, strength: Float) -> Lut
func recommend(s: Scene, grades: [Grade] = GRADES) -> [Pick]
```

For `Lut.read` split the file with `text.split(whereSeparator: \.isNewline)`, which also handles Windows line ends. The error's
`localizedDescription` is the reason to show.

## Poses.swift

```swift
final class Pose { let file, scene, name, tip: String }
func poses(list: String) -> [Pose]                          // the text of src/main/assets/poses/list.tsv; pictures are poses/<file>.webp
let SCENES: [(String, String)]
func scenes(faces: Int, selfie: Bool) -> [(String, String)]
```

## Look.swift

```swift
enum Look {
    static let WIDTH = 1440, TILE = 512
    final class Recipe { let film: Film; let numbers: [String: [Float]]; let grain: [UInt8] }     // grain is TILE x TILE, R G B A
    static func recipe(film: Film) -> Recipe
    static func moment(film: Film, seconds: Float) -> [String: [Float]]                          // at0 at1 at2 phase shake
    static func place(rotation: Int, mirror: Bool = false) -> [Float]                            // 4x4, column by column
    static func move(m: [Float], x: Float, y: Float) -> (Float, Float)
    static func ease(mm: Int, back: Bool = true) -> [Float]?
    static func bend(e: [Float], x: Float, y: Float, w: Float, h: Float) -> (Float, Float)
    static func along(turn: Int) -> [Float]
}
```

`numbers` has the uniforms of the Kotlin shader by name: `sat mono slide edge clip um soft tape smear late ring sway bits` (one
number each) and `balance bw hal rough contrast grey slope m0 m1 m2 d0 d1 d2 s0 s1 s2 w0 w1 w2` (three each).

## Checking

`cd ios && swift run -c release Check` compares everything with what the Kotlin made (`Tests/golden`) and tries good and damaged files.
`Check speed` times a 12 megapixel photo, `Check dng <files>` says what the reader makes of real ones. New references come from
`GoldenTest.kt`, run with `-Dgolden=<file>`.
