// Scales decoded video frames to RGBA pictures: thumbnails and snapshots. Part of the video
// library; the demuxer and the thumbnail orchestration are elsewhere (the Kotlin thumbnail
// module feeds packets from the demuxer to the video decoder and hands the frame it wants here).
#pragma once

#include <cstdint>

extern "C" {
#include <libavutil/frame.h>
#include <libswscale/swscale.h>
}

#include "common/rgba_image.h"

namespace ffmedia3 {

class FrameScaler {
public:
    FrameScaler() = default;
    ~FrameScaler();
    FrameScaler(const FrameScaler&) = delete;
    FrameScaler& operator=(const FrameScaler&) = delete;

    // Scales `frame` down to fit within `maxWidth` x `maxHeight` pixels (the sample aspect ratio
    // is honoured; a frame is never scaled up; the edges come out even) and turns the picture
    // clockwise by `rotationDegrees` (0, 90, 180 or 270; a 90/270 turn swaps the edges) into
    // `out`. Returns false when the frame cannot be scaled (no pixel format, a missing plane, or
    // edges that would shrink below 2 pixels).
    //
    // Colour: the frame's matrix and range decide the conversion, the transfer does not — an
    // HDR frame (PQ, HLG) comes out as an SDR picture of its code values, *not* tone-mapped:
    // the result is a thumbnail, not a display pipeline (the playback path maps HDR to SDR in
    // the GL renderer's shader, see gl_renderer.cc). A thumbnail of HDR content therefore
    // looks washed out next to the played video; a real tone map needs the display's own
    // colour pipeline and is out of scope here.
    bool scale(const AVFrame* frame, int maxWidth, int maxHeight, int rotationDegrees, RgbaImage* out);

private:
    SwsContext* sws_ = nullptr;  // reused while the source and output formats stay the same
};

}  // namespace ffmedia3
