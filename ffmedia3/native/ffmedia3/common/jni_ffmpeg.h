// JNI helpers that need FFmpeg: listings of the components a library was built with, and the
// description of that build. Compiled into each library that links FFmpeg; everything here is
// inline. Which FFmpeg libraries a feature needs decides what its build contains: the demuxer
// links libavformat, the audio and video decoders libavcodec, and only libavutil is in all of
// them.
#pragma once

#include <jni.h>

#include <string>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
}

#include "common/jni_support.h"

namespace ffmedia3::jni {

// Names of the decoders of `type` (audio, video or subtitle) compiled into this library.
inline jobjectArray listDecoders(JNIEnv* env, AVMediaType type) {
    std::vector<std::string> names;
    void* iterator = nullptr;
    const AVCodec* codec = nullptr;
    while ((codec = av_codec_iterate(&iterator)) != nullptr) {
        if (av_codec_is_decoder(codec) && codec->type == type) names.emplace_back(codec->name);
    }
    return stringArray(env, names);
}

// The FFmpeg version this library was built against, e.g. "9.0.3".
inline jstring ffmpegVersion(JNIEnv* env) { return toJavaString(env, av_version_info()); }

// A multi-line description of the FFmpeg build in this library: version, licence and the
// configuration flags (which name every component it was built with).
inline jstring buildInfo(JNIEnv* env, const char* layer) {
    return guarded<jstring>(env, nullptr, layer, [&]() -> jstring {
        std::string info = "FFmpeg ";
        info += av_version_info();
        info += "\nLicense: ";
        info += avutil_license();
        info += "\nConfiguration: ";
        info += avutil_configuration();
        return toJavaString(env, info);
    });
}

}  // namespace ffmedia3::jni
