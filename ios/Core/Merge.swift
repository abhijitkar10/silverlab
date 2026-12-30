import Foundation

/// Averages a burst of RAW frames into one cleaner frame. Each later frame is lined up with the first in tiles, then blended pixel by
/// pixel, leaving out anything that moved. Shifts are whole 2x2 mosaic cells, so colours stay on their own pixels.
final class Merge {
    private struct Level { let a: Plane<Float>, w: Int, h: Int }
    private struct Shift { var x = 0, y = 0 }

    private let first: RawFrame, w: Int, h: Int       // in mosaic cells
    private let base: [Level], under: [Float], top: Float
    private let sum: Plane<Float>, weight: Plane<Float>
    private let raw: Plane<Float>, diff: Plane<Float>      // reused, as phones are short of memory
    /// Noise by brightness, judged from the first frame's finest detail: a bad later frame can't talk its way in.
    private var limit: [Float] = []

    init(first: RawFrame) {
        self.first = first; w = first.width / 2; h = first.height / 2; under = first.under; top = first.white
        base = Merge.pyramid(first.data, first.width, w, h)
        sum = Plane(first.data.count); weight = Plane(w * h); raw = Plane(w * h); diff = Plane(w * h)
        let a = base[0].a, w = w; limit = medians { i in let x = i % w; return x == 0 || x == w - 1 ? .nan : abs(a[i] - (a[i - 1] + a[i + 1]) / 2) }
    }

    @inline(__always) private static func value(_ v: UInt16, _ under: Float) -> Float { v == 0 ? under : Float(v) }
    @inline(__always) private func bin(_ v: Float) -> Int { Int(clamp((max(0, v) / top).squareRoot() * 15.99, 0, 15)) }
    private func medians(_ value: (Int) -> Float) -> [Float] {
        var s = [[Float]](repeating: [], count: 16)
        for i in stride(from: 0, to: w * h, by: 37) { let v = value(i); if !v.isNaN { s[bin(base[0].a[i])].append(v) } }
        var last = top / 400
        return s.map { if $0.count > 50 { last = $0.sorted()[$0.count / 2] }; return last }
    }

    /// Average frames used per pixel, for tests and logs.
    var depth: Float { 1 + Float((0..<w * h).reduce(0.0) { $0 + Double(weight[$1]) } / Double(w * h)) }

    private static func pyramid(_ d: [UInt16], _ fw: Int, _ w: Int, _ h: Int) -> [Level] {
        let a = Plane<Float>(w * h)
        d.withUnsafeBufferPointer { d in strips(h, 32) { y0, y1 in for y in y0..<y1 {
            let up = d.baseAddress! + y * 2 * fw, down = up + fw, to = a.p + y * w
            for x in 0..<w { to[x] = Float(Int32(up[x * 2]) &+ Int32(up[x * 2 + 1]) &+ Int32(down[x * 2]) &+ Int32(down[x * 2 + 1])) / 4 }
        } } }
        var out = [Level(a: a, w: w, h: h)]
        while out.count < 5 && min(out.last!.w, out.last!.h) >= 64 {
            let s = out.last!, nw = s.w / 2, nh = s.h / 2
            out.append(Level(a: Plane(nw * nh) { let p = s.a.p + ($0 / nw * s.w + $0 % nw) * 2; return (p[0] + p[1] + p[s.w] + p[s.w + 1]) / 4 }, w: nw, h: nh))
        }
        return out
    }

    /// Best shift for a block, searching `r` either way around `from`.
    private static func search(_ a: Level, _ b: Level, _ x0: Int, _ y0: Int, _ x1: Int, _ y1: Int, _ from: Shift, _ r: Int, _ step: Int) -> Shift {
        var best = Float.greatestFiniteMagnitude, at = Shift()
        for sy in from.y - r...from.y + r { for sx in from.x - r...from.x + r {
            var s: Float = 0, n = 0; let left = max(x0, -sx), right = min(x1, b.w - sx)
            if left < right { for y in stride(from: y0, to: y1, by: step) where 0..<b.h ~= y + sy {
                let p = a.a.p + y * a.w, q = b.a.p + (y + sy) * b.w + sx
                var x = left; while x < right { s += abs(p[x] - q[x]); n += 1; x += step }
            } }
            // A tiny pull towards the starting guess stops flat areas wandering.
            if n == 0 || n * step * step < (x1 - x0) * (y1 - y0) / 2 { continue }
            let cost = s / Float(n) * (1 + 0.002 * Float(abs(sx - from.x) + abs(sy - from.y)))
            if cost < best { best = cost; at = Shift(x: sx, y: sy) }
        } }
        return at
    }

    /// Merges every frame in `frames`, letting go of each one as it goes.
    func addAll(frames: inout [[UInt16]]) { while let last = frames.popLast() { add(data: last) } }

    func add(data: [UInt16]) {
        precondition(data.count == first.data.count, "Frames of a burst must be the same size")
        let w = w, h = h, fw = first.width, TILE = Merge.TILE, base = base, next = Merge.pyramid(data, fw, w, h), coarse = base.count - 1
        let g = Merge.search(base[coarse], next[coarse], 0, 0, base[coarse].w, base[coarse].h, Shift(), 8, 1)
        let tw = (w + TILE - 1) / TILE, th = (h + TILE - 1) / TILE
        let shift = [Shift](unsafeUninitializedCapacity: tw * th) { shift, count in
            let shift = shift; count = tw * th
            strips(th, 1) { ty, _ in for tx in 0..<tw {
                var s = g
                for l in stride(from: coarse - 1, through: 0, by: -1) {
                    let a = base[l], size = max(TILE >> l, 16), cx = (tx * TILE + TILE / 2) >> l, cy = (ty * TILE + TILE / 2) >> l
                    s = Merge.search(a, next[l], max(0, cx - size / 2), max(0, cy - size / 2), min(a.w, cx + size / 2), min(a.h, cy + size / 2), Shift(x: s.x * 2, y: s.y * 2), 2, l == 0 ? 2 : 1)
                }
                shift[ty * tw + tx] = s
            } }
        }

        // How far apart the frames are, smoothed over 3x3 cells; what's normal for noise is learnt per brightness.
        let a = base[0].a, b = next[0].a, raw = raw, diff = diff
        strips(h, 32) { y0, y1 in for y in y0..<y1 { for x in 0..<w {
            let s = shift[y / TILE * tw + x / TILE], yy = y + s.y, xx = x + s.x
            raw[y * w + x] = yy >= 0 && yy < h && xx >= 0 && xx < w ? b[yy * w + xx] - a[y * w + x] : .nan } } }
        strips(h, 32) { y0, y1 in for y in y0..<y1 { for x in 0..<w { var s: Float = 0, n: Float = 0
            for j in max(0, y - 1)...min(h - 1, y + 1) { for i in max(0, x - 1)...min(w - 1, x + 1) { s += raw[j * w + i]; n += 1 } }
            diff[y * w + x] = abs(s / n) } } }
        let noise = zip(medians { diff[$0] }, limit).map { max(min($0 * 1.48, $1 * 1.7), top / 4000) }

        let sum = sum, weight = weight, under = under
        data.withUnsafeBufferPointer { data in strips(h, 32) { y0, y1 in for y in y0..<y1 { for x in 0..<w {
            let i = y * w + x, d = diff[i]; if d.isNaN { continue }
            let k = clamp(2 - d / noise[bin(a[i])] / 2, 0, 1); if k == 0 { continue }   // full weight to 2 sigma, none past 4
            let s = shift[y / TILE * tw + x / TILE], from = (y + s.y) * 2 * fw + (x + s.x) * 2, to = y * 2 * fw + x * 2
            sum[to] += k * Merge.value(data[from], under[0]); sum[to + 1] += k * Merge.value(data[from + 1], under[1])
            sum[to + fw] += k * Merge.value(data[from + fw], under[2]); sum[to + fw + 1] += k * Merge.value(data[from + fw + 1], under[3])
            weight[i] += k
        } } } }
    }

    /// The merged frame, stored with extra bits so the smoother tones survive.
    func result() -> RawFrame {
        // Capped, because some sensors read past their own "white". Raised by `up`, so averages below black survive.
        let up = (-under.min()!).rounded(.up), scale = min((65535 / (first.white + up)).rounded(.down), 16), fw = first.width, w = w, sum = sum, weight = weight, under = under
        let out = first.data.withUnsafeBufferPointer { d in [UInt16](unsafeUninitializedCapacity: d.count) { out, count in
            let out = out; count = d.count; out.initialize(repeating: 0)
            strips(h, 32) { y0, y1 in for y in y0 * 2..<y1 * 2 { for x in 0..<w * 2 { let i = y * fw + x
                out[i] = UInt16(clamp(((Merge.value(d[i], under[y % 2 * 2 + x % 2]) + sum[i]) / (1 + weight[y / 2 * w + x / 2]) + up) * scale + 0.5, 1, 65535)) } } }
        } }
        return RawFrame(data: out, width: fw, height: first.height, cfa: first.cfa, black: first.black.map { ($0 + up) * scale }, white: (first.white + up) * scale, gains: first.gains, matrix: first.matrix, ev: first.ev, rotation: first.rotation)
    }

    private static let TILE = 64
    /// How many frames to take for a scene this bright.
    static func frames(ev: Float) -> Int { ev < 1.5 ? 8 : ev < 4 ? 6 : ev < 7 ? 4 : 1 }
}
