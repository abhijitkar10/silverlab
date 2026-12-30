#include <jni.h>
#include <jxl/decode_cxx.h>
#include <jxl/thread_parallel_runner_cxx.h>

#include <cstdint>
#include <cstdlib>
#include <thread>

// Unpacks a JPEG XL picture of exactly w x h pixels and n colours into 16-bit numbers, as they were stored. The memory is ours, not Java's,
// because Android gives an app far less of its own than a big photo needs: hand it back with free.
static uint16_t* decode(const uint8_t* in, size_t size, uint32_t w, uint32_t h, uint32_t n) {
  auto dec = JxlDecoderMake(nullptr);
  auto run = JxlThreadParallelRunnerMake(nullptr, std::thread::hardware_concurrency());
  const JxlPixelFormat format = {n, JXL_TYPE_UINT16, JXL_NATIVE_ENDIAN, 0};
  const JxlBitDepth depth = {JXL_BIT_DEPTH_FROM_CODESTREAM, 0, 0};
  uint16_t* out = nullptr;
  if (JxlDecoderSubscribeEvents(dec.get(), JXL_DEC_BASIC_INFO | JXL_DEC_FULL_IMAGE) != JXL_DEC_SUCCESS ||
      JxlDecoderSetParallelRunner(dec.get(), JxlThreadParallelRunner, run.get()) != JXL_DEC_SUCCESS ||
      JxlDecoderSetKeepOrientation(dec.get(), JXL_TRUE) != JXL_DEC_SUCCESS ||
      JxlDecoderSetInput(dec.get(), in, size) != JXL_DEC_SUCCESS) return nullptr;
  JxlDecoderCloseInput(dec.get());
  for (;;) {
    switch (JxlDecoderProcessInput(dec.get())) {
      case JXL_DEC_BASIC_INFO: {
        JxlBasicInfo info;
        if (JxlDecoderGetBasicInfo(dec.get(), &info) != JXL_DEC_SUCCESS || info.xsize != w || info.ysize != h ||
            info.num_color_channels != n || info.bits_per_sample > 16 || info.exponent_bits_per_sample) return nullptr;
        break;
      }
      case JXL_DEC_NEED_IMAGE_OUT_BUFFER: {
        const size_t bytes = size_t(w) * h * n * 2;
        if (out || !(out = static_cast<uint16_t*>(malloc(bytes)))) { free(out); return nullptr; }
        if (JxlDecoderSetImageOutBuffer(dec.get(), &format, out, bytes) != JXL_DEC_SUCCESS ||
            JxlDecoderSetImageOutBitDepth(dec.get(), &depth) != JXL_DEC_SUCCESS) { free(out); return nullptr; }
        break;
      }
      case JXL_DEC_FULL_IMAGE: return out;
      default: free(out); return nullptr;   // damaged, cut short or not JPEG XL
    }
  }
}

extern "C" JNIEXPORT jobject JNICALL Java_app_silverlab_Native_unpack(JNIEnv* env, jobject, jobject in, jint size, jint w, jint h, jint n) {
  auto* p = static_cast<const uint8_t*>(env->GetDirectBufferAddress(in));
  if (!p || size <= 0 || size > env->GetDirectBufferCapacity(in) || w <= 0 || h <= 0 || (n != 1 && n != 3)) return nullptr;
  uint16_t* out = decode(p, size, w, h, n);
  return out ? env->NewDirectByteBuffer(out, jlong(w) * h * n * 2) : nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_app_silverlab_Native_free(JNIEnv* env, jobject, jobject out) { free(env->GetDirectBufferAddress(out)); }
