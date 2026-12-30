import AVKit
import PhotosUI
import SwiftUI

struct CameraScreen: View {
    @ObservedObject var m: Model
    @State private var focused: CGPoint?
    @State private var pressed = false
    @State private var picking = false
    @State private var opening = false
    @State private var chosen: PhotosPickerItem?

    var body: some View {
        VStack(spacing: 0) {
            // The controls get their room first, and the viewfinder what's left, so the shutter is always on the screen.
            finder.aspectRatio(3 / 4, contentMode: .fit).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).layoutPriority(-1)
            HStack(spacing: 0) {
                if m.cam?.flash != false { Button("Flash \(["off", "auto", "on"][m.flash % 3])") { m.flash = (m.flash + 1) % 3 } }
                Button(m.timer == 0 ? "Timer off" : "Timer \(m.timer) s") { m.timer = m.timer == 0 ? 3 : m.timer == 3 ? 10 : 0 }
                Spacer(minLength: 0)
                Menu { Button("Choose from Photos") { picking = true }; Button("Choose from Files") { opening = true } } label: { Text("Photos").font(.subheadline).padding(.horizontal, 10).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }.accessibilityHint("Opens a picture or RAW file to edit")
                Button("Settings") { m.pages = [.settings] }
            }.buttonStyle(Word(side: 10)).foregroundStyle(TEXT).padding(.horizontal, 6).frame(height: 48).dynamicTypeSize(...DynamicTypeSize.xLarge)
            Slide(name: "Exposure", range: -2...2, step: 0.1, home: 0, text: stops, value: $m.ev)
            Strip(items: LOOKS, name: \.name, about: { "Like \($0.like)" }, hinted: { f in m.hints.contains { $0 === f } }, hint: "Suits this light", chosen: { $0 === m.film }, pick: m.choose, more: ("About this look", { m.guide(at: $0) })) {
                Button("All looks") { m.guide(at: nil) }.buttonStyle(Word(side: 8)).foregroundStyle(TEXT)
            }
            HStack {
                Button(action: m.openLast) {
                    ZStack { SURFACE; if let t = m.thumb { Image(uiImage: t).resizable().scaledToFill().frame(width: 56, height: 56) }; if m.pending > 0 { ProgressView().tint(TEXT).padding(6).background(.black.opacity(0.5), in: RoundedRectangle(cornerRadius: 6)) } }
                        .frame(width: 56, height: 56).clipShape(RoundedRectangle(cornerRadius: 4))
                }.accessibilityLabel("Last photo").accessibilityValue(m.pending > 0 ? "Developing" : "")
                Spacer(); shutter; Spacer(); Color.clear.frame(width: 56, height: 56)
            }.padding(.horizontal, 24).frame(height: 88)
        }
        .background(BG.ignoresSafeArea())
        .photosPicker(isPresented: $picking, selection: $chosen, matching: .images, preferredItemEncoding: .current)
        .onChange(of: chosen) { if let c = chosen { chosen = nil; m.load { try? await c.loadTransferable(type: Data.self) } } }
        .fileImporter(isPresented: $opening, allowedContentTypes: [.image]) { if case .success(let url) = $0 { m.load(url) } }
    }

    private var shutter: some View {
        Circle().fill(pressed || m.taking ? LINE : TEXT).overlay(Circle().strokeBorder(LINE, lineWidth: 5)).frame(width: 72, height: 72).contentShape(Circle()).opacity(m.allowed == false ? 0.3 : 1)
            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in if !pressed { pressed = true; m.shoot() } }.onEnded { _ in pressed = false })        // when the finger lands, not when it lifts
            .accessibilityElement().accessibilityLabel(m.count == nil ? "Take photo" : "Stop the timer").accessibilityAddTraits(.isButton).accessibilityAction { m.shoot() }.accessibilityIdentifier("shutter").disabled(m.allowed == false)
    }

    private var finder: some View {
        GeometryReader { g in
            ZStack {
                if m.allowed == false { refused } else {
                    Finder(layer: m.layer, press: m.shoot).opacity(m.taking ? 0.4 : 1).animation(.easeOut(duration: 0.1), value: m.taking)
                        .accessibilityElement().accessibilityLabel("Viewfinder").accessibilityHint("Tap to focus").accessibilityIdentifier("viewfinder")
                        .gesture(DragGesture(minimumDistance: 0).onEnded { d in
                            let across = d.translation.width
                            if m.pose != nil && abs(across) > 56 { m.nextPose(across < 0 ? 1 : -1) }
                            else if hypot(across, d.translation.height) < 12 { focused = d.location; m.focus(Float(d.location.x / g.size.width), Float(d.location.y / g.size.height)) }
                        })
                    if m.grid { Grid().stroke(.black.opacity(0.35), lineWidth: 3).allowsHitTesting(false); Grid().stroke(.white.opacity(0.6), lineWidth: 1).allowsHitTesting(false) }
                    if let p = m.pose { Outline(m: m, pose: p).padding(.vertical, 52) }
                    if let f = focused { Marker().position(f).task(id: "\(f)") { try? await Task.sleep(for: .seconds(1)); if !Task.isCancelled { focused = nil } } }
                    if let n = m.count { Text("\(n)").font(.system(size: 120, weight: .bold)).monospacedDigit().foregroundStyle(.white).shadow(color: .black, radius: 3).allowsHitTesting(false).accessibilityLabel("\(n) seconds") }
                    if m.hold { Text("Hold still").font(.headline).padding(.horizontal, 12).padding(.vertical, 6).background(BG, in: RoundedRectangle(cornerRadius: 6)).frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 64) }
                    VStack(spacing: 0) {
                        if let p = m.pose {
                            HStack(spacing: 0) {
                                Button { m.pages = [.poses] } label: { VStack(alignment: .leading) { Text(p.name).font(.subheadline.weight(.semibold)); Text(p.tip).font(.footnote).fixedSize(horizontal: false, vertical: true) }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).padding(.horizontal, 12).padding(.vertical, 4).contentShape(Rectangle()) }.buttonStyle(.plain).accessibilityHint("Shows all poses")
                                Button("Flip") { m.flipped.toggle() }; Button("Hide") { m.pose = nil }
                            }.background(.black.opacity(0.6))
                        }
                        if TARGET_SIMULATOR { Text("Test picture").font(.caption).foregroundStyle(HINT).padding(.horizontal, 8).padding(.vertical, 4).background(.black.opacity(0.6)).frame(maxWidth: .infinity, alignment: .trailing).allowsHitTesting(false) }
                        Spacer(minLength: 0).allowsHitTesting(false)
                        HStack(spacing: 0) {
                            if m.pose == nil { Button("Poses") { m.pages = [.poses] } }
                            Spacer(minLength: 0)
                            ForEach(m.camera.cams) { c in Button(c.label) { m.use(c) }.modifier(Underlined(on: c == m.cam)).accessibilityLabel(c.name) }
                        }.background(.black.opacity(0.6))
                    }.buttonStyle(Word(side: 8)).foregroundStyle(TEXT).dynamicTypeSize(...DynamicTypeSize.xLarge)
                }
            }
        }.background(.black).clipped()
    }
    /// Without a camera, the reason stays where the picture would be.
    private var refused: some View {
        VStack(spacing: 12) {
            Text("Silverlab needs the camera to take photos. You can still open photos you already have.").multilineTextAlignment(.center)
            Button("Allow camera") { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }.buttonStyle(Word()).overlay(RoundedRectangle(cornerRadius: 8).stroke(LINE))
        }.foregroundStyle(TEXT).padding(24).frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

#if targetEnvironment(simulator)
private let TARGET_SIMULATOR = true
#else
private let TARGET_SIMULATOR = false
#endif

private struct Grid: Shape { func path(in r: CGRect) -> Path { Path { p in for i in 1...2 { let x = r.width * CGFloat(i) / 3, y = r.height * CGFloat(i) / 3; p.move(to: CGPoint(x: x, y: 0)); p.addLine(to: CGPoint(x: x, y: r.height)); p.move(to: CGPoint(x: 0, y: y)); p.addLine(to: CGPoint(x: r.width, y: y)) } } } }
/// Yellow for dark scenes, with a dark edge for bright ones.
private struct Marker: View { var body: some View { RoundedRectangle(cornerRadius: 4).stroke(.black.opacity(0.6), lineWidth: 5).overlay(RoundedRectangle(cornerRadius: 4).stroke(HINT, lineWidth: 2)).frame(width: 64, height: 64).allowsHitTesting(false).accessibilityHidden(true) } }

/// The pose to copy, upright however the phone is held.
private struct Outline: View {
    @ObservedObject var m: Model; let pose: Pose
    var body: some View {
        let s = m.turn % 180 == 0 ? 1 : 0.85
        if let i = drawing(pose) { Image(uiImage: i).resizable().scaledToFit().scaleEffect(x: m.flipped ? -s : s, y: s).rotationEffect(.degrees(-Double(m.turn))).frame(maxWidth: .infinity, maxHeight: .infinity).allowsHitTesting(false).accessibilityHidden(true) }
    }
}

/// The live picture, and the volume buttons as a shutter.
private struct Finder: UIViewRepresentable {
    let layer: CAMetalLayer, press: () -> Void
    final class Box: UIView {
        var picture: CAMetalLayer?
        override func layoutSubviews() { super.layoutSubviews(); CATransaction.begin(); CATransaction.setDisableActions(true); picture?.frame = bounds; CATransaction.commit() }
    }
    func makeUIView(context: Context) -> Box {
        let v = Box(); v.picture = layer; v.layer.addSublayer(layer); v.backgroundColor = .black
        if #available(iOS 17.2, *) { v.addInteraction(AVCaptureEventInteraction { e in if e.phase == .began { press() } }) }
        return v
    }
    func updateUIView(_: Box, context: Context) {}
}
