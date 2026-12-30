import Foundation
import QuartzCore
import CoreVideo

/// The live picture: measures each frame's light with the photo's own rules and draws it in the chosen look. Everything here belongs to `queue`.
final class Live {
    let queue = DispatchQueue(label: "live", qos: .userInteractive), chip = Chip(), layer: CAMetalLayer
    /// Whether the scene is mostly greens and blues.
    var onNatural: (Bool) -> Void = { _ in }
    private var place = Look.place(rotation: 90), gain: Float = 0, count = 0, recipe: Look.Recipe?
    var ease: [Float]?, ev: Float = 0, along = Look.along(turn: 0)

    init(layer: CAMetalLayer) {
        self.layer = layer; layer.device = chip?.device; layer.pixelFormat = .bgra8Unorm; layer.framebufferOnly = true
        layer.drawableSize = CGSize(width: Chip.WIDE, height: Chip.TALL); layer.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
    }
    /// Changes something from any thread, before the next frame.
    func set(_ change: @escaping (Live) -> Void) { queue.async { [self] in change(self) } }
    func place(rotation: Int, mirror: Bool) { set { let new = Look.place(rotation: rotation, mirror: mirror); if new != $0.place { $0.place = new; $0.gain = 0 } } }
    func wear(_ film: Film) { set { $0.recipe = Look.recipe(film: film) } }

    func frame(_ picture: CVPixelBuffer, light: Float) {
        guard let chip, let recipe else { return }
        let measure = count % 4 == 0; count += 1; let shown = gain > 0 ? layer.nextDrawable() : nil
        chip.draw(picture, place: place, ease: ease, recipe: recipe, gain: gain > 0 ? gain * exp2(ev) : nil, along: along, seconds: Float(CACurrentMediaTime().truncatingRemainder(dividingBy: 100_000)),
            on: shown, shown?.texture, measured: measure ? { [self] grid in queue.async { [self] in judge(grid, light, recipe.film) } } : nil)
    }

    /// Meters a frame with the same rules as the final photo, so what you see is what you get.
    private func judge(_ grid: [Float], _ light: Float, _ film: Film) {
        let luma = (0..<48 * 36).map { 0.2627 * grid[$0 * 3] + 0.6780 * grid[$0 * 3 + 1] + 0.0593 * grid[$0 * 3 + 2] }, want = Engine.meter(luma: luma, ev: light, film: film)
        gain = gain == 0 ? want : gain * pow(want / gain, 0.3)
        func byte(_ v: Float) -> UInt32 { UInt32(pow(min(max(v * gain, 0), 1), 1 / 2.2) * 255) }
        onNatural(natural(pixels: (0..<48 * 36).map { byte(grid[$0 * 3]) << 16 | byte(grid[$0 * 3 + 1]) << 8 | byte(grid[$0 * 3 + 2]) }))
    }
}
