// Mapping between Media3's audio MIME types and the FFmpeg audio decoders that decode them.
#pragma once

#include <string>

namespace ffmedia3 {

// Name of the FFmpeg audio decoder that handles the MIME type, or an empty string.
std::string audioDecoderForMimeType(const std::string& mimeType);

}  // namespace ffmedia3
