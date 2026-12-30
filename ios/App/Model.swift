import AudioToolbox
import Photos
import SwiftUI
import Vision

let PLAIN = Grade("None", "Film only", { _ in 0 }, { _ in }), BEST = Grade("Auto", "Best match", { _ in 0 }, { _ in }), ADD = Grade("Add LUT", "Your .cube file", { _ in 0 }, { _ in })

/// A finished photo at full size, and what it was made from.
final class Print {
    let image: CGImage, frame: Frame, about: String; var saved = false
    init(_ image: CGImage, _ frame: Frame, _ about: String) { self.image = image; self.frame = frame; self.about = about }
    func file() -> Data? { jpeg(image, exif: frame.exif, about: about) }
}
/// What editing one photo needs: evened-out light, what's in it, and the grades ranked for it.
final class Desk {
    let frame: Frame, film: Film, ev: Float, known: Int, light: [Float], scene: Scene, picks: [Pick]
    init(_ frame: Frame, _ film: Film, _ ev: Float, _ known: Int, _ light: [Float], _ scene: Scene, _ picks: [Pick]) { self.frame = frame; self.film = film; self.ev = ev; self.known = known; self.light = light; self.scene = scene; self.picks = picks }
}
/// One way to develop a photo.
struct Recipe { var film: Film, ev: Float = 0, grade = PLAIN, strength: Float = 1 }

@MainActor final class Model: ObservableObject {
    enum Page { case review, compare, settings, guide, poses, privacy, licences }
    @Published var pages: [Page] = [] { didSet { rest() } }
    @AppStorage("film") private var filmName = PORTRAIT.name
    @AppStorage("raw") var saveRaw = false
    @AppStorage("ease") var ease = true { didSet { start() } }
    @AppStorage("edit") var autoEdit = false
    @AppStorage("grid") var grid = false
    @AppStorage("flash") var flash = 0             // off, auto or on
    @AppStorage("beep") var beep = true

    // ---- The camera ----

    let layer = CAMetalLayer(), live: Live, camera: Camera
    @Published var film = PORTRAIT
    @Published var ev: Float = 0 { didSet { let v = ev; live.set { $0.ev = v } } }
    @Published private(set) var cam: Cam?
    @Published private(set) var source = Source.raw
    @Published private(set) var allowed: Bool?
    @Published private(set) var hints: [Film] = []
    @Published private(set) var turn = 0
    @Published var timer = 0
    /// Seconds left before a timed photo, if one is coming.
    @Published private(set) var count: Int?
    /// Whether a photo is being taken, and whether it takes long enough to say so.
    @Published private(set) var taking = false
    @Published private(set) var hold = false
    @Published private(set) var message: String?
    private var light: Float = 8, faces = 0, leafy = false, lately: [Film] = [], tick: Task<Void, Never>?, hush: Task<Void, Never>?, resting = false, told = Set<String>()

    init() {
        if UserDefaults.standard.bool(forKey: "reset"), let id = Bundle.main.bundleIdentifier { UserDefaults.standard.removePersistentDomain(forName: id); try? FileManager.default.removeItem(at: Self.folder) }     // for the tests
        live = Live(layer: layer); camera = Camera(live: live)
        film = LOOKS.first { $0.name == filmName } ?? PORTRAIT; live.wear(film); cam = camera.cams.first { !$0.front && $0.label == "1x" } ?? camera.cams.first
        // There is one model for as long as the app runs, so these may hold on to it.
        live.onNatural = { n in Task { @MainActor in self.leafy = n } }
        camera.onLight = { v, n in Task { @MainActor in self.lit(v, n) } }
        camera.onTurn = { t in Task { @MainActor in self.turn = t; self.live.set { $0.along = Look.along(turn: t) } } }
        camera.onSource = { c, s in Task { @MainActor in self.found(s, c) } }
        camera.onShot = { c in Task { @MainActor in self.received(c) } }
        camera.onError = { e in Task { @MainActor in self.ready(); self.say(e) } }
        let film = film; darkroom.async { Engine.prepare(film: film, longEdge: 4032) }
        for file in Self.lutFiles() { if let text = try? String(contentsOf: file, encoding: .utf8), let g = try? Self.lut(file.deletingPathExtension().lastPathComponent, text) { luts.append(g) } }
        if let d = try? Data(contentsOf: Self.last) { thumb = UIImage(data: d)?.preparingThumbnail(of: CGSize(width: 300, height: 400)) }
        if live.chip == nil { say("This iPhone can't show the live look. Photos still work.") }
    }

    func begin() { Camera.ask { ok in self.allowed = ok; self.start() } }
    func start() {
        guard allowed == true, !resting, let cam else { return }
        let e = ease ? Look.ease(mm: cam.mm) : nil; live.set { $0.ease = e }; camera.open(cam, previewing: layer)
    }
    func pause() { cancel(); camera.close() }
    /// Turns the camera off while another screen covers the viewfinder, once any photo is in, to save battery and heat.
    private func rest() { let off = !pages.isEmpty && !taking; if off != resting { resting = off; if off { pause() } else { start() } } }
    func use(_ c: Cam) { if c != cam { cam = c; start() } }
    private func found(_ s: Source, _ c: Cam) {
        source = s; if s == .raw || !told.insert(c.id).inserted { return }
        say(s == .merged ? "The \(c.label) camera doesn't give apps plain RAW, so photos start from Apple ProRAW, which the iPhone has already merged and cleaned up." : "The \(c.label) camera doesn't give apps RAW, so its photos use the iPhone's own processing.")
    }
    private func lit(_ v: Float, _ n: Int) {
        light = v; faces = n; let s = suggest(ev: v, faces: n, natural: leafy)
        if s == lately { if hints != s { hints = s } } else { lately = s }          // wait for two in a row, so it doesn't flicker
    }
    func choose(_ f: Film) { film = f; filmName = f.name; live.wear(f); darkroom.async { Engine.prepare(film: f, longEdge: 4032) } }
    /// Focuses where the viewfinder was tapped, 0 to 1 from its top left.
    func focus(_ x: Float, _ y: Float) {
        guard let cam else { return }; let (ex, ey) = (ease ? Look.ease(mm: cam.mm) : nil).map { Look.bend(e: $0, x: x, y: y, w: 3, h: 4) } ?? (x, y), at = Look.move(m: Look.place(rotation: 90, mirror: cam.front), x: ex, y: ey); camera.focus(at.0, at.1)
    }

    /// The film to show first in the guide.
    private(set) var guideAt: Film?
    func guide(at f: Film?) { guideAt = f; pages = [.guide] }

    func say(_ s: String) {
        message = s; UIAccessibility.post(notification: .announcement, argument: s); hush?.cancel()
        hush = Task { try? await Task.sleep(for: .seconds(max(4, Double(s.count) / 12))); if !Task.isCancelled { message = nil } }        // as long as it takes to read
    }
    func dismiss() { hush?.cancel(); message = nil }

    private func cancel() { tick?.cancel(); tick = nil; count = nil }
    /// The shutter button, or a volume button: takes a photo, starts the timer, or stops it.
    func shoot() {
        if count != nil { return cancel() }; if taking || allowed != true || !pages.isEmpty { return }
        if timer == 0 { return expose() }
        tick = Task { for i in stride(from: timer, to: 0, by: -1) { count = i; if beep { AudioServicesPlaySystemSound(1103) }; try? await Task.sleep(for: .seconds(1)); if Task.isCancelled { return } }; count = nil; expose() }
    }
    private func expose() {
        let lamp = cam?.flash == true && (flash == 2 || flash == 1 && light < 5), frames = lamp || source != .raw ? 1 : Merge.frames(ev: light)
        if pending >= (frames > 1 ? 1 : 3) { return say("Still developing. Try again in a moment.") }          // bursts need a lot of memory
        taking = true; hold = frames > 1 || lamp; UIImpactFeedbackGenerator(style: .medium).impactOccurred(); camera.shoot(frames: frames, flash: lamp)
    }
    private func ready() { taking = false; hold = false; rest() }

    // ---- The darkroom ----

    /// Slow work, one photo at a time, and quick looks at new photos, which don't wait for it.
    private let darkroom = DispatchQueue(label: "darkroom", qos: .userInitiated), table = DispatchQueue(label: "table", qos: .userInitiated)
    @Published private(set) var pending = 0
    @Published private(set) var thumb: UIImage?
    /// The open photo, kept so it can be developed again on another film.
    @Published private(set) var shot: Frame?
    @Published private(set) var recipe = Recipe(film: PORTRAIT)
    /// The open photo as far as it's developed: a quarter of the size at first, and then `print`.
    @Published private(set) var shown: CGImage?
    @Published private(set) var print: Print?
    @Published private(set) var picks: [Pick]?
    @Published var editing = false
    /// Whether the open photo was changed, and not saved since.
    @Published private(set) var changed = false
    /// What to do once an unsaved change is saved or thrown away.
    @Published var leaving: (() -> Void)?
    @Published private(set) var luts: [Grade] = []
    private var lens: Lens?
    private nonisolated(unsafe) var job = 0, desk: Desk?          // only ever compared, and only used in the darkroom

    nonisolated static let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Silverlab"), last = folder.appendingPathComponent("last.jpg")

    private func received(_ c: Catch) {
        ready(); pending += 1; let recipe = Recipe(film: film, ev: ev, grade: autoEdit ? BEST : PLAIN), ease = ease
        if saveRaw && c.source != .phone { Self.keep(c.files[0], raw: true) { if $0 != nil { self.say("Couldn't save the RAW file. \($0!)") } } }
        table.async { [self] in
            func read(_ files: [Data]) -> (Frame, Lens?)? { c.source == .phone ? nil : open(raw: files, flash: c.flash) }
            guard let (first, lens) = read([c.files[0]]) ?? open(picture: c.files[0]).map({ ($0, c.source == .phone ? Lens(dng: Data()) : nil) }) else { return DispatchQueue.main.async { [self] in pending -= 1; say("Couldn't read that photo") } }
            let quick = Self.look(first, lens, ease, Engine.proof(f: first, film: recipe.film, gain: Engine.meter(f: first, film: recipe.film) * exp2(recipe.ev)), Q)
            DispatchQueue.main.async { [self] in
                thumb = UIImage(cgImage: quick); show(first, lens, recipe); shown = quick; if c.files.count == 1 { develop(recipe, save: true); pending -= 1; return }
                let mine = job; darkroom.async { [self] in
                    let f = read(c.files)?.0 ?? first; DispatchQueue.main.async { [self] in 
                        if mine == job { show(f, lens, recipe); develop(recipe, save: true) } else {
                            develop(recipe, of: f, lens, save: true); if shot === first { shot = f; develop(self.recipe, save: false) }        // already being edited: go on with the cleaner one
                        }
                        pending -= 1
                    }
                }
            }
        }
    }
    private func show(_ f: Frame, _ l: Lens?, _ r: Recipe) { job += 1; shot = f; lens = l; recipe = r; print = nil; picks = nil; changed = false; editing = r.grade !== PLAIN }

    /// Opens a RAW file or ordinary picture to develop.
    func load(_ read: @escaping () async -> Data?) {
        pending += 1
        Task { let data = await read(); let edit = autoEdit, film = film
            table.async { [self] in
                let raw = data.flatMap { open(raw: [$0]) }, f: Frame? = raw?.0 ?? data.flatMap(open(picture:)), kind = data.flatMap { CGImageSourceCreateWithData($0 as CFData, nil) }.flatMap(CGImageSourceGetType) as String?
                DispatchQueue.main.async { [self] in
                    pending -= 1; guard let f else { return say("Silverlab can't read that file") }
                    if raw == nil, let kind, UTType(kind)?.conforms(to: .rawImage) == true { say("Silverlab can't read this kind of RAW, so the iPhone's own version of it is used") }
                    // A photo from this app already has its film, and perhaps its edit.
                    let about = (f as? PictureFrame)?.about, r = Recipe(film: about != nil ? ORIGINAL : film, grade: edit && about?.hasSuffix("%") != true ? BEST : PLAIN)
                    show(f, raw?.1, r); shown = nil; develop(r, save: false); if pages.last != .review { pages = [.review] }
                }
            }
        }
    }
    func load(_ url: URL) { leave { self.load { let mine = url.startAccessingSecurityScopedResource(); defer { if mine { url.stopAccessingSecurityScopedResource() } }; return try? Data(contentsOf: url) } } }
    /// Opens the last photo: the one in memory, or after a restart the copy kept for this.
    func openLast() { if shot != nil { pages = [.review] } else if thumb != nil { load(Self.last) } else { say("No photos yet") } }

    /// Turns a developed photo or proof upright, with its lens put right. `part` is how much smaller it is than the frame.
    private nonisolated static func look(_ f: Frame, _ lens: Lens?, _ ease: Bool, _ px: [UInt32], _ part: Int = 1, size: Int = .max, w: Int? = nil, h: Int? = nil) -> CGImage {
        let w = w ?? f.width / part, h = h ?? f.height / part, e = ease && lens != nil ? Look.ease(mm: Int(f.exif["FocalLengthIn35mmFilm"] ?? "") ?? 0) : nil
        let bend: ((Float, Float) -> (Float, Float))? = e == nil && lens?.warp.isEmpty != false ? nil : { x, y in
            let p = e.map { Look.bend(e: $0, x: x, y: y, w: Float(w), h: Float(h)) } ?? (x, y); return lens?.bend(p.0, p.1, Float(w), Float(h)) ?? p }
        return upright(px, w, h, turn: f.rotation, size: size, bend: bend)
    }

    /// Gets a photo ready to edit, unless the last one still fits. Runs in the darkroom.
    private nonisolated func ready(_ f: Frame, _ r: Recipe, _ own: [Grade]) -> Desk {
        let known = own.map { ObjectIdentifier($0) }.hashValue; if let d = desk, d.frame === f && d.film === r.film && d.ev == r.ev && d.known == known { return d }
        let light = dodge(f: f), px = Engine.proof(f: f, film: r.film, gain: Engine.meter(f: f, film: r.film) * exp2(r.ev), light: light), find = VNDetectFaceRectanglesRequest()
        try? VNImageRequestHandler(cgImage: upright(px, f.width / Q, f.height / Q, turn: f.rotation)).perform([find])
        let s = Scene(pixels: px, f: f, people: find.results?.isEmpty == false), d = Desk(f, r.film, r.ev, known, light, s, recommend(s: s, grades: GRADES + own)); desk = d; return d
    }

    func develop(_ r: Recipe, save: Bool) { guard let shot else { return }; recipe = r; print = nil; develop(r, of: shot, lens, save: save) }
    private func develop(_ r: Recipe, of f: Frame, _ lens: Lens?, save: Bool) {
        let mine = f === shot ? job + 1 : -1, ease = ease, own = luts; if mine > 0 { job = mine }; pending += 1
        darkroom.async { [self] in
            // Skip looks the user has already moved past; never skip a new photo.
            if !save && mine != job { return DispatchQueue.main.async { [self] in pending -= 1 } }
            let gain = Engine.meter(f: f, film: r.film) * exp2(r.ev), d = r.grade === PLAIN ? nil : ready(f, r, own), pick = d.map { d in r.grade === BEST ? (d.picks[0].grade, d.picks[0].strength) : (r.grade, r.strength) }, lut = pick.map { edit(s: d!.scene, grade: $0.0, strength: $0.1) }
            if !save {          // a quick look first
                var px = Engine.proof(f: f, film: r.film, gain: gain, light: d?.light); lut?.apply(px: &px); let quick = Self.look(f, lens, ease, px, Q)
                DispatchQueue.main.async { [self] in if mine == job { shown = quick } }
            }
            let s = Engine.fit(f: f, film: r.film); var px = Engine.develop(f: s, film: r.film, gain: gain, light: d.map { s === f ? $0.light : dodge(f: s) }); lut?.apply(px: &px)
            let about = (r.film === ORIGINAL ? (f as? PictureFrame)?.about ?? r.film.name : r.film.name) + (r.ev == 0 ? "" : ", " + stops(r.ev)) + (pick.map { ", \($0.0.name) \(Int(($0.1 * 100).rounded()))%" } ?? "")
            let print = Print(Self.look(f, lens, ease, px, size: r.film.width, w: s.width, h: s.height), f, about)
            DispatchQueue.main.async { [self] in
                pending -= 1
                if mine == job { shown = print.image; self.print = print; if let d { picks = d.picks }; if let pick { recipe.grade = pick.0; recipe.strength = pick.1 } }
                if save { self.save(print) }            // after it's on the screen
            }
        }
    }
    /// Makes a change that is worth asking about before it's lost.
    func change(_ edit: (inout Recipe) -> Void) { var r = recipe; edit(&r); changed = true; develop(r, save: false) }
    func grade(_ g: Grade) { let known = picks?.first { $0.grade === g }?.strength; change { $0.grade = g; if let known { $0.strength = known } } }
    /// The first look at a photo's edits applies the best one.
    func tab(edit on: Bool) { editing = on; if on && recipe.grade === PLAIN && picks == nil { grade(BEST) } }

    func save(_ p: Print, then: @escaping () -> Void = {}) {
        if p.saved { return then() }; p.saved = true; if p === print { changed = false }; pending += 1
        thumb = UIImage(cgImage: p.image).preparingThumbnail(of: CGSize(width: 300, height: 300 * p.image.height / p.image.width))
        darkroom.async { [self] in
            let file = p.file(); if let file { try? FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true); try? file.write(to: Self.last) }
            @MainActor func done(_ trouble: String?) { pending -= 1; if let trouble { p.saved = false; if p === print { changed = true }; say("Couldn't save the photo. \(trouble)") } else { then() } }
            DispatchQueue.main.async { if let file { Self.keep(file, raw: false, done) } else { done("Is storage full?") } }
        }
    }
    /// Adds a file to Photos, and says what went wrong, if anything did.
    private static func keep(_ file: Data, raw: Bool, _ done: @escaping @MainActor (String?) -> Void) {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { ok in
            guard ok == .authorized || ok == .limited else { return DispatchQueue.main.async { done("Silverlab isn't allowed to add to Photos. Allow it in Settings, Apps, Silverlab. Until then only your last photo is kept, inside Silverlab.") } }
            PHPhotoLibrary.shared().performChanges {
                let o = PHAssetResourceCreationOptions(); o.originalFilename = Self.name() + (raw ? ".dng" : ".jpg"); o.uniformTypeIdentifier = raw ? "com.adobe.raw-image" : UTType.jpeg.identifier
                PHAssetCreationRequest.forAsset().addResource(with: .photo, data: file, options: o)
            } completionHandler: { ok, e in DispatchQueue.main.async { done(ok ? nil : "Is storage full? (\(e?.localizedDescription ?? "no reason given"))") } }
        }
    }
    nonisolated static func name() -> String { let f = DateFormatter(); f.locale = Locale(identifier: "en_US_POSIX"); f.dateFormat = "yyyyMMdd_HHmmss_SSS"; return "SL_" + f.string(from: Date()) }

    /// Goes on with `then`, unless a change would be lost: then it asks first.
    func leave(_ then: @escaping () -> Void) { if changed { leaving = then } else { then() } }
    func discard() { changed = false; let then = leaving; leaving = nil; then?() }
    func saveCopy() { let then = leaving; leaving = nil; guard let print else { return say("Still developing. Try again in a moment.") }; save(print) { [self] in say("Saved as a new photo"); then?() } }

    /// Whether the open photo is something that isn't in Photos yet.
    var savable: Bool { print?.saved == false && !(recipe.film === ORIGINAL && recipe.grade === PLAIN && recipe.ev == 0) }
    /// What the open photo can be developed as. Finished pictures can also stay as they are.
    var looks: [Film] { shot?.raw == false ? [ORIGINAL] + LOOKS : LOOKS }
    var grades: [Grade] { [PLAIN] + (picks?.map(\.grade).filter { g in GRADES.contains { $0 === g } || luts.contains { $0 === g } } ?? GRADES + luts) + [ADD] }
    /// The photo in every look, or every edit, one after another.
    func proofs(_ done: @escaping (Int, CGImage) -> Void) {
        guard let f = shot else { return }; let r = recipe, all = looks, own = luts, ease = ease, lens = lens, editing = editing; pending += 1
        darkroom.async { [self] in
            func show(_ i: Int, _ px: [UInt32]) { let image = Self.look(f, lens, ease, px, Q, size: 720); DispatchQueue.main.async { done(i, image) } }
            if editing {
                let d = ready(f, r, own), base = Engine.proof(f: f, film: r.film, gain: Engine.meter(f: f, film: r.film) * exp2(r.ev), light: d.light)
                DispatchQueue.main.async { [self] in picks = d.picks }
                for (i, p) in d.picks.enumerated() { var px = base; edit(s: d.scene, grade: p.grade, strength: p.strength).apply(px: &px); show(i, px) }
            } else { for (i, x) in all.enumerated() { show(i, Engine.proof(f: f, film: x, gain: Engine.meter(f: f, film: x) * exp2(r.ev))) } }
            DispatchQueue.main.async { [self] in pending -= 1 }
        }
    }

    // ---- LUTs ----

    private nonisolated static func lutFiles() -> [URL] {
        let all = (try? FileManager.default.contentsOfDirectory(at: folder.appendingPathComponent("luts"), includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        func date(_ u: URL) -> Date { (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast }; return all.sorted { date($0) < date($1) }
    }
    private nonisolated static func lut(_ name: String, _ text: String) throws -> Grade { let t = try Lut.read(lines: text.split(whereSeparator: \.isNewline)); return Grade(name, "Your LUT", { _ in 0.3 }, t.paint) }
    /// Keeps a copy of a .cube file and uses it on the open photo.
    func addLut(_ url: URL) {
        let mine = url.startAccessingSecurityScopedResource(); defer { if mine { url.stopAccessingSecurityScopedResource() } }
        let clean = String(url.deletingPathExtension().lastPathComponent.map { $0.isLetter || $0.isNumber || " _.-".contains($0) ? $0 : " " }.prefix(24)).trimmingCharacters(in: .whitespaces), name = clean.isEmpty ? "My LUT" : clean
        if (GRADES + luts).contains(where: { $0.name == name }) { return say("You already have a LUT called \(name)") }
        do {
            let text = try String(contentsOf: url, encoding: .utf8), g = try Self.lut(name, text), to = Self.folder.appendingPathComponent("luts")
            try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true); try text.write(to: to.appendingPathComponent(name + ".cube"), atomically: true, encoding: .utf8)
            luts.append(g); change { $0.grade = g; $0.strength = 0.8 }
        } catch let e as CocoaError { say("Couldn't open that LUT. \(e.localizedDescription)") } catch { say(error.localizedDescription) }
    }
    func dropLut(_ g: Grade) {
        luts.removeAll { $0 === g }; try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent("luts/\(g.name).cube")); picks?.removeAll { $0.grade === g }; if recipe.grade === g { change { $0.grade = PLAIN } }
    }

    // ---- Poses ----

    let poses = Bundle.main.url(forResource: "list", withExtension: "tsv", subdirectory: "poses").flatMap { try? String(contentsOf: $0, encoding: .utf8) }.map(Silverlab.poses(list:)) ?? []
    @Published var pose: Pose? { didSet { flipped = false } }
    @Published var flipped = false
    /// Scenes that suit who is in view.
    var fitting: [String] { scenes(faces: faces, selfie: cam?.front == true).map(\.0) }
    func nextPose(_ by: Int) { guard let now = pose else { return }; let set = poses.filter { $0.scene == now.scene }, i = set.firstIndex { $0 === now }!; pose = set[(i + by + set.count) % set.count] }
}

/// "+0.3 EV"
func stops(_ ev: Float) -> String { ev == 0 ? "0 EV" : String(format: "%+.1f EV", ev) }
