import CoreTransferable
import SwiftUI
import UniformTypeIdentifiers

/// The open photo: other films, other exposures, edits.
struct ReviewPage: View {
    @ObservedObject var m: Model
    @State private var stop: Float = 0
    @State private var strength: Float = 1
    @State private var adding = false
    @State private var dropping: Grade?

    var body: some View {
        PageFrame {
            Button("Close") { m.leave { m.pages = [] } }
            if m.pending > 0 { ProgressView().tint(TEXT).accessibilityLabel("Developing") }
            Spacer(minLength: 0)
            Button("Compare") { m.pages.append(.compare) }
            if let p = m.print { ShareLink(item: Shared(print: p), preview: SharePreview(p.about, image: Image(uiImage: m.thumb ?? UIImage()))) { Text("Share") } } else { Text("Share").font(.subheadline).foregroundStyle(MUTED).padding(.horizontal, 12).frame(minHeight: 44) }
        } content: {
            ZoomPhoto(image: m.shown).accessibilityElement().accessibilityLabel(m.print == nil ? "Photo, still developing" : "Developed photo").accessibilityHint("Double-tap for full size").accessibilityIdentifier("photo")
            HStack(spacing: 0) {
                Button("Film") { m.tab(edit: false) }.modifier(Underlined(on: !m.editing))
                Button("Auto edit") { m.tab(edit: true) }.modifier(Underlined(on: m.editing))
                Spacer(minLength: 0)
                if m.editing { Button(m.autoEdit ? "New photos: edited" : "New photos: film only") { m.autoEdit.toggle() }.foregroundStyle(TEXT) }
            }.buttonStyle(Word()).padding(.horizontal, 4).frame(minHeight: 48).dynamicTypeSize(...DynamicTypeSize.xLarge)
            if m.editing {
                Slide(name: "Strength", range: 0...1, step: 0.01, home: nil, text: { "\(Int(($0 * 100).rounded()))%" }, value: $strength) { v in m.change { $0.strength = v } }.disabled(m.recipe.grade === PLAIN).opacity(m.recipe.grade === PLAIN ? 0.4 : 1)
                Strip(items: m.grades, name: \.name, about: \.about, hinted: { g in m.picks?.prefix(3).contains { $0.grade === g } == true }, hint: "Suits this photo", chosen: { $0 === m.recipe.grade }, pick: { g in if g === ADD { adding = true } else { m.grade(g) } },
                      more: ("Remove, if it's your own", { g in if m.luts.contains(where: { $0 === g }) { dropping = g } })) {}
            } else {
                Slide(name: "Exposure", range: -2...2, step: 0.1, home: 0, text: stops, value: $stop) { v in m.change { $0.ev = v } }
                let fit = m.shot.flatMap { $0.raw ? suggest(ev: $0.ev) : nil } ?? []
                Strip(items: m.looks, name: \.name, about: { $0 === ORIGINAL ? "No film added" : "Like \($0.like)" }, hinted: { f in fit.contains { $0 === f } }, hint: "Suits this light", chosen: { $0 === m.recipe.film }, pick: { f in m.change { $0.film = f } }, more: nil) {}
            }
            // Always there, so nothing jumps when a photo becomes worth saving.
            Button("Save copy") { m.saveCopy() }.font(.subheadline.weight(.semibold)).foregroundStyle(m.savable ? BG : MUTED).frame(maxWidth: .infinity, minHeight: 48).background(m.savable ? TEXT : SURFACE, in: RoundedRectangle(cornerRadius: 8)).buttonStyle(.plain).disabled(!m.savable).padding(.horizontal, 16).padding(.vertical, 8)
        }
        .onAppear { stop = m.recipe.ev; strength = m.recipe.strength }.onChange(of: m.recipe.strength) { strength = m.recipe.strength }.onChange(of: m.recipe.ev) { stop = m.recipe.ev }
        .fileImporter(isPresented: $adding, allowedContentTypes: [.data]) { if case .success(let url) = $0 { m.addLut(url) } }
        .alert("Save a copy?", isPresented: Binding(get: { m.leaving != nil }, set: { _ in })) {
            Button("Save copy") { m.saveCopy() }; Button("Discard changes", role: .destructive) { m.discard() }; Button("Keep editing", role: .cancel) { m.leaving = nil }
        } message: { Text("Your changes to this photo aren't saved yet.") }
        .alert("Remove \(dropping?.name ?? "") from Silverlab?", isPresented: Binding(get: { dropping != nil }, set: { if !$0 { dropping = nil } }), presenting: dropping) { g in
            Button("Remove", role: .destructive) { m.dropLut(g) }; Button("Keep", role: .cancel) {}
        } message: { _ in Text("Your photos keep their look.") }
    }
}

/// A photo as another app gets it: the same file that Photos would.
private struct Shared: Transferable {
    let print: Print
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(exportedContentType: .jpeg) { s in
            let to = FileManager.default.temporaryDirectory.appendingPathComponent(Model.name() + ".jpg"); guard let d = s.print.file() else { throw CocoaError(.fileWriteUnknown) }
            try d.write(to: to); return SentTransferredFile(to)
        }
    }
}

/// Shows a photo; double-tap for full size (grain), pinch to zoom, drag to pan.
private struct ZoomPhoto: UIViewRepresentable {
    let image: CGImage?
    final class Box: UIScrollView, UIScrollViewDelegate {
        let photo = UIImageView(); private var fitted = CGSize.zero
        init() {
            super.init(frame: .zero); addSubview(photo); delegate = self; showsVerticalScrollIndicator = false; showsHorizontalScrollIndicator = false; contentInsetAdjustmentBehavior = .never
            let twice = UITapGestureRecognizer(target: self, action: #selector(tapped)); twice.numberOfTapsRequired = 2; addGestureRecognizer(twice)
        }
        required init?(coder: NSCoder) { fatalError() }
        func show(_ i: CGImage?) {
            if photo.image?.cgImage === i { return }; photo.image = i.map { UIImage(cgImage: $0) }; guard let i else { return }
            let was = photo.bounds.size, same = was.height > 0 && abs(was.width / was.height - CGFloat(i.width) / CGFloat(i.height)) < 0.01         // the full photo after its quick look keeps the zoom
            if same { limit() } else { fitted = .zero; setNeedsLayout() }
        }
        /// At most, four screen dots for each of the photo's.
        private func limit() { if let i = photo.image?.cgImage, photo.bounds.width > 0 { maximumZoomScale = max(1.01, CGFloat(i.width) / photo.bounds.width / (window?.screen.scale ?? 3) * 4) } }
        override func layoutSubviews() {
            super.layoutSubviews()
            if fitted != bounds.size, let i = photo.image?.cgImage, bounds.width > 0 {
                fitted = bounds.size; zoomScale = 1; let k = min(bounds.width / CGFloat(i.width), bounds.height / CGFloat(i.height)); photo.frame = CGRect(x: 0, y: 0, width: CGFloat(i.width) * k, height: CGFloat(i.height) * k); contentSize = photo.frame.size; limit()
            }
            contentInset = UIEdgeInsets(top: max(0, (bounds.height - contentSize.height) / 2), left: max(0, (bounds.width - contentSize.width) / 2), bottom: 0, right: 0)
        }
        func viewForZooming(in _: UIScrollView) -> UIView? { photo }
        @objc private func tapped(_ t: UITapGestureRecognizer) {
            if zoomScale > 1.05 { return setZoomScale(1, animated: true) }; let p = t.location(in: photo), k = maximumZoomScale / 4, s = CGSize(width: bounds.width / max(k, 1.01), height: bounds.height / max(k, 1.01)); zoom(to: CGRect(x: p.x - s.width / 2, y: p.y - s.height / 2, width: s.width, height: s.height), animated: true)
        }
    }
    func makeUIView(context: Context) -> Box { Box() }
    func updateUIView(_ v: Box, context: Context) { v.show(image) }
}

/// The same photo in every look, or every edit, side by side.
struct ComparePage: View {
    @ObservedObject var m: Model
    @State private var proofs: [Int: CGImage] = [:]
    var body: some View {
        PageFrame { Button("Close") { m.pages.removeLast() }; Spacer(); Text("Tap one to develop it").font(.subheadline).foregroundStyle(MUTED).padding(.trailing, 12) } content: {
            ScrollView {
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 8, alignment: .top), GridItem(.flexible(), alignment: .top)], spacing: 8) {
                    if m.editing { ForEach(Array((m.picks ?? []).enumerated()), id: \.offset) { i, p in cell(i, "\(p.grade.name) \(Int((p.strength * 100).rounded()))%") { m.grade(p.grade) } } }
                    else { ForEach(Array(m.looks.enumerated()), id: \.offset) { i, f in cell(i, f.name) { m.change { $0.film = f } } } }
                }.padding(.horizontal, 8).padding(.bottom, 16)
            }
        }.onAppear { m.proofs { proofs[$0] = $1 } }
    }
    private func cell(_ i: Int, _ name: String, _ pick: @escaping () -> Void) -> some View {
        Button { m.pages.removeLast(); pick() } label: {
            VStack(alignment: .leading, spacing: 6) {
                if let p = proofs[i] { Image(decorative: p, scale: 1).resizable().scaledToFit() } else { SURFACE.aspectRatio(m.shown.map { CGFloat($0.width) / CGFloat($0.height) } ?? 0.75, contentMode: .fit) }
                Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(TEXT).padding(.bottom, 6)
            }.contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel("Photo as \(name)")
    }
}
