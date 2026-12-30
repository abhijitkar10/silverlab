import SwiftUI

@main struct SilverlabApp: App {
    @StateObject private var m = Model()
    @Environment(\.scenePhase) private var phase

    var body: some SwiftUI.Scene {
        WindowGroup {
            ZStack {
                CameraScreen(m: m).accessibilityHidden(!m.pages.isEmpty)
                ForEach(m.pages, id: \.self) { page in
                    Group {
                        switch page {
                        case .review: ReviewPage(m: m)
                        case .compare: ComparePage(m: m)
                        case .settings: SettingsPage(m: m)
                        case .guide: GuidePage(m: m)
                        case .poses: PosesPage(m: m)
                        case .privacy: TextPage(m: m, file: "PRIVACY")
                        case .licences: TextPage(m: m, file: "NOTICE")
                        }
                    }.accessibilityHidden(page != m.pages.last)
                }
            }
            .overlay(alignment: .top) {
                if let s = m.message {          // in full, and away from the shutter
                    Text(s).font(.subheadline).foregroundStyle(TEXT).padding(12).background(SURFACE, in: RoundedRectangle(cornerRadius: 8)).overlay(RoundedRectangle(cornerRadius: 8).stroke(LINE))
                        .padding(.horizontal, 16).padding(.top, 60).onTapGesture(perform: m.dismiss).accessibilityIdentifier("message").accessibilityHint("Tap to dismiss")
                }
            }
            .preferredColorScheme(.dark).tint(TEXT).statusBarHidden(false)
            .onChange(of: phase) { if phase == .active { m.start() } else if phase == .background { m.pause() } }
            .onOpenURL(perform: m.load)
            .onAppear(perform: m.begin)
        }
    }
}
