import SwiftUI

// The same colours as on Android.
let BG = Color(hex: 0x1C1C1E), SURFACE = Color(hex: 0x2C2C2E), LINE = Color(hex: 0x48484A), TEXT = Color(hex: 0xF2F2F7), MUTED = Color(hex: 0xAEAEB2), HINT = Color(hex: 0xFFD60A)
extension Color { init(hex: Int) { self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255) } }

/// A word to tap, never smaller than a fingertip.
struct Word: ButtonStyle {
    var side: CGFloat = 12
    func makeBody(configuration c: Configuration) -> some View {
        c.label.font(.subheadline).lineLimit(1).padding(.horizontal, side).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()).opacity(c.isPressed ? 0.5 : 1)
    }
}
/// Two or more words of which one is chosen, with a line under it.
struct Underlined: ViewModifier {
    let on: Bool
    func body(content: Content) -> some View {
        content.foregroundStyle(on ? TEXT : MUTED).overlay(alignment: .bottom) { Rectangle().fill(on ? TEXT : .clear).frame(height: 2).padding(.horizontal, 6).padding(.bottom, 4) }.accessibilityAddTraits(on ? .isSelected : [])
    }
}
struct Heading: View {
    let text: String; init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(.title3.bold()).foregroundStyle(TEXT).accessibilityAddTraits(.isHeader).frame(maxWidth: .infinity, alignment: .leading) }
}
struct Rule: View { var body: some View { Rectangle().fill(LINE).frame(height: 1).accessibilityHidden(true) } }

/// Row of things to pick from: a name, a line about it that `hint` can replace, and an underline on the chosen one.
struct Strip<T, Lead: View>: View {
    let items: [T], name: (T) -> String, about: (T) -> String, hinted: (T) -> Bool, hint: String, chosen: (T) -> Bool, pick: (T) -> Void, more: (String, (T) -> Void)?
    @ViewBuilder var lead: Lead

    var body: some View {
        ScrollViewReader { scroll in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 0) {
                    lead
                    ForEach(items.indices, id: \.self) { i in let x = items[i], on = chosen(x), says = hinted(x)
                        Button { pick(x) } label: {
                            VStack(alignment: .leading, spacing: 1) {
                                Text(name(x)).font(.subheadline.weight(.semibold)).foregroundStyle(on ? TEXT : MUTED)
                                Text(says ? hint : about(x)).font(.caption).foregroundStyle(says ? HINT : MUTED)
                                Rectangle().fill(on ? TEXT : .clear).frame(height: 2).padding(.top, 4)
                            }.lineLimit(1).fixedSize().padding(.horizontal, 8).padding(.top, 6).frame(minHeight: 52).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(on ? .isSelected : []).id(name(x))
                        .modifier(Hold(name: more?.0) { more?.1(x) })
                    }
                }.padding(.horizontal, 8)
            }
            .onAppear { centre(scroll) }.onChange(of: items.firstIndex(where: chosen)) { withAnimation(.easeOut(duration: 0.2)) { centre(scroll) } }
        }.dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
    private func centre(_ scroll: ScrollViewProxy) { if let x = items.first(where: chosen) { scroll.scrollTo(name(x), anchor: .center) } }
}
/// Holding a thing does something more, which VoiceOver offers by name.
private struct Hold: ViewModifier {
    let name: String?, act: () -> Void
    func body(content: Content) -> some View { if let name { content.simultaneousGesture(LongPressGesture().onEnded { _ in act() }).accessibilityAction(named: name, act) } else { content } }
}

/// A slider with its name and value. Tapping the value sets it back to `home`, if there is one.
struct Slide: View {
    let name: String, range: ClosedRange<Float>, step: Float, home: Float?, text: (Float) -> String
    @Binding var value: Float
    var done: (Float) -> Void = { _ in }

    var body: some View {
        let shown = Binding<Float>(get: { value }, set: { v in let new = (v / step).rounded() * step; if new != value { if new == home { UISelectionFeedbackGenerator().selectionChanged() }; value = new } })
        HStack(spacing: 8) {
            Text(name).font(.footnote).foregroundStyle(MUTED).accessibilityHidden(true)
            Slider(value: shown, in: range) { on in if !on { done(value) } }.tint(TEXT).frame(minHeight: 44).accessibilityLabel(name).accessibilityValue(text(value))
                .accessibilityAdjustableAction { d in value = min(max(value + (d == .increment ? step : -step) * 3, range.lowerBound), range.upperBound); done(value) }
            Button { if let home { value = home; done(home) } } label: { Text(text(value)).font(.footnote).monospacedDigit().foregroundStyle(value == home ? MUTED : TEXT).frame(minWidth: 60, minHeight: 44, alignment: .trailing).contentShape(Rectangle()) }
                .buttonStyle(.plain).disabled(home == nil || value == home).accessibilityLabel("Set \(name) back to \(text(home ?? value))").accessibilityHidden(home == nil || value == home)
        }.lineLimit(1).padding(.horizontal, 16).frame(minHeight: 48).dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
}

/// A page over the camera: a bar at the top, and the rest.
struct PageFrame<Bar: View, Content: View>: View {
    @ViewBuilder let bar: Bar; @ViewBuilder let content: Content
    var body: some View { VStack(spacing: 0) { HStack(spacing: 0) { bar }.buttonStyle(Word()).foregroundStyle(TEXT).frame(minHeight: 48).padding(.horizontal, 4); content }.frame(maxWidth: .infinity, maxHeight: .infinity).background(BG.ignoresSafeArea()) }
}
