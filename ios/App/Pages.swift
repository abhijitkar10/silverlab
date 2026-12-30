import SwiftUI

struct SettingsPage: View {
    @ObservedObject var m: Model
    var body: some View {
        PageFrame { Button("Close") { m.pages = [] }; Spacer() } content: {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    group("Photos", $m.saveRaw, [(false, "JPEG only", ""), (true, "JPEG and RAW", "Also keeps what the sensor saw, as a DNG file you can edit elsewhere. About 15 MB each")])
                    if m.camera.cams.contains(where: { Look.ease(mm: $0.mm) != nil }) {
                        group("Very wide lens", $m.ease, [(true, "Natural shapes", "People and faces near the edges aren't stretched. Straight lines there curve a little, and you see slightly less"), (false, "Straight lines", "Better for buildings and rooms, but people near the edges look stretched")])
                    }
                    group("Grid lines", $m.grid, [(false, "Off", ""), (true, "On", "")])
                    group("Timer sound", $m.beep, [(true, "On", "A soft tick each second"), (false, "Off", "")])
                    Heading("Where the picture comes from").padding(.top, 24).padding(.bottom, 4)
                    note({ switch m.source {
                        case .raw: "Photos start from what the sensor saw (RAW). Silverlab makes all the colour, exposure and noise decisions."
                        case .merged: "This camera doesn't give apps plain RAW, so photos start from Apple ProRAW, which the iPhone has already merged and cleaned up. Silverlab does the colour."
                        case .phone: "This camera doesn't give apps RAW, so its photos use the iPhone's own processing: its colour, noise removal and white balance." } }())
                    note("The live picture is different: iPhones only give apps processed video, so its colours and brightness can differ a little from the photo.")
                    Heading("Video").padding(.top, 24).padding(.bottom, 4)
                    note("Not in the iPhone version yet. iPhones don't give apps RAW video, except ProRes RAW on a few models.")
                    Heading("About Silverlab").padding(.top, 24).padding(.bottom, 4)
                    Group { Button("Privacy") { m.pages.append(.privacy) }; Button("Licences") { m.pages.append(.licences) } }.buttonStyle(Word(side: 0)).foregroundStyle(TEXT)
                }.padding(.horizontal, 16).padding(.bottom, 32)
            }
        }
    }
    private func note(_ s: String) -> some View { Text(s).font(.subheadline).foregroundStyle(MUTED).fixedSize(horizontal: false, vertical: true).padding(.vertical, 4) }
    @ViewBuilder private func group(_ title: String, _ value: Binding<Bool>, _ options: [(Bool, String, String)]) -> some View {
        Heading(title).padding(.top, 24).padding(.bottom, 4)
        ForEach(options, id: \.1) { v, name, about in
            Button { value.wrappedValue = v } label: {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    Circle().strokeBorder(value.wrappedValue == v ? TEXT : MUTED, lineWidth: value.wrappedValue == v ? 6 : 2).frame(width: 20, height: 20).alignmentGuide(.firstTextBaseline) { $0[.bottom] - 4 }
                    VStack(alignment: .leading, spacing: 2) { Text(name).font(.body).foregroundStyle(TEXT); if !about.isEmpty { Text(about).font(.footnote).foregroundStyle(MUTED).fixedSize(horizontal: false, vertical: true) } }
                    Spacer(minLength: 0)
                }.padding(.vertical, 8).frame(minHeight: 48).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel("\(title), \(name)").accessibilityHint(about).accessibilityAddTraits(value.wrappedValue == v ? .isSelected : [])
        }
    }
}

/// One of the texts that come with the app, the same ones as on Android.
struct TextPage: View {
    @ObservedObject var m: Model; let file: String
    var body: some View {
        PageFrame { Button("Close") { m.pages.removeLast() }; Spacer() } content: {
            ScrollView { Text(Bundle.main.url(forResource: file, withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "").font(.subheadline).foregroundStyle(TEXT).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 16).padding(.top, 8).padding(.bottom, 32) }
        }
    }
}

struct GuidePage: View {
    @ObservedObject var m: Model
    var body: some View {
        PageFrame { Button("Close") { m.pages = [] }; Spacer() } content: {
            ScrollViewReader { scroll in
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        Heading("Which look for which shot").padding(.top, 8).padding(.bottom, 4); small("Tap a row to use that look.").padding(.bottom, 8)
                        ForEach(SHOTS, id: \.0) { what, film in
                            Button { m.choose(film); m.pages = [] } label: { HStack { Text(what).font(.subheadline); Spacer(); Text(film.name).font(.subheadline.weight(.semibold)) }.foregroundStyle(TEXT).frame(minHeight: 48).contentShape(Rectangle()) }.buttonStyle(.plain).accessibilityElement(children: .combine)
                            Rule()
                        }
                        Heading("The films").padding(.top, 32); ForEach(FILMS, id: \.name, content: entry)
                        Heading("The digicams").padding(.top, 32).padding(.bottom, 4); small("Early digital cameras, copied from the pictures they made: hard highlights, sharp edges, soft noise and fewer megapixels."); ForEach(DIGICAMS, id: \.name, content: entry)
                        Heading("The camcorders").padding(.top, 32).padding(.bottom, 4); small("Home movies on small film and three kinds of tape. On iPhone they work for photos only, for now."); ForEach(CAMCORDERS, id: \.name, content: entry)
                        Heading("Auto edit").padding(.top, 32).padding(.bottom, 4)
                        small("Open a photo from Photos, then tap Auto edit. Photos made in Silverlab open as Original, so they don't get a second film. It evens out bright and dark areas, then colours the photo with a lookup table (LUT) made for it. The three styles that suit it best come first. To add a LUT you've downloaded, tap Add LUT and choose a 3D .cube file made for normal photos, not log video. Hold your own LUT to remove it.").padding(.bottom, 8)
                        ForEach(GRADES, id: \.name) { g in HStack { Text(g.name).font(.subheadline.weight(.semibold)).foregroundStyle(TEXT).frame(width: 96, alignment: .leading); small(g.about) }.frame(minHeight: 40).accessibilityElement(children: .combine); Rule() }
                        small("In the viewfinder, films marked “Suits this light” fit how bright the scene is, whether it has faces, and whether it is mostly greens and blues. The app can't tell a street from a beach, so check this guide for those. In dim light it takes several photos and merges them, so hold still.").padding(.top, 16)
                    }.padding(.horizontal, 16).padding(.bottom, 32)
                }.onAppear { if let f = m.guideAt { scroll.scrollTo(f.name, anchor: .top) } }
            }
        }
    }
    private func small(_ s: String) -> some View { Text(s).font(.subheadline).foregroundStyle(MUTED).fixedSize(horizontal: false, vertical: true) }
    private func entry(_ f: Film) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(f.name).font(.headline).foregroundStyle(TEXT).padding(.top, 16).accessibilityAddTraits(.isHeader); Text("Like \(f.like)").font(.footnote).foregroundStyle(MUTED)
            Text("Best for: \(f.best)\nAvoid: \(f.avoid)\nExposure: \(f.tip)").font(.subheadline).lineSpacing(3).foregroundStyle(TEXT).fixedSize(horizontal: false, vertical: true).padding(.top, 6).padding(.bottom, 16); Rule()
        }.id(f.name)
    }
}

/// The outline of a pose, from the drawings the Android app uses.
@MainActor func drawing(_ p: Pose) -> UIImage? {
    if let i = drawings.object(forKey: p.file as NSString) { return i }
    guard let i = Bundle.main.path(forResource: p.file, ofType: "webp", inDirectory: "poses").flatMap(UIImage.init(contentsOfFile:)) else { return nil }; drawings.setObject(i, forKey: p.file as NSString); return i
}
@MainActor private let drawings = NSCache<NSString, UIImage>()

struct PosesPage: View {
    @ObservedObject var m: Model
    @State private var scene = SCENES[0].0
    var body: some View {
        PageFrame { Button("Camera") { m.pages = [] }; Spacer() } content: {
            Strip(items: SCENES, name: \.0, about: \.1, hinted: { m.fitting.contains($0.0) }, hint: "Suits who's in view", chosen: { $0.0 == scene }, pick: { scene = $0.0 }, more: nil) {}
            ScrollView {
                Text("Pick one to see its outline in the viewfinder, then swipe there for the next. The outline isn't in your photo.").font(.footnote).foregroundStyle(MUTED).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 12)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8, alignment: .top), count: 3), spacing: 8) {
                    ForEach(m.poses.filter { $0.scene == scene }, id: \.file) { p in
                        Button { m.pose = p; m.pages = [] } label: {
                            VStack(spacing: 4) { if let i = drawing(p) { Image(uiImage: i).resizable().scaledToFit() }; Text(p.name).font(.footnote).foregroundStyle(TEXT).lineLimit(2, reservesSpace: true).multilineTextAlignment(.center) }
                                .padding(4).frame(maxWidth: .infinity).background(SURFACE, in: RoundedRectangle(cornerRadius: 8)).overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p === m.pose ? TEXT : .clear, lineWidth: 2)).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityLabel("\(p.name). \(p.tip)")
                    }
                }.padding(.bottom, 16)
            }.padding(.horizontal, 16)
        }.onAppear { let fit = m.fitting; scene = m.pose?.scene ?? (fit.contains(scene) ? scene : fit.first ?? scene) }
    }
}
