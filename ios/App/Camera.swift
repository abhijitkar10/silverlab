import AVFoundation
import UIKit

/// One camera of this phone, as its button shows it.
struct Cam: Identifiable, Equatable {
    let id: String, label: String, mm: Int, front: Bool, flash: Bool
    var name: String { front ? "Front camera" : "\(label.dropLast()) times zoom" }

    /// Named the way phones name zoom: whole numbers when they're close to one. `main` is how wide the ordinary back camera is.
    static func label(_ mm: Int, main: Int) -> String {
        let z = Double(mm) / Double(main), whole = z.rounded()
        return whole >= 1 && abs(z / whole - 1) < 0.08 ? "\(Int(whole))x" : String(format: "%.1fx", z)
    }
}

/// Where a camera's photos come from, best first.
enum Source { case raw, merged, phone }

/// What the shutter brought back: RAW files, several if the scene is dim, or else the phone's own finished picture.
struct Catch { var files: [Data], source: Source, flash: Bool }

/// The phone's cameras, one at a time. Everything happens on `queue`; the answers may come on any thread.
final class Camera: NSObject {
    private(set) var cams: [Cam] = []
    /// Exposure of the frames in the viewfinder, as EV at ISO 100, and how many faces are in view.
    var onLight: (Float, Int) -> Void = { _, _ in }
    var onSource: (Cam, Source) -> Void = { _, _ in }
    /// How far the phone is turned clockwise.
    var onTurn: (Int) -> Void = { _ in }
    var onShot: (Catch) -> Void = { _ in }
    var onError: (String) -> Void = { _ in }

    private let live: Live, queue = DispatchQueue(label: "camera")
    init(live: Live) { self.live = live; super.init(); find() }

#if targetEnvironment(simulator)
    // A simulator has no camera, so a drawn scene takes its place, from the viewfinder's frames to the RAW file.
    private var cam: Cam?, feed: DispatchSourceTimer?, frames: [String: CVPixelBuffer] = [:]
    private var light: Float { UserDefaults.standard.object(forKey: "light").flatMap { Float("\($0)") } ?? 12 }
    private func find() { cams = TestScene.CAMS }
    static func ask(_ done: @escaping (Bool) -> Void) { done(!UserDefaults.standard.bool(forKey: "refuse")) }
    func open(_ cam: Cam, previewing layer: CALayer) {
        self.cam = cam; onSource(cam, .raw); let picture = frames[cam.id] ?? TestScene.frame(cam); frames[cam.id] = picture; let live = live
        live.place(rotation: 90, mirror: cam.front)
        close(); let t = DispatchSource.makeTimerSource(queue: live.queue); t.schedule(deadline: .now(), repeating: 1.0 / 15); feed = t      // skips frames when drawing is slow
        t.setEventHandler { [light, onLight] in live.frame(picture, light: light); onLight(light, 0) }; t.resume()
    }
    func close() { feed?.cancel(); feed = nil }
    func focus(_ x: Float, _ y: Float) {}
    func shoot(frames: Int, flash: Bool) {
        guard let cam else { return onError("The camera isn't ready yet") }
        queue.async { [light, onShot] in onShot(Catch(files: (0..<frames).map { TestScene.dng(cam, light: light, seed: $0) }, source: .raw, flash: flash)) }
    }
#else
    private let session = AVCaptureSession(), photos = AVCapturePhotoOutput(), video = AVCaptureVideoDataOutput(), faces = AVCaptureMetadataOutput()
    private var devices: [String: AVCaptureDevice] = [:], device: AVCaptureDevice?, cam: Cam?, source = Source.phone, format: OSType = 0
    private var turns: AVCaptureDevice.RotationCoordinator?, watch: [NSKeyValueObservation] = [], shots = Set<Shot>(), count = 0, seen = 0, relax: DispatchWorkItem?

    static func ask(_ done: @escaping (Bool) -> Void) { AVCaptureDevice.requestAccess(for: .video) { ok in DispatchQueue.main.async { done(ok) } } }

    /// Only the phone's single cameras. The combined ones switch by themselves, and don't give plain RAW.
    private func find() {
        // The system's camera service can restart, which stops every camera.
        NotificationCenter.default.addObserver(forName: AVCaptureSession.runtimeErrorNotification, object: session, queue: nil) { [self] n in
            if (n.userInfo?[AVCaptureSessionErrorKey] as? AVError)?.code == .mediaServicesWereReset { queue.async { [self] in session.startRunning() } }
        }
        func wide(_ d: AVCaptureDevice) -> Int {        // in 35 mm terms, from the widest 4:3 picture it makes
            let angle = d.formats.filter { let s = CMVideoFormatDescriptionGetDimensions($0.formatDescription); return s.width * 3 == s.height * 4 }.map { f in
                d.isGeometricDistortionCorrectionSupported ? f.geometricDistortionCorrectedVideoFieldOfView : f.videoFieldOfView }.max() ?? 0
            return angle > 0 ? Int((21.63 / (1.25 * tan(Double(angle) * .pi / 360))).rounded()) : 0
        }
        func all(_ kinds: [AVCaptureDevice.DeviceType], _ side: AVCaptureDevice.Position) -> [(AVCaptureDevice, Int)] {
            AVCaptureDevice.DiscoverySession(deviceTypes: kinds, mediaType: .video, position: side).devices.map { ($0, wide($0)) }.filter { $0.1 > 0 }
        }
        let back = all([.builtInUltraWideCamera, .builtInWideAngleCamera, .builtInTelephotoCamera], .back).sorted { $0.1 < $1.1 }
        let main = back.first { $0.0.deviceType == .builtInWideAngleCamera }?.1 ?? back.first?.1 ?? 26
        let front = all([.builtInWideAngleCamera, .builtInTrueDepthCamera], .front).prefix(1)
        for (d, mm) in back + front {
            devices[d.uniqueID] = d; let front = d.position == .front
            cams.append(Cam(id: d.uniqueID, label: front ? "Front" : Cam.label(mm, main: main), mm: mm, front: front, flash: d.hasFlash))
        }
    }

    /// Starts a camera, or changes to it. `layer` is what shows the viewfinder.
    func open(_ cam: Cam, previewing layer: CALayer) {
        guard let d = devices[cam.id] else { return }
        turns = .init(device: d, previewLayer: layer)       // here, as it reads the layer
        let side = cam.front, live = live, turned = { [onTurn] (t: AVCaptureDevice.RotationCoordinator) in
            let shown = Int(t.videoRotationAngleForHorizonLevelPreview), taken = Int(t.videoRotationAngleForHorizonLevelCapture)
            live.place(rotation: shown, mirror: side); onTurn(((side ? shown - taken : taken - shown) + 360) % 360)
        }
        watch = [turns!.observe(\.videoRotationAngleForHorizonLevelPreview, options: .initial) { t, _ in turned(t) }, turns!.observe(\.videoRotationAngleForHorizonLevelCapture) { t, _ in turned(t) }]
        queue.async { [self] in
            if self.cam != cam { do { try use(d); self.cam = cam; onSource(cam, source) } catch { return onError("Couldn't start the camera: \(error.localizedDescription)") } }
            if !session.isRunning { session.startRunning() }
        }
    }
    func close() { queue.async { [self] in if session.isRunning { session.stopRunning() } } }

    private func use(_ d: AVCaptureDevice) throws {
        let input = try AVCaptureDeviceInput(device: d)
        session.beginConfiguration()
        session.inputs.forEach(session.removeInput); session.sessionPreset = .photo; session.automaticallyConfiguresCaptureDeviceForWideColor = false
        guard session.canAddInput(input) else { session.commitConfiguration(); throw CocoaError(.featureUnsupported) }
        session.addInput(input)
        for o in [photos, video, faces] as [AVCaptureOutput] where !session.outputs.contains(o) && session.canAddOutput(o) { session.addOutput(o) }
        video.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]; video.setSampleBufferDelegate(self, queue: live.queue)
        video.automaticallyConfiguresOutputBufferDimensions = false; video.deliversPreviewSizedOutputBuffers = true
        faces.setMetadataObjectsDelegate(self, queue: live.queue); if faces.availableMetadataObjectTypes.contains(.face) { faces.metadataObjectTypes = [.face] }
        if let c = video.connection(with: .video) {         // as the sensor sees it: the graphics chip turns it
            if c.isVideoRotationAngleSupported(0) { c.videoRotationAngle = 0 }
            if c.isVideoMirroringSupported { c.automaticallyAdjustsVideoMirroring = false; c.isVideoMirrored = false }
        }
        if photos.isAppleProRAWSupported { photos.isAppleProRAWEnabled = false }
        session.commitConfiguration()

        func offer(_ fits: (OSType) -> Bool) -> OSType? { photos.availableRawPhotoPixelFormatTypes.first(where: fits) }
        if let bayer = offer(AVCapturePhotoOutput.isBayerRAWPixelFormat) { source = .raw; format = bayer }
        else {
            if photos.isAppleProRAWSupported { photos.isAppleProRAWEnabled = true }
            if let merged = offer(AVCapturePhotoOutput.isAppleProRAWPixelFormat) { source = .merged; format = merged } else { source = .phone; format = 0 }
        }
        try d.lockForConfiguration(); defer { d.unlockForConfiguration() }
        // The plainest frames the phone will give: ordinary colours, one brightness curve for the whole picture, straight lines.
        if d.activeFormat.supportedColorSpaces.contains(.sRGB) { d.activeColorSpace = .sRGB }
        if d.activeFormat.isVideoHDRSupported { d.automaticallyAdjustsVideoHDREnabled = false; d.isVideoHDREnabled = false }
        if d.activeFormat.isGlobalToneMappingSupported { d.isGlobalToneMappingEnabled = true }
        if d.isGeometricDistortionCorrectionSupported { d.isGeometricDistortionCorrectionEnabled = true }
        // RAW has room in the shadows but none in the highlights. The phone's own pictures are left as the phone wants them.
        d.setExposureTargetBias(source == .phone ? 0 : max(-0.7, d.minExposureTargetBias)); device = d; steady(d)
    }
    private func steady(_ d: AVCaptureDevice) {
        if d.isFocusModeSupported(.continuousAutoFocus) { if d.isFocusPointOfInterestSupported { d.focusPointOfInterest = CGPoint(x: 0.5, y: 0.5) }; d.focusMode = .continuousAutoFocus }
        if d.isExposureModeSupported(.continuousAutoExposure) { if d.isExposurePointOfInterestSupported { d.exposurePointOfInterest = CGPoint(x: 0.5, y: 0.5) }; d.exposureMode = .continuousAutoExposure }
    }
    /// Focuses and meters at a point of the sensor, 0 to 1 from its top left, for five seconds.
    func focus(_ x: Float, _ y: Float) { queue.async { [self] in
        guard let d = device, (try? d.lockForConfiguration()) != nil else { return }; defer { d.unlockForConfiguration() }
        let at = CGPoint(x: Double(min(max(x, 0), 1)), y: Double(min(max(y, 0), 1)))
        if d.isFocusPointOfInterestSupported && d.isFocusModeSupported(.autoFocus) { d.focusPointOfInterest = at; d.focusMode = .autoFocus }
        if d.isExposurePointOfInterestSupported && d.isExposureModeSupported(.continuousAutoExposure) { d.exposurePointOfInterest = at; d.exposureMode = .continuousAutoExposure }
        relax?.cancel(); let w = DispatchWorkItem { [self] in if d === device, (try? d.lockForConfiguration()) != nil { steady(d); d.unlockForConfiguration() } }; relax = w
        queue.asyncAfter(deadline: .now() + 5, execute: w)
    } }

    /// Takes `frames` photos in a row where the phone can, or one with the flash.
    func shoot(frames: Int, flash: Bool) {
        let turn = turns?.videoRotationAngleForHorizonLevelCapture ?? 90
        queue.async { [self] in
            guard session.isRunning, let c = photos.connection(with: .video), c.isActive else { return onError("The camera isn't ready yet") }
            if c.isVideoRotationAngleSupported(turn) { c.videoRotationAngle = turn }
            let n = source == .raw && !flash ? min(frames, photos.maxBracketedCapturePhotoCount) : 1, s: AVCapturePhotoSettings
            if n > 1 {          // the same exposure every time, as fast as the sensor goes
                let burst = AVCapturePhotoBracketSettings(rawPixelFormatType: format, processedFormat: nil, bracketedSettings: (0..<n).map { _ in
                    AVCaptureManualExposureBracketedStillImageSettings.manualExposureSettings(exposureDuration: AVCaptureDevice.currentExposureDuration, iso: AVCaptureDevice.currentISO) })
                burst.isLensStabilizationEnabled = photos.isLensStabilizationDuringBracketedCaptureSupported; s = burst
            } else {
                s = source == .phone ? AVCapturePhotoSettings() : AVCapturePhotoSettings(rawPixelFormatType: format)
                // Leave photoQualityPrioritization alone: iPhones throw "Unsupported when capturing RAW", though Apple's header asks for .speed.
                if photos.supportedFlashModes.contains(flash ? .on : .off) { s.flashMode = flash ? .on : .off }
            }
            let shot = Shot(source, flash) { [self] shot in queue.async { [self] in shots.remove(shot) }
                if shot.found.files.isEmpty { onError("That photo didn't come through") } else { onShot(shot.found) } }
            shots.insert(shot); photos.capturePhoto(with: s, delegate: shot)
        }
    }

    /// Waits for one press of the shutter to come through.
    private final class Shot: NSObject, AVCapturePhotoCaptureDelegate {
        var found: Catch; let done: (Shot) -> Void
        init(_ source: Source, _ flash: Bool, _ done: @escaping (Shot) -> Void) { found = Catch(files: [], source: source, flash: flash); self.done = done }
        // Apple's own writer puts everything that belongs to the RAW in the file, also what `photo.metadata` leaves out: black, white, colours and lens.
        func photoOutput(_: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) { if error == nil, let d = photo.fileDataRepresentation() { found.files.append(d) } }
        func photoOutput(_: AVCapturePhotoOutput, didFinishCaptureFor _: AVCaptureResolvedPhotoSettings, error: Error?) { done(self) }
    }
#endif
}

#if !targetEnvironment(simulator)
extension Camera: AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureMetadataOutputObjectsDelegate {
    func captureOutput(_: AVCaptureOutput, didOutput b: CMSampleBuffer, from _: AVCaptureConnection) {
        guard let d = device, let picture = CMSampleBufferGetImageBuffer(b) else { return }
        let light = brightness(aperture: Double(d.lensAperture), seconds: d.exposureDuration.seconds, iso: Double(d.iso)); live.frame(picture, light: light)
        count += 1; if count % 10 == 0 { onLight(light, seen) }
    }
    func metadataOutput(_: AVCaptureMetadataOutput, didOutput all: [AVMetadataObject], from _: AVCaptureConnection) { seen = all.count }
}
#endif
