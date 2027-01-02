// Mapping between Media3's video MIME types and the FFmpeg video decoders that decode them.
#pragma once

#include <string>

namespace ffmedia3 {

// Name of the FFmpeg video decoder that handles the MIME type, or an empty string.
std::string videoDecoderForMimeType(const std::string& mimeType);

// Name of the FFmpeg video decoder to open for the MIME type: the built-in one, except for AV1,
// which goes through libdav1d when the native build includes it (build-native.sh --with-dav1d).
// FFmpeg's own AV1 decoder is incomplete and fails on many libaom streams, so libdav1d is
// preferred and the built-in decoder stays as the fallback. Empty when the MIME type is not
// handled.
std::string preferredVideoDecoder(const std::string& mimeType);

}  // namespace ffmedia3
