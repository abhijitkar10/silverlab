// The loops that touch every pixel, about four times as fast as in Kotlin. Each does exactly what the Kotlin beside its call does,
// which is still there for tests on a computer: change both together.
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

using std::max;
using std::min;

namespace {
constexpr int Q = 4, N = 512;                                        // Frame.kt's Q, Grain.N
constexpr int SHIFT = 14, BASE = (127 - 20) << 23, STEPS = 30 * 512;   // Engine.slot
constexpr float X_MIN = -4, X_STEP = 8.5f / 16384;

/** A Java array, held still while we use it. No other Java calls are allowed until every one of these is gone. */
template <typename T>
struct Held {
  JNIEnv* env; jarray array; T* at; jint mode;
  Held(JNIEnv* e, jobject a, jint m = JNI_ABORT) : env(e), array(static_cast<jarray>(a)), at(a ? static_cast<T*>(e->GetPrimitiveArrayCritical(array, nullptr)) : nullptr), mode(m) {}
  ~Held() { if (at) env->ReleasePrimitiveArrayCritical(array, const_cast<void*>(static_cast<const void*>(at)), mode); }
  Held(const Held&) = delete;
};

inline int slot(float e) {
  if (!(e > 1e-6f)) return 0;
  int32_t b; memcpy(&b, &e, 4); return min(max((b - BASE) >> SHIFT, 0), STEPS - 1);
}
inline float unit(float v) { return min(max(v, 0.f), 1.f); }

/** Where each pixel of a row falls between the points of a map at 1/Q size. */
struct Spots {
  std::vector<int> u; std::vector<float> f;
  Spots(int w, int gw) : u(w), f(w) { for (int x = 0; x < w; x++) { float g = min(max((x + .5f) / Q - .5f, 0.f), gw - 1.f); u[x] = int(g); f[x] = g - u[x]; } }
};
/** Row [y] of a map at 1/Q size, stretched to full size. */
void stretch(const float* map, int gw, int gh, int y, const Spots& s, int w, float* line, float* out) {
  float g = min(max((y + .5f) / Q - .5f, 0.f), gh - 1.f); int v0 = int(g), v1 = min(v0 + 1, gh - 1); float f = g - v0;
  const float *a = map + size_t(v0) * gw, *b = map + size_t(v1) * gw;
  for (int u = 0; u < gw; u++) line[u] = a[u] * (1 - f) + b[u] * f;
  line[gw] = line[gw - 1];
  for (int x = 0; x < w; x++) out[x] = line[s.u[x]] * (1 - s.f[x]) + line[s.u[x] + 1] * s.f[x];
}

/** Two pixels of a mosaic row at a time: [K0] and [K1] are their colours, and [side0] is what lies beside a green one. */
template <int K, int BESIDE>
inline void pixel(const float* p, int bw, const float* m, float* o) {
  float c = p[0], near = p[-1] + p[1], vert = p[-bw] + p[bw], far = p[-2] + p[2], vfar = p[-2 * bw] + p[2 * bw];
  float diag = p[-bw - 1] + p[-bw + 1] + p[bw - 1] + p[bw + 1], r, g, b;
  if (K == 1) {
    float across = (5 * c + 4 * near - far - diag + .5f * vfar) / 8, down = (5 * c + 4 * vert - vfar - diag + .5f * far) / 8;
    g = c; r = BESIDE == 0 ? across : down; b = BESIDE == 0 ? down : across;
  } else {
    float other = (6 * c + 2 * diag - 1.5f * (far + vfar)) / 8;
    g = (4 * c + 2 * (near + vert) - far - vfar) / 8; r = K == 0 ? c : other; b = K == 0 ? other : c;
  }
  r = min(r, 1.f); g = min(g, 1.f); b = min(b, 1.f);
  for (int i = 0; i < 3; i++) o[i] = max(0.f, m[i * 3] * r + m[i * 3 + 1] * g + m[i * 3 + 2] * b);
}
template <int K0, int K1>
void pairs(const float* p, int bw, int w, const float* m, float* o) {
  int x = 0;
  for (; x + 1 < w; x += 2) { pixel<K0, K1>(p + x, bw, m, o + x * 3); pixel<K1, K0>(p + x + 1, bw, m, o + x * 3 + 3); }
  if (x < w) pixel<K0, K1>(p + x, bw, m, o + x * 3);
}
}  // namespace

/** RawFrame.rows. [zero] is what a 0 most likely was, for each place in the mosaic; [scale] turns levels above black into balanced light. */
extern "C" JNIEXPORT void JNICALL Java_app_silverlab_Native_rows(JNIEnv* env, jobject, jshortArray data_, jint w, jint h, jint y0, jint y1, jintArray mosaic_,
    jfloatArray zero_, jfloatArray black_, jfloatArray scale_, jfloatArray m_, jfloatArray out_) {
  jint mosaic[4]; jfloat zero[4], black[4], scale[4], m[9];
  env->GetIntArrayRegion(mosaic_, 0, 4, mosaic); env->GetFloatArrayRegion(zero_, 0, 4, zero); env->GetFloatArrayRegion(black_, 0, 4, black);
  env->GetFloatArrayRegion(scale_, 0, 4, scale); env->GetFloatArrayRegion(m_, 0, 9, m);
  const int bw = w + 4; std::vector<float> b(size_t(bw) * (y1 - y0 + 4));      // 2-pixel mirrored border
  Held<const uint16_t> data(env, data_); Held<float> out(env, out_, 0);
  for (int y = y0 - 2; y < y1 + 2; y++) {
    int sy = y < 0 ? -y : y >= h ? 2 * h - 2 - y : y; const uint16_t* d = data.at + size_t(sy) * w; float* o = &b[size_t(y - y0 + 2) * bw + 2]; int s = (sy & 1) * 2;
    const float z0 = zero[s] - black[s], z1 = zero[s + 1] - black[s + 1], b0 = black[s], b1 = black[s + 1], k0 = scale[s], k1 = scale[s + 1];
    int x = 0;
    for (; x + 1 < w; x += 2) { o[x] = min((d[x] ? d[x] - b0 : z0) * k0, 1.f); o[x + 1] = min((d[x + 1] ? d[x + 1] - b1 : z1) * k1, 1.f); }
    if (x < w) o[x] = min((d[x] ? d[x] - b0 : z0) * k0, 1.f);
    o[-1] = o[1]; o[-2] = o[2]; o[w] = o[w - 2]; o[w + 1] = o[w - 3];
  }
  for (int y = y0; y < y1; y++) {
    const float* p = &b[size_t(y - y0 + 2) * bw + 2]; float* o = out.at + size_t(y - y0) * w * 3; const int* k = mosaic + (y & 1) * 2;
    if (k[0] == 1) { if (k[1] == 0) pairs<1, 0>(p, bw, w, m, o); else pairs<1, 2>(p, bw, w, m, o); }
    else if (k[0] == 0) pairs<0, 1>(p, bw, w, m, o); else pairs<2, 1>(p, bw, w, m, o);
  }
}

/** Engine.blur, for rows (or, when [across] is false, columns) y0 until y1. [k] is half of the bell curve. */
extern "C" JNIEXPORT void JNICALL Java_app_silverlab_Native_blur(JNIEnv* env, jobject, jfloatArray src_, jfloatArray out_, jint w, jint h, jfloatArray k_, jboolean across, jint y0, jint y1) {
  const int r = env->GetArrayLength(k_) - 1; std::vector<float> k(r + 1), pad(w + 2 * r); env->GetFloatArrayRegion(k_, 0, r + 1, k.data());
  Held<const float> src(env, src_); Held<float> out(env, out_, 0);
  for (int y = y0; y < y1; y++) {
    const float* s = src.at + size_t(y) * w; float* o = out.at + size_t(y) * w;
    if (across) {
      float* p = pad.data() + r; memcpy(p, s, w * 4); for (int i = 1; i <= r; i++) { p[-i] = s[0]; p[w - 1 + i] = s[w - 1]; }
      for (int x = 0; x < w; x++) o[x] = p[x] * k[0];
      for (int i = 1; i <= r; i++) { const float c = k[i], *a = p - i, *b = p + i; for (int x = 0; x < w; x++) o[x] += c * (a[x] + b[x]); }
    } else {
      for (int x = 0; x < w; x++) o[x] = s[x] * k[0];
      for (int i = 1; i <= r; i++) { const float c = k[i], *a = src.at + size_t(max(0, y - i)) * w, *b = src.at + size_t(min(h - 1, y + i)) * w; for (int x = 0; x < w; x++) o[x] += c * (a[x] + b[x]); }
    }
  }
}

/**
 * The film loop of Engine.develop, for rows y0 until y1. [maps] are at 1/Q size: glow for each layer, spent developer for each layer, light, then
 * the four of Engine.calm; any may be null. [tables] are the stock's exposure tables, its print tables, then the grain patches. [p] is gain, edge,
 * saturation, 3 of balance, 3 of halation, 3 of black and white mix and 9 of colour mix.
 */
extern "C" JNIEXPORT void JNICALL Java_app_silverlab_Native_film(JNIEnv* env, jobject, jfloatArray rgb_, jintArray out_, jint w, jint h, jint y0, jint y1, jint n, jfloat clip,
    jobjectArray maps_, jobjectArray tables_, jintArray codes_, jintArray at_, jfloatArray p_) {
  jobject mo[11], to[9]; const int maps_n = 4 + n + 4; jfloat p[21];
  for (int i = 0; i < maps_n; i++) mo[i] = env->GetObjectArrayElement(maps_, i);
  for (int i = 0; i < 2 * n + 3; i++) to[i] = env->GetObjectArrayElement(tables_, i);
  env->GetFloatArrayRegion(p_, 0, 21, p);
  const float gain = p[0], edge = p[1], sat = p[2], *bal = p + 3, *hal = p + 6, *bw = p + 9, *k9 = p + 12; const bool mono = n == 1;
  const int gw = w / Q, gh = h / Q; Spots spots(w, gw); std::vector<float> line(gw + 1), wide(size_t(w) * 11), store(size_t(w) * 7);
  float *e[3] = {&store[0], &store[w], &store[w * 2]}, *x[3] = {&store[w * 3], &store[w * 4], &store[w * 5]}, *power = &store[w * 6]; std::vector<float> noise(size_t(w) * 3);
  Held<float> rgb(env, rgb_); Held<jint> out(env, out_, 0); Held<const jint> codes(env, codes_), at(env, at_);
  Held<const float> m0(env, mo[0]), m1(env, mo[1]), m2(env, mo[2]), m3(env, mo[3]), m4(env, mo[4]), m5(env, n == 3 ? mo[5] : nullptr), light(env, mo[3 + n]),
      c0(env, mo[4 + n]), c1(env, mo[5 + n]), c2(env, mo[6 + n]), c3(env, mo[7 + n]);
  Held<const float> t0(env, to[0]), t1(env, n == 3 ? to[1] : nullptr), t2(env, n == 3 ? to[2] : nullptr), s0(env, to[n]), s1(env, n == 3 ? to[4] : nullptr), s2(env, n == 3 ? to[5] : nullptr),
      g0(env, to[2 * n]), g1(env, to[2 * n + 1]), g2(env, to[2 * n + 2]);
  const float *glow[3] = {m0.at, m1.at, m2.at}, *spent[3] = {m3.at, m4.at, m5.at}, *calm[4] = {c0.at, c1.at, c2.at, c3.at}, *table[3] = {t0.at, t1.at, t2.at}, *print[3] = {s0.at, s1.at, s2.at}, *tiles[3] = {g0.at, g1.at, g2.at};
  auto row = [&](int i) { return &wide[size_t(i) * w]; };
  auto tone = [&](float v) { return codes.at[int(unit(v) * 65535)]; };
  auto scan = [&](int c, float v) { return print[c][min(max(int((v - X_MIN) / X_STEP), 0), 16383)]; };

  for (int y = y0; y < y1; y++) {
    float* in = rgb.at + size_t(y - y0) * w * 3;
    if (calm[3]) {      // Engine.settle
      for (int i = 0; i < 4; i++) stretch(calm[i], gw, gh, y, spots, w, line.data(), row(7 + i));
      const float *a = row(7), *b = row(8), *c = row(9), *k = row(10);
      for (int i = 0; i < w; i++) { float *q = in + i * 3, l = .2627f * q[0] + .678f * q[1] + .0593f * q[2], t = k[i];
        if (t != 0) { q[0] = max(0.f, q[0] * (1 - t) + t * (l + a[i])); q[1] = max(0.f, q[1] * (1 - t) + t * (l + b[i])); q[2] = max(0.f, q[2] * (1 - t) + t * (l + c[i])); } }
    }
    for (int i = 0; i < w; i++) { const float* q = in + i * 3; float c = unit((max(q[0], max(q[1], q[2])) - .9f) * 10); power[i] = (1 + clip * c * c) * gain; }
    if (light.at) { stretch(light.at, gw, gh, y, spots, w, line.data(), row(6)); const float* l = row(6); for (int i = 0; i < w; i++) power[i] *= l[i]; }
    for (int c = 0; c < 3; c++) {
      const float b = bal[c]; float* o = e[c]; for (int i = 0; i < w; i++) o[i] = in[i * 3 + c] * power[i] * b;
      if (hal[c] != 0) { stretch(glow[c], gw, gh, y, spots, w, line.data(), row(0)); const float *l = row(0), a = hal[c], d = 1 + a; for (int i = 0; i < w; i++) o[i] = (o[i] + a * l[i]) / d; }
    }
    if (mono) for (int i = 0; i < w; i++) e[0][i] = bw[0] * e[0][i] + bw[1] * e[1][i] + bw[2] * e[2][i];
    for (int c = 0; c < n; c++) {
      stretch(spent[c], gw, gh, y, spots, w, line.data(), row(3)); const float *l = row(3), *t = table[c]; float* z = &noise[size_t(c) * w];
      for (int from = 0; from < w; from += 64) {
        const int end = min(from + 64, int(w)); const float* patch[3]; int a[3];
        for (int j = 0; j < 3; j++) { a[j] = at.at[(from / 64 * n + c) * 3 + j]; patch[j] = tiles[j] + size_t((y + (a[j] >> 16)) & (N - 1)) * N; }
        for (int i = from; i < end; i++) {
          // Edge effect: developer worn out by dense areas seeps next door, fresh developer seeps back.
          const float* q = t + slot(e[c][i]) * 4; x[c][i] = q[0] + min(max(edge * (q[0] - l[i]), -.25f), .25f);
          z[i] = q[1] * patch[0][unsigned(i + a[0]) & (N - 1)] + q[2] * patch[1][unsigned(i + a[1]) & (N - 1)] + q[3] * patch[2][unsigned(i + a[2]) & (N - 1)];
        }
      }
    }
    jint* o = out.at + size_t(y) * w; const float *za = &noise[0], *zb = &noise[w], *zc = &noise[size_t(w) * 2];
    if (mono) for (int i = 0; i < w; i++) { int v = tone(scan(0, x[0][i] + za[i])); o[i] = jint(0xff000000u | uint32_t(v) << 16 | uint32_t(v) << 8 | uint32_t(v)); }
    else for (int i = 0; i < w; i++) {
      const float r = x[0][i], g = x[1][i], b = x[2][i], m = (r + g + b) / 3;
      const float u = scan(0, r + sat * (r - m) + za[i]), v = scan(1, g + sat * (g - m) + zb[i]), q = scan(2, b + sat * (b - m) + zc[i]);
      o[i] = jint(0xff000000u | uint32_t(tone(k9[0] * u + k9[1] * v + k9[2] * q)) << 16 | uint32_t(tone(k9[3] * u + k9[4] * v + k9[5] * q)) << 8 | uint32_t(tone(k9[6] * u + k9[7] * v + k9[8] * q)));
    }
  }
}
