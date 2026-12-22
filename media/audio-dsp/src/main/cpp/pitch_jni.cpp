#include <jni.h>

#include <array>
#include <new>
#include <vector>

#include "pitch_core.h"

using pitchshift::PitchCore;

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeCreate(JNIEnv*, jclass, jint channels, jint sampleRate) {
    if (channels < 1 || channels > 2 || sampleRate < 8000 || sampleRate > 192000) return 0;

    PitchCore* core = new (std::nothrow) PitchCore(channels, sampleRate);
    return reinterpret_cast<jlong>(core);
}

JNIEXPORT void JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<PitchCore*>(handle);
}

JNIEXPORT void JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeSetPitch(JNIEnv*, jclass, jlong handle, jfloat factor) {
    if (auto* c = reinterpret_cast<PitchCore*>(handle)) c->setPitch(factor);
}

JNIEXPORT void JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeSetVoice(
        JNIEnv* env, jclass, jlong handle, jfloat formantSemitones,
        jfloat tonalityHz, jfloat gainDb, jfloatArray eq) {
    auto* c = reinterpret_cast<PitchCore*>(handle);
    if (!c) return;

    std::vector<std::array<float, 4>> bands;
    if (eq != nullptr) {
        const jsize length = env->GetArrayLength(eq);

        if (length % 4 == 0 && length / 4 <= PitchCore::kMaxBands) {
            std::vector<jfloat> values(static_cast<size_t>(length));
            env->GetFloatArrayRegion(eq, 0, length, values.data());
            if (!env->ExceptionCheck()) {
                bands.reserve(static_cast<size_t>(length / 4));
                for (jsize i = 0; i < length; i += 4) {
                    bands.push_back({values[i], values[i + 1], values[i + 2], values[i + 3]});
                }
            }
        }
    }
    c->setVoice(formantSemitones, tonalityHz, gainDb, bands);
}

JNIEXPORT void JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeReset(JNIEnv*, jclass, jlong handle) {
    if (auto* c = reinterpret_cast<PitchCore*>(handle)) c->reset();
}

JNIEXPORT jint JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeFlushFrames(JNIEnv*, jclass, jlong handle) {

    auto* c = reinterpret_cast<PitchCore*>(handle);
    return c ? c->tailFrames() : 0;
}

JNIEXPORT jboolean JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeProcess(
        JNIEnv* env, jclass, jlong handle,
        jobject in, jint inOffset, jobject out, jint outOffset, jint frames) {
    auto* c = reinterpret_cast<PitchCore*>(handle);
    if (!c || !in || !out || frames < 0 || inOffset < 0 || outOffset < 0) return JNI_FALSE;
    // Offsets address interleaved int16 samples: they must be 2-byte aligned.
    if ((inOffset & 1) != 0 || (outOffset & 1) != 0) return JNI_FALSE;
    auto* inBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(in));
    auto* outBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (!inBase || !outBase) return JNI_FALSE;

    const jlong bytes = static_cast<jlong>(frames) * c->channels() * 2;
    if (env->GetDirectBufferCapacity(in) < inOffset + bytes ||
        env->GetDirectBufferCapacity(out) < outOffset + bytes) return JNI_FALSE;
    c->process(reinterpret_cast<const int16_t*>(inBase + inOffset),
               reinterpret_cast<int16_t*>(outBase + outOffset), frames);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_player_media_dsp_PitchShiftNative_nativeFlush(
        JNIEnv* env, jclass, jlong handle, jobject out, jint outOffset, jint frames) {
    auto* c = reinterpret_cast<PitchCore*>(handle);
    if (!c || !out || frames < 0 || outOffset < 0) return JNI_FALSE;
    // Output offset addresses interleaved int16 samples: it must be 2-byte aligned.
    if ((outOffset & 1) != 0) return JNI_FALSE;
    auto* outBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (!outBase) return JNI_FALSE;
    const jlong bytes = static_cast<jlong>(frames) * c->channels() * 2;
    if (env->GetDirectBufferCapacity(out) < outOffset + bytes) return JNI_FALSE;
    c->flush(reinterpret_cast<int16_t*>(outBase + outOffset), frames);
    return JNI_TRUE;
}

}
