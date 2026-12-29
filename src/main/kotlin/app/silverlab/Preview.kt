package app.silverlab

import android.graphics.RenderEffect
import android.graphics.RuntimeShader

/** Live viewfinder version of [Engine]'s colour maths. Grain, glow and edge effects only appear in the photo. */
class Preview {
    private val shader = RuntimeShader("""
        uniform shader content;
        uniform float gain, sat, mono, slide, clip;           // clip above 0 means a digital camera
        uniform float3 balance, contrast, bw, grey, slope;
        uniform float3 d0, d1, d2, s0, s1, s2, w0, w1, w2;   // fast, medium, slow crystals: density, speed, spread
        uniform float3 m0, m1, m2;
        half4 main(float2 p) {
            float3 c = float3(content.eval(p).rgb);
            float3 lin = mix(c / 12.92, pow((c + 0.055) / 1.055, float3(2.4)), step(0.04045, c));
            float3 e = float3(dot(lin, float3(.6274, .3293, .0433)), dot(lin, float3(.0691, .9195, .0114)), dot(lin, float3(.0164, .0880, .8956)));
            float hot = clamp((max(e.r, max(e.g, e.b)) - 0.9) * 10.0, 0.0, 1.0);   // as Engine.unclip
            e *= (1.0 + 4.0 * hot * hot) * gain * balance;
            if (mono > 0.5) e = float3(dot(e, bw));
            if (clip > 0.0) { e = min(e, float3(clip)); e = float3(dot(e, m0), dot(e, m1), dot(e, m2)); }
            float3 l = log2(max(e, float3(1e-6)) / 0.18) * 0.30103;
            float3 x = (d0 / (1.0 + exp((s0 - l) / w0)) + d1 / (1.0 + exp((s1 - l) / w1)) + d2 / (1.0 + exp((s2 - l) / w2)) - grey) / slope;
            x += sat * (x - dot(x, float3(1.0 / 3.0)));
            float3 o = slide > 0.5 ? min(pow(float3(10.0), contrast * x - 0.745), float3(1.0)) : 1.0 / (1.0 + 4.55556 * pow(float3(10.0), -contrast * x));
            if (mono < 0.5) o = float3(dot(o, float3(1.6605, -.5876, -.0728)), dot(o, float3(-.1246, 1.1329, -.0083)), dot(o, float3(-.0182, -.1006, 1.1187)));
            o = clamp(o, 0.0, 1.0);
            o = mix(o * 12.92, 1.055 * pow(max(o, float3(1e-6)), float3(1.0 / 2.4)) - 0.055, step(0.0031308, o));
            if (clip > 0.0) o = clamp(x, 0.0, 1.0);
            return half4(half3(o), 1.0);
        }
    """)

    fun effect(film: Film, gain: Float): RenderEffect {
        val s = Engine.stock(film)
        fun each(name: String, f: (Int) -> Float) = shader.setFloatUniform(name, FloatArray(3) { f(it.coerceAtMost(s.layers - 1)) })
        shader.setFloatUniform("gain", gain); shader.setFloatUniform("sat", film.sat)
        shader.setFloatUniform("mono", if (film.bw != null) 1f else 0f); shader.setFloatUniform("slide", if (film.reversal) 1f else 0f)
        shader.setFloatUniform("balance", film.balance); shader.setFloatUniform("bw", film.bw ?: FloatArray(3))
        each("contrast") { film.contrast[it] }; each("grey") { s.grey[it] }; each("slope") { s.slope[it] }
        shader.setFloatUniform("clip", film.digital?.clip ?: 0f)
        for (j in 0..2) shader.setFloatUniform("m$j", FloatArray(3) { film.digital?.mix?.get(j * 3 + it) ?: 0f })
        for (j in 0..2) { each("d$j") { film.curves[it][j * 3] }; each("s$j") { film.curves[it][j * 3 + 1] - s.anchor[it] }; each("w$j") { film.curves[it][j * 3 + 2] } }
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }
}
