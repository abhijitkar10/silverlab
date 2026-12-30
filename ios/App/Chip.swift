import CoreVideo
import Metal

/// The viewfinder's picture, made on the graphics chip: the camera's frame goes back to linear light, then gets the look, with the same
/// sums as Android's shader (`Look.MATHS` in Kotlin).
final class Chip {
    static let WIDE = 720, TALL = 960
    let device: MTLDevice
    private let queue: MTLCommandQueue, scene: MTLRenderPipelineState, look: MTLRenderPipelineState, grid: MTLRenderPipelineState
    private let view: MTLTexture, tiny: MTLTexture, bucket: MTLBuffer
    private var grains: MTLTexture?, worn: Look.Recipe?, cache: CVMetalTextureCache?

    init?() {
        guard let d = MTLCreateSystemDefaultDevice(), let q = d.makeCommandQueue() else { return nil }
        func texture(_ f: MTLPixelFormat, _ w: Int, _ h: Int) -> MTLTexture? {
            let t = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: f, width: w, height: h, mipmapped: false); t.usage = [.renderTarget, .shaderRead]; t.storageMode = .private; return d.makeTexture(descriptor: t)
        }
        do {
            // Compiled here, not when the app is built, so the names of the numbers are only written down once.
            let all = try d.makeLibrary(source: Self.SOURCE, options: nil)
            func step(_ name: String, _ f: MTLPixelFormat) throws -> MTLRenderPipelineState {
                let p = MTLRenderPipelineDescriptor(); p.vertexFunction = all.makeFunction(name: "corner"); p.fragmentFunction = all.makeFunction(name: name); p.colorAttachments[0].pixelFormat = f
                return try d.makeRenderPipelineState(descriptor: p)
            }
            scene = try step("scene", .rgb10a2Unorm); look = try step("dress", .bgra8Unorm); grid = try step("shrink", .rgba32Float)
        } catch { NSLog("No viewfinder: \(error)"); return nil }
        guard let v = texture(.rgb10a2Unorm, Self.WIDE, Self.TALL), let t = texture(.rgba32Float, 48, 36), let b = d.makeBuffer(length: 48 * 36 * 16, options: .storageModeShared) else { return nil }
        device = d; queue = q; view = v; tiny = t; bucket = b
        CVMetalTextureCacheCreate(nil, nil, d, nil, &cache)
    }

    /// The numbers the shader takes, and how many parts each has.
    private static let NUMBERS: [(String, Int)] = ["gain", "sat", "mono", "slide", "clip", "edge", "unit", "um", "bits", "soft", "tape", "smear", "late", "ring", "sway", "phase"].map { ($0, 1) }
        + ["along", "at0", "at1", "at2", "size"].map { ($0, 2) }
        + ["shake", "balance", "contrast", "bw", "grey", "slope", "hal", "rough", "d0", "d1", "d2", "s0", "s1", "s2", "w0", "w1", "w2", "m0", "m1", "m2"].map { ($0, 3) }

    /// Linear sRGB, which phones make, to linear Rec.2020.
    private static let SOURCE = """
    #include <metal_stdlib>
    using namespace metal;
    #define vec2 float2
    #define vec3 float3
    constexpr sampler smooth(filter::linear, address::clamp_to_edge);
    struct Point { float4 at [[position]]; };
    vertex Point corner(uint i [[vertex_id]]) { return { float4(i == 1 ? 3.0 : -1.0, i == 2 ? 3.0 : -1.0, 0.0, 1.0) }; }
    static vec3 srgb(vec3 x) { return mix(x * 12.92, 1.055 * pow(max(x, vec3(1e-6)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), x)); }
    static vec3 wide(vec3 c) { return clamp(vec3(dot(c, vec3(.6274, .3293, .0433)), dot(c, vec3(.0691, .9195, .0114)), dot(c, vec3(.0164, .0880, .8956))), 0.0, 1.0); }
    // The frame is an sRGB texture, so reading it gives linear light. ease is from Look.ease, and the sum is Look.bend.
    fragment float4 scene(Point in [[stage_in]], texture2d<float> frame [[texture(0)]], constant float4x4 &place [[buffer(0)]], constant vec3 &ease [[buffer(1)]]) {
        vec2 whole = vec2(\(WIDE), \(TALL)), p = in.at.xy / whole - 0.5; float r = length(p * whole) / (0.5 * length(whole));
        if (ease.x > 0.0 && r > 1e-4) p *= tan(ease.y * atan(r * ease.x)) / ease.z / r;
        return float4(srgb(wide(frame.sample(smooth, (place * float4(p + 0.5, 0.0, 1.0)).xy).rgb)), 1.0);
    }
    fragment float4 shrink(Point in [[stage_in]], texture2d<float> frame [[texture(0)]]) {
        vec3 sum = vec3(0.0);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) sum += frame.sample(smooth, (floor(in.at.xy) + (vec2(x, y) + 0.5) / 8.0) / vec2(48.0, 36.0)).rgb;
        return float4(wide(sum / 64.0), 1.0);
    }
    \(NUMBERS.enumerated().map { "#define \($1.0) v[\($0)].\("xyz".prefix($1.1))" }.joined(separator: "\n"))
    struct Dress {
        constant float4 *v; texture2d<float> view, grains;
        vec3 cam(vec2 p) { return view.sample(smooth, p / size).rgb; }
        vec3 speck(vec2 p) { return grains.read(uint2(int2(floor(p)) & \(Look.TILE - 1))).rgb; }
        float luma(vec3 c) { return dot(c, vec3(.299, .587, .114)); }
        vec3 source(vec2 p) {                                // the camera's picture, softened as Engine.fit and Engine.tape do
            if (tape > 0.0) {
                float y = 0.0; vec3 c = vec3(0.0);
                for (int i = -3; i <= 3; i++) { float k = float(i) / 4.0; y += (1.0 - abs(k)) / 4.0 * luma(cam(p + along * (k * tape * unit))); }
                for (int i = -4; i <= 4; i++) { float k = float(i) / 5.0; c += (1.0 - abs(k)) / 5.0 * cam(p + along * ((k * smear - late) * unit)); }
                y += ring * (y - (luma(cam(p - along * tape * unit)) + luma(cam(p + along * tape * unit))) / 2.0);
                return max(c + y - luma(c), 0.0);
            }
            vec3 c = cam(p);
            if (soft > 0.0) {
                for (int i = 0; i < 8; i++) { float a = float(i) * 2.39996; c += cam(p + soft * unit * sqrt((float(i) + 1.0) / 8.0) * vec2(cos(a), sin(a))); }
                c /= 9.0;
            }
            return c;
        }
        vec3 light(vec3 c) {
            vec3 lin = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
            float hot = clamp((max(lin.r, max(lin.g, lin.b)) - 0.9) * 10.0, 0.0, 1.0);   // as Engine.unclip
            return lin * (1.0 + 4.0 * hot * hot) * gain * balance;
        }
        vec3 layers(vec3 e) { return mono > 0.5 ? vec3(dot(e, bw)) : e; }
        vec3 logE(vec3 e) { return log2(max(e, vec3(1e-6)) / 0.18) * 0.30103; }
        vec3 grown(vec3 l, vec3 s, vec3 w) { return 1.0 / (1.0 + exp((s - l) / w)); }
        vec3 density(vec3 l) { return (d0 * grown(l, s0, w0) + d1 * grown(l, s1, w1) + d2 * grown(l, s2, w2) - grey) / slope; }

        vec3 look(vec2 p) {
            vec2 mid = p - size / 2.0; vec2 down = vec2(-along.y, along.x);
            vec2 q = vec2(dot(mid, along), dot(mid, down)) / unit;           // place in the upright picture, in video pixels
            vec3 n0 = (speck(q + at0) - 0.5) * bits; vec3 n1 = (speck(q + at1) - 0.5) * bits; vec3 n2 = (speck(q + at2) - 0.5) * bits;
            p += shake.xy * unit;
            if (sway > 0.0) p += along * (sway * unit * (sin(q.y * 0.0225 + phase) + 0.08 * bits * (speck(vec2(at2.x, q.y + at2.y)).r - 0.5)));
            vec3 e = light(source(p)) * shake.z;
            float px = unit / um;                            // points per micron of film
            if (hal.r + hal.b > 0.0) {                       // glow: 16 looks around the point, 70 and 260 microns wide
                vec3 g = vec3(0.0); float a = n0.r * 40.0;
                for (int i = 0; i < 16; i++) {
                    float k = float(i); float u = k < 10.0 ? (k + 0.5) / 10.0 : (k - 9.5) / 6.0;
                    float r = (k < 10.0 ? 70.0 : 260.0) * px * sqrt(-2.0 * log(1.0 - u)); a += 2.39996;
                    g += light(cam(p + r * vec2(cos(a), sin(a))));
                }
                e = (e + hal * g / 16.0) / (1.0 + hal);
            }
            vec3 around = vec3(0.0);
            if (edge > 0.0) { float r = 50.0 * px; around = (light(cam(p + vec2(r, 0.0))) + light(cam(p - vec2(r, 0.0))) + light(cam(p + vec2(0.0, r))) + light(cam(p - vec2(0.0, r)))) / 4.0; }
            if (clip > 0.0) {
                vec3 x = logE(min(e, vec3(clip)));
                if (edge > 0.0) x += clamp(edge * (x - logE(min(around, vec3(clip)))), -0.25, 0.25);
                if (tape <= 0.0) {
                    vec3 s = 0.18 / max(e, vec3(1e-6));
                    x += min(vec3(0.3), rough * sqrt(s + s * s * 0.02778)) * step(e, vec3(clip)) * vec3(n0.r + n0.g + n0.b, n1.r + n1.g + n1.b, n2.r + n2.g + n2.b);
                }
                e = 0.18 * pow(vec3(10.0), x);
                vec3 o = density(logE(vec3(dot(e, m0), dot(e, m1), dot(e, m2))));
                if (tape > 0.0) o += vec3(n0.r + n0.b, n0.r - .1942 * n0.g - .5094 * n0.b, n0.r + n0.g) / 255.0;    // streaks in brightness and two colours
                return clamp(o, 0.0, 1.0);
            }
            vec3 l = logE(layers(e));
            vec3 a = grown(l, s0, w0); vec3 b = grown(l, s1, w1); vec3 c = grown(l, s2, w2);
            vec3 x = (d0 * a + d1 * b + d2 * c - grey) / slope;
            x += clamp(edge * (x - density(logE(layers(around)))), -0.25, 0.25);
            x += sat * (x - dot(x, vec3(1.0 / 3.0)));
            vec3 fine = sqrt(d0 * a * (1.0 - a)); vec3 some = 0.75 * sqrt(d1 * b * (1.0 - b)); vec3 slow = 0.55 * sqrt(d2 * c * (1.0 - c));
            vec3 n = vec3(fine.r * n0.r + some.r * n0.g + slow.r * n0.b, fine.g * n1.r + some.g * n1.g + slow.g * n1.b, fine.b * n2.r + some.b * n2.g + slow.b * n2.b);
            x += rough * (mono > 0.5 ? n.rrr : n);
            vec3 o = slide > 0.5 ? min(pow(vec3(10.0), contrast * x - 0.745), vec3(1.0)) : 1.0 / (1.0 + 4.55556 * pow(vec3(10.0), -contrast * x));
            if (mono < 0.5) o = vec3(dot(o, vec3(1.6605, -.5876, -.0728)), dot(o, vec3(-.1246, 1.1329, -.0083)), dot(o, vec3(-.0182, -.1006, 1.1187)));
            return srgb(clamp(o, 0.0, 1.0));
        }
    };
    fragment float4 dress(Point in [[stage_in]], constant float4 *v [[buffer(0)]], texture2d<float> view [[texture(0)]], texture2d<float> grains [[texture(1)]]) {
        Dress d = { v, view, grains }; return float4(d.look(in.at.xy), 1.0);
    }
    """

    /// The camera's frame as something the chip can read, without copying it.
    private func texture(_ b: CVPixelBuffer) -> (MTLTexture, CVMetalTexture)? {
        var t: CVMetalTexture?; guard let cache else { return nil }
        CVMetalTextureCacheCreateTextureFromImage(nil, cache, b, nil, .bgra8Unorm_srgb, CVPixelBufferGetWidth(b), CVPixelBufferGetHeight(b), 0, &t)
        return t.flatMap { t in CVMetalTextureGetTexture(t).map { ($0, t) } }
    }

    /**
     Draws one frame. `place` is from `Look.place`, `ease` from `Look.ease`, and `along` from `Look.along`. The first call for a film is slow unless its recipe is ready.
     `gain` nil leaves the picture out and only measures. `measured` gets a 48 x 36 linear Rec.2020 copy of the frame, a moment later and on another thread.
     */
    func draw(_ frame: CVPixelBuffer, place: [Float], ease: [Float]?, recipe: Look.Recipe, gain: Float?, along: [Float], seconds: Float, on drawable: (any MTLDrawable)?, _ to: MTLTexture?, measured: (([Float]) -> Void)? = nil, wait: Bool = false) {
        guard let (texture, hold) = texture(frame), let work = queue.makeCommandBuffer() else { return }
        func pass(_ step: MTLRenderPipelineState, _ to: MTLTexture, _ set: (MTLRenderCommandEncoder) -> Void) {
            let d = MTLRenderPassDescriptor(); d.colorAttachments[0].texture = to; d.colorAttachments[0].loadAction = .dontCare; d.colorAttachments[0].storeAction = .store
            guard let e = work.makeRenderCommandEncoder(descriptor: d) else { return }
            e.setRenderPipelineState(step); set(e); e.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3); e.endEncoding()
        }
        if let to, let gain {
            pass(scene, view) { e in
                var ease = SIMD3<Float>(ease?[0] ?? 0, ease?[1] ?? 0, ease?[2] ?? 0)
                e.setFragmentTexture(texture, index: 0); e.setFragmentBytes(place, length: 64, index: 0); e.setFragmentBytes(&ease, length: 16, index: 1)
            }
            if recipe !== worn {
                let t = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba8Unorm, width: Look.TILE, height: Look.TILE, mipmapped: false)
                grains = device.makeTexture(descriptor: t); grains?.replace(region: MTLRegionMake2D(0, 0, Look.TILE, Look.TILE), mipmapLevel: 0, withBytes: recipe.grain, bytesPerRow: Look.TILE * 4); worn = recipe
            }
            let all = recipe.numbers.merging(Look.moment(film: recipe.film, seconds: seconds)) { $1 }
                .merging(["gain": [gain], "along": along, "size": [Float(Self.WIDE), Float(Self.TALL)], "unit": [Float(Self.TALL) / Float(Look.WIDTH)]]) { $1 }
            let v = Self.NUMBERS.map { n in let a = all[n.0]!; return SIMD4<Float>(a[0], a.count > 1 ? a[1] : 0, a.count > 2 ? a[2] : 0, 0) }
            pass(look, to) { e in e.setFragmentBytes(v, length: v.count * 16, index: 0); e.setFragmentTexture(view, index: 0); e.setFragmentTexture(grains, index: 1) }
        }
        if let measured { let b = bucket
            pass(grid, tiny) { $0.setFragmentTexture(texture, index: 0) }
            if let e = work.makeBlitCommandEncoder() {
                e.copy(from: tiny, sourceSlice: 0, sourceLevel: 0, sourceOrigin: MTLOrigin(), sourceSize: MTLSize(width: 48, height: 36, depth: 1), to: b, destinationOffset: 0, destinationBytesPerRow: 48 * 16, destinationBytesPerImage: 48 * 36 * 16); e.endEncoding()
            }
            work.addCompletedHandler { _ in let p = b.contents().assumingMemoryBound(to: Float.self); measured((0..<48 * 36 * 3).map { p[$0 / 3 * 4 + $0 % 3] }) }
        }
        work.addCompletedHandler { _ in _ = hold }           // the frame must stay until the chip is done with it
        if let drawable { work.present(drawable) }
        work.commit(); if wait { work.waitUntilCompleted() }
    }
}
