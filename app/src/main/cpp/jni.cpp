#include <jni.h>

#include "anim.h"

#ifndef HAVE_GIFSKI
AnimEncoder* openGifskiEncoder(const char*, int, int, int) { return nullptr; }
bool hasGifski() { return false; }
#endif

#define JNI_FN(name) Java_app_looplab_codec_Native_##name

namespace {

struct Path {
    JNIEnv* env;
    jstring js;
    const char* chars;
    Path(JNIEnv* e, jstring s) : env(e), js(s), chars(e->GetStringUTFChars(s, nullptr)) {}
    ~Path() { env->ReleaseStringUTFChars(js, chars); }
};

const uint8_t* frameBytes(JNIEnv* env, jobject buffer, int w, int h) {
    auto* p = (const uint8_t*)env->GetDirectBufferAddress(buffer);
    if (!p || env->GetDirectBufferCapacity(buffer) < (jlong)w * h * 4) return nullptr;
    return p;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL JNI_FN(decoderOpen)(JNIEnv* env, jclass, jstring path, jboolean webp) {
    Path p(env, path);
    return (jlong)(webp ? openWebpDecoder(p.chars) : openGifDecoder(p.chars));
}

JNIEXPORT jlongArray JNICALL JNI_FN(decoderInfo)(JNIEnv* env, jclass, jlong handle) {
    auto* d = (AnimDecoder*)handle;
    jlong v[4] = {d->width, d->height, d->frameCount, d->durationMs};
    jlongArray out = env->NewLongArray(4);
    env->SetLongArrayRegion(out, 0, 4, v);
    return out;
}

JNIEXPORT jint JNICALL JNI_FN(decoderNext)(JNIEnv*, jclass, jlong handle) {
    auto* d = (AnimDecoder*)handle;
    d->current = nullptr;
    return d->next(&d->current);
}

JNIEXPORT jboolean JNICALL JNI_FN(decoderRead)(JNIEnv* env, jclass, jlong handle, jobject out, jint outW, jint outH) {
    auto* d = (AnimDecoder*)handle;
    auto* dst = (uint8_t*)frameBytes(env, out, outW, outH);
    if (!dst || !d->current) return JNI_FALSE;
    resizeRGBA(d->current, d->width, d->height, dst, outW, outH);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI_FN(decoderClose)(JNIEnv*, jclass, jlong handle) { delete (AnimDecoder*)handle; }

JNIEXPORT jlong JNICALL JNI_FN(gifOpen)(JNIEnv* env, jclass, jstring path, jint w, jint h, jint threshold,
                                        jboolean dither, jint bg) {
    Path p(env, path);
    GifOptions o{threshold, dither != 0, {(uint8_t)(bg >> 16), (uint8_t)(bg >> 8), (uint8_t)bg}};
    return (jlong)openGifEncoder(p.chars, w, h, o);
}

JNIEXPORT jlong JNICALL JNI_FN(gifskiOpen)(JNIEnv* env, jclass, jstring path, jint w, jint h, jint quality) {
    Path p(env, path);
    return (jlong)openGifskiEncoder(p.chars, w, h, quality);
}

JNIEXPORT jboolean JNICALL JNI_FN(hasGifski)(JNIEnv*, jclass) { return hasGifski(); }

JNIEXPORT jlong JNICALL JNI_FN(webpOpen)(JNIEnv* env, jclass, jstring path, jint w, jint h, jfloat quality,
                                         jint method, jboolean lossless) {
    Path p(env, path);
    return (jlong)openWebpEncoder(p.chars, w, h, quality, method, lossless != 0);
}

JNIEXPORT jboolean JNICALL JNI_FN(encoderAdd)(JNIEnv* env, jclass, jlong handle, jobject frame, jint w, jint h,
                                              jlong tsMs) {
    const uint8_t* rgba = frameBytes(env, frame, w, h);
    return rgba && ((AnimEncoder*)handle)->add(rgba, tsMs);
}

JNIEXPORT jboolean JNICALL JNI_FN(encoderFinish)(JNIEnv*, jclass, jlong handle, jlong endMs) {
    return ((AnimEncoder*)handle)->finish(endMs);
}

JNIEXPORT void JNICALL JNI_FN(encoderClose)(JNIEnv*, jclass, jlong handle) { delete (AnimEncoder*)handle; }

}  // extern "C"
