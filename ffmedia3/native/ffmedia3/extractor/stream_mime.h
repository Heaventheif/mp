// Mapping between FFmpeg codec ids and what Media3 calls a stream: its MIME types, and the PCM
// encoding of raw audio. Part of the demuxer, which names every track of a file with them.
#pragma once

#include <string>

extern "C" {
#include <libavcodec/codec_id.h>
}

namespace ffmedia3 {

// Returns a Media3 MIME type for the audio codec, `audio/x-ffmpeg-<decoder>` when Media3 has no
// equivalent, or an empty string when the codec is unknown.
std::string audioMimeTypeForCodec(AVCodecID id);

// Returns a Media3 MIME type for the video codec, `video/x-ffmpeg-<decoder>` when Media3 has no
// equivalent, or an empty string when the codec is unknown.
std::string videoMimeTypeForCodec(AVCodecID id);

// Returns the MIME type of a subtitle codec: Media3's where it has one (and its parsers, or
// ffmedia3's, can decode the format), or nullptr when the codec is not exposed.
const char* subtitleMimeTypeForCodec(AVCodecID id);

// Returns the MIME type of an image codec (`image/jpeg`, `image/png`, ...), for cover art, or
// nullptr when the codec is not an image format Android decodes.
const char* imageMimeTypeForCodec(AVCodecID id);

// Media3 C.ENCODING_PCM_* constant for a PCM codec, or -1 when it must go through a decoder.
int pcmEncodingForCodec(AVCodecID id);

}  // namespace ffmedia3
