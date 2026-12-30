#include <jni.h>
#include "jxl.h"

extern "C" JNIEXPORT jobject JNICALL Java_app_silverlab_Native_unpack(JNIEnv* env, jobject, jobject in, jint size, jint w, jint h, jint n) {
  auto* p = static_cast<const uint8_t*>(env->GetDirectBufferAddress(in));
  if (!p || size <= 0 || size > env->GetDirectBufferCapacity(in) || w <= 0 || h <= 0 || (n != 1 && n != 3)) return nullptr;
  uint16_t* out = decode(p, size, w, h, n);
  return out ? env->NewDirectByteBuffer(out, jlong(w) * h * n * 2) : nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_app_silverlab_Native_free(JNIEnv* env, jobject, jobject out) { free(env->GetDirectBufferAddress(out)); }
