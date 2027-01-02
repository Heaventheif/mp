// Host test for GlRenderer: renders synthetic YUV frames offscreen through the real shader
// code and compares every pixel with a double-precision CPU model of the same colour pipeline.
//
// Run with Mesa's software renderer when no GPU is available:
//   EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1 ffmedia3_gl_host_test
// Set FFMEDIA3_GL_FORCE_INTEGER_TEXTURES to exercise the unfilterable integer-texture fallback
// for high bit depth frames instead of GL_EXT_texture_norm16.
#include "video/gl_renderer.h"
#include "extractor/demuxer.h"
#include "extractor/stream_mime.h"
#include "video/video_mime.h"
#include "video/video_decoder.h"

extern "C" {
#include <libavutil/pixdesc.h>
}

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sanitizer/lsan_interface.h>
#include <vector>

namespace {

int gFailures = 0;
bool gIntegerTextures = false;

struct Colour {
    int transfer = 0;  // 0 gamma, 1 PQ, 2 HLG
    bool bt2020 = false;
    bool fullRange = false;
    int matrix = 709;  // 601 or 709 or 2020 luma coefficients
};

struct TestImage {
    AVFrame* frame = nullptr;
    int visibleWidth = 0;
    int visibleHeight = 0;
    int bits = 8;            // significant bits per sample
    int containerBits = 8;   // bits of the stored sample (P010 keeps 10 bits in 16-bit words)
    bool interleaved = false;
    std::vector<uint16_t> samples;  // per sample values, (x, y, plane)
    int sampleStride = 0;           // samples per row
};

// Deterministic test pattern with the full range of code values at every bit depth.
uint16_t patternValue(int x, int y, int plane, int bits) {
    const int max = (1 << bits) - 1;
    if (getenv("FFMEDIA3_GL_CONST")) {
        // Flat colour: isolates sampling problems from colour conversion.
        const int values[3] = {16 + (219 * 126 / 255), 128, 128};
        return static_cast<uint16_t>(values[plane] << (bits - 8));
    }
    const int black = 16 << (bits - 8);
    const int white = 235 << (bits - 8);
    const int neutral = 128 << (bits - 8);
    switch (plane) {
        case 0:
            return static_cast<uint16_t>(black + (white - black) * ((x * 37 + y * 61 + (x * y) % 7) % 64) / 63);
        case 1:
            return static_cast<uint16_t>(neutral + ((x * 5 + y * 3) % 2 == 0 ? 1 : -1) * ((x + 2 * y) % 48 + 8) *
                                                               (1 << (bits - 8)));
        default:
            return static_cast<uint16_t>(neutral + ((x + y) % 2 == 0 ? 1 : -1) * ((3 * x + y) % 48 + 8) *
                                                               (1 << (bits - 8)));
    }
}

// Allocates a frame of `format` with `codedWidth` x `codedHeight` samples, an extra stride and
// a visible area of `visibleWidth` x `visibleHeight` at (cropLeft, cropTop).
TestImage makeImage(AVPixelFormat format, int bits, int codedWidth, int codedHeight, int visibleWidth,
                    int visibleHeight, int cropLeft, int cropTop, int extraStrideBytes) {
    TestImage image;
    image.frame = av_frame_alloc();
    image.frame->format = format;
    image.frame->width = visibleWidth;
    image.frame->height = visibleHeight;
    image.frame->crop_left = cropLeft;
    image.frame->crop_top = cropTop;
    image.frame->crop_right = codedWidth - visibleWidth - cropLeft;
    image.frame->crop_bottom = codedHeight - visibleHeight - cropTop;
    image.bits = bits;
    image.containerBits = format == AV_PIX_FMT_P010LE ? 16 : bits;
    image.interleaved = format == AV_PIX_FMT_NV12 || format == AV_PIX_FMT_P010LE || format == AV_PIX_FMT_P016LE;
    const int shift = image.containerBits - bits;
    const int bytes = image.containerBits > 8 ? 2 : 1;
    const bool fullWidthChroma = format == AV_PIX_FMT_YUV422P10LE || format == AV_PIX_FMT_YUV422P;
    const int chromaWidth = fullWidthChroma ? codedWidth : (codedWidth + 1) / 2;
    const int chromaHeight = fullWidthChroma ? codedHeight : (codedHeight + 1) / 2;
    const int lumaStride = codedWidth * bytes + extraStrideBytes;
    const int chromaStride = (image.interleaved ? chromaWidth * 2 : chromaWidth) * bytes + extraStrideBytes;
    // Like FFmpeg's frame allocator, every plane gets padding: swscale reads a few samples
    // past the last column of the rows it converts.
    const size_t planePadding = 64;
    const size_t lumaSize = static_cast<size_t>(lumaStride) * codedHeight;
    const size_t chromaSize = static_cast<size_t>(chromaStride) * chromaHeight;
    uint8_t* data = static_cast<uint8_t*>(av_mallocz(lumaSize + planePadding));
    uint8_t* chroma = static_cast<uint8_t*>(av_mallocz(chromaSize + planePadding));
    uint8_t* chroma2 = image.interleaved ? nullptr : static_cast<uint8_t*>(av_mallocz(chromaSize + planePadding));
    image.frame->data[0] = data;
    image.frame->linesize[0] = lumaStride;
    image.frame->data[1] = chroma;
    image.frame->linesize[1] = chromaStride;
    if (!image.interleaved) {
        image.frame->data[2] = chroma2;
        image.frame->linesize[2] = chromaStride;
    }
    for (int y = 0; y < codedHeight; y++) {
        for (int x = 0; x < codedWidth; x++) {
            uint16_t value = static_cast<uint16_t>(patternValue(x, y, 0, bits) << shift);
            if (bytes == 2) {
                reinterpret_cast<uint16_t*>(data + y * lumaStride)[x] = value;
            } else {
                data[y * lumaStride + x] = static_cast<uint8_t>(value);
            }
        }
    }
    for (int y = 0; y < chromaHeight; y++) {
        for (int x = 0; x < chromaWidth; x++) {
            uint16_t u = static_cast<uint16_t>(patternValue(x, y, 1, bits) << shift);
            uint16_t v = static_cast<uint16_t>(patternValue(x, y, 2, bits) << shift);
            uint8_t* row = chroma + y * chromaStride;
            if (image.interleaved) {
                if (bytes == 2) {
                    reinterpret_cast<uint16_t*>(row)[2 * x] = u;
                    reinterpret_cast<uint16_t*>(row)[2 * x + 1] = v;
                } else {
                    row[2 * x] = static_cast<uint8_t>(u);
                    row[2 * x + 1] = static_cast<uint8_t>(v);
                }
            } else {
                uint8_t* vRow = chroma2 + y * chromaStride;
                if (bytes == 2) {
                    reinterpret_cast<uint16_t*>(row)[x] = u;
                    reinterpret_cast<uint16_t*>(vRow)[x] = v;
                } else {
                    row[x] = static_cast<uint8_t>(u);
                    vRow[x] = static_cast<uint8_t>(v);
                }
            }
        }
    }
    return image;
}

double sample(const TestImage& image, int x, int y, int plane) {
    const int bytes = image.containerBits > 8 ? 2 : 1;
    const uint8_t* base = image.frame->data[plane == 0 ? 0 : (plane == 1 || image.interleaved ? 1 : 2)];
    const int stride = image.frame->linesize[plane == 0 ? 0 : (plane == 1 || image.interleaved ? 1 : 2)];
    if (plane == 0) {
        return bytes == 2 ? reinterpret_cast<const uint16_t*>(base + y * stride)[x] : base[y * stride + x];
    }
    const uint8_t* row = base + y * stride;
    if (image.interleaved) {
        return bytes == 2 ? reinterpret_cast<const uint16_t*>(row)[2 * x + (plane - 1)]
                          : row[2 * x + (plane - 1)];
    }
    return bytes == 2 ? reinterpret_cast<const uint16_t*>(row)[x] : row[x];
}

// Bilinear sample at a texture coordinate (in texels, -0.5 based) with the given filter.
double sampleFiltered(const TestImage& image, double tx, double ty, int plane, bool nearest) {
    if (nearest) return sample(image, static_cast<int>(std::floor(tx + 0.5)), static_cast<int>(std::floor(ty + 0.5)), plane);
    // Texel i is centred at coordinate i: the left neighbour is floor(t) and the weight of the
    // right neighbour is the fractional part.
    int x0 = static_cast<int>(std::floor(tx));
    int y0 = static_cast<int>(std::floor(ty));
    double fx = tx - x0;
    double fy = ty - y0;
    const int codedWidth = image.frame->width + image.frame->crop_left + image.frame->crop_right;
    const int codedHeight = image.frame->height + image.frame->crop_top + image.frame->crop_bottom;
    auto at = [&](int x, int y) {
        x = std::min(std::max(x, 0), codedWidth / (plane == 0 ? 1 : 2) - 1);
        y = std::min(std::max(y, 0), codedHeight / (plane == 0 ? 1 : 2) - 1);
        return sample(image, x, y, plane);
    };
    return (1 - fx) * (1 - fy) * at(x0, y0) + fx * (1 - fy) * at(x0 + 1, y0) + (1 - fx) * fy * at(x0, y0 + 1) +
           fx * fy * at(x0 + 1, y0 + 1);
}

void matrixFor(const Colour& colour, int bits, double out[9]) {
    double kr = 0.2126, kb = 0.0722;
    if (colour.matrix == 601) {
        kr = 0.299;
        kb = 0.114;
    } else if (colour.matrix == 2020) {
        kr = 0.2627;
        kb = 0.0593;
    }
    const double max = static_cast<double>((1 << bits) - 1);
    const double shift = static_cast<double>(1 << (bits - 8));
    const double yScale = colour.fullRange ? 1.0 : max / (219.0 * shift);
    const double cScale = colour.fullRange ? 1.0 : max / (224.0 * shift);
    const double rCr = 2.0 * (1.0 - kr);
    const double bCb = 2.0 * (1.0 - kb);
    const double gCr = rCr * kr / (1.0 - kr - kb);
    const double gCb = bCb * kb / (1.0 - kr - kb);
    out[0] = yScale; out[1] = 0; out[2] = rCr * cScale;
    out[3] = yScale; out[4] = -gCb * cScale; out[5] = -gCr * cScale;
    out[6] = yScale; out[7] = bCb * cScale; out[8] = 0;
}

std::vector<double> pqToLinear(const std::vector<double>& e) {
    const double m1 = 0.1593017578125, m2 = 78.84375, c1 = 0.8359375, c2 = 18.8515625, c3 = 18.6875;
    std::vector<double> out(3);
    for (int i = 0; i < 3; i++) {
        double p = std::pow(std::clamp(e[i], 0.0, 1.0), 1.0 / m2);
        out[i] = std::pow(std::max(p - c1, 0.0) / std::max(c2 - c3 * p, 1e-6), 1.0 / m1);
    }
    return out;
}

std::vector<double> hlgToLinear(const std::vector<double>& e) {
    const double a = 0.17883277, b = 0.28466892, c = 0.55991073;
    std::vector<double> out(3);
    for (int i = 0; i < 3; i++) {
        double v = std::clamp(e[i], 0.0, 1.0);
        out[i] = v <= 0.5 ? v * v / 3.0 : (std::exp((v - c) / a) + b) / 12.0;
    }
    return out;
}

void gamutMap(std::vector<double>& rgb) {
    // Row-major: R709 = 1.6605 R - 0.5876 G - 0.0728 B, etc. (the shader lists the same matrix
    // column by column).
    const double m[9] = {1.6605, -0.5876, -0.0728, -0.1246, 1.1329, -0.0083, -0.0182, -0.1006, 1.1187};
    double in[3] = {rgb[0], rgb[1], rgb[2]};
    for (int r = 0; r < 3; r++) rgb[r] = m[3 * r] * in[0] + m[3 * r + 1] * in[1] + m[3 * r + 2] * in[2];
}

// Mirror of the fragment shader's toDisplay().
std::vector<double> toDisplay(const std::vector<double>& rgb, const Colour& colour) {
    std::vector<double> out(3);
    if (colour.transfer == 1) {
        std::vector<double> lin = pqToLinear(rgb);
        for (double& v : lin) v *= 10000.0;
        if (colour.bt2020) gamutMap(lin);
        for (double& v : lin) v /= 203.0;  // diffuse white = 203 cd/m2
        double luma = 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2];
        double mapped = luma <= 0.9 ? luma : 0.9 + 0.1 * (1.0 - std::exp(-(luma - 0.9) / 0.1));
        for (int i = 0; i < 3; i++) out[i] = std::pow(std::clamp(lin[i] * mapped / std::max(luma, 1e-4), 0.0, 1.0), 1.0 / 2.2);
    } else if (colour.transfer == 2) {
        std::vector<double> lin = hlgToLinear(rgb);
        double y = 0.2627 * lin[0] + 0.6770 * lin[1] + 0.0593 * lin[2];
        std::vector<double> display(3);
        for (int i = 0; i < 3; i++) display[i] = lin[i] * std::pow(std::max(y / 0.265, 0.0), 0.2) / 0.265;
        if (colour.bt2020) gamutMap(display);
        for (int i = 0; i < 3; i++) out[i] = std::pow(std::clamp(display[i], 0.0, 1.0), 1.0 / 2.4);
    } else {
        std::vector<double> v = rgb;
        if (colour.bt2020) gamutMap(v);
        for (int i = 0; i < 3; i++) out[i] = std::clamp(v[i], 0.0, 1.0);
    }
    return out;
}

// Expected RGBA for output pixel (px, py) of a rendering with the given rotation.
void referencePixel(const TestImage& image, const Colour& colour, int px, int py, int outWidth, int outHeight,
                    int rotation, uint8_t out[4]) {
    const double vx = (px + 0.5) / outWidth;
    const double vy = (py + 0.5) / outHeight;
    double u, v;
    switch (rotation) {
        case 90: u = vy; v = 1.0 - vx; break;
        case 180: u = 1.0 - vx; v = 1.0 - vy; break;
        case 270: u = 1.0 - vy; v = vx; break;
        default: u = vx; v = vy; break;
    }
    // Luma: exact texel centres for a 1:1 mapping.
    const double lx = image.frame->crop_left + u * image.frame->width - 0.5;
    const double ly = image.frame->crop_top + v * image.frame->height - 0.5;
    const bool nearest = gIntegerTextures && image.bits > 8;
    double y = sampleFiltered(image, lx, ly, 0, nearest);
    // Chroma: half resolution, bilinearly (or nearest) resampled like the GPU does.
    const double cx = image.frame->crop_left / 2 + u * image.frame->width / 2 - 0.5;
    const double cy = image.frame->crop_top / 2 + v * image.frame->height / 2 - 0.5;
    double cb = sampleFiltered(image, cx, cy, 1, nearest);
    double cr = sampleFiltered(image, cx, cy, 2, nearest);
    const double scale = 1.0 / ((1 << image.containerBits) - 1);
    if (getenv("FFMEDIA3_GL_DUMP") && px < 3 && py < 2)
        printf("    ref (%d,%d): texel (%.2f,%.2f) Y=%.1f U=%.1f V=%.1f\n", px, py, lx, ly, y, cb, cr);
    y *= scale;
    cb *= scale;
    cr *= scale;
    // Video-range code values in the frame's container depth, as the shader uses them.
    const double max = static_cast<double>((1 << image.containerBits) - 1);
    const double shift = static_cast<double>(1 << (image.containerBits - 8));
    const double offset = colour.fullRange ? 0.0 : 16.0 * shift / max;
    const double neutral = 128.0 * shift / max;
    double matrix[9];
    matrixFor(colour, image.containerBits, matrix);
    std::vector<double> rgb(3);
    const double yu[3] = {y - offset, cb - neutral, cr - neutral};
    for (int r = 0; r < 3; r++) rgb[r] = matrix[3 * r] * yu[0] + matrix[3 * r + 1] * yu[1] + matrix[3 * r + 2] * yu[2];
    std::vector<double> display = toDisplay(rgb, colour);
    for (int i = 0; i < 3; i++) out[i] = static_cast<uint8_t>(std::lround(std::clamp(display[i], 0.0, 1.0) * 255.0));
    out[3] = 255;
}

void applyColour(AVFrame* frame, const Colour& colour) {
    frame->color_range = colour.fullRange ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG;
    frame->color_trc = colour.transfer == 1 ? AVCOL_TRC_SMPTE2084
                       : colour.transfer == 2 ? AVCOL_TRC_ARIB_STD_B67 : AVCOL_TRC_BT709;
    if (colour.bt2020) {
        frame->color_primaries = AVCOL_PRI_BT2020;
        frame->colorspace = AVCOL_SPC_BT2020_NCL;
    } else if (colour.matrix == 601) {
        frame->color_primaries = AVCOL_PRI_BT470BG;
        frame->colorspace = AVCOL_SPC_BT470BG;
    } else {
        frame->color_primaries = AVCOL_PRI_BT709;
        frame->colorspace = AVCOL_SPC_BT709;
    }
}

bool runCase(const char* name, AVPixelFormat format, int bits, const Colour& colour, int rotation = 0, int crop = 0,
             int extraStride = 0, int tolerance = 3) {
    const int visible = 32;
    const int coded = visible + 2 * crop;
    TestImage image = makeImage(format, bits, coded, coded, visible, visible, crop, crop, extraStride);
    if (image.frame == nullptr) return false;
    applyColour(image.frame, colour);
    // The output is square, so the rotation does not change its size.
    const int outWidth = visible;
    const int outHeight = visible;
    std::vector<uint8_t> rendered(static_cast<size_t>(outWidth) * outHeight * 4, 0xEE);
    ffmedia3::GlRenderer renderer;
    bool ok = renderer.renderOffscreen(image.frame, outWidth, outHeight, rotation, rendered.data());
    int maxDiff = 0;
    long long sumDiff = 0;
    int badPixels = 0;
    int worstX = -1, worstY = -1;
    if (ok) {
        // glReadPixels starts at the bottom-left of the framebuffer: readback row 0 is the
        // bottom row of the picture, the row a window surface shows at the bottom of the screen.
        for (int py = 0; py < outHeight; py++) {
            const int displayRow = outHeight - 1 - py;
            for (int px = 0; px < outWidth; px++) {
                uint8_t expected[4];
                referencePixel(image, colour, px, displayRow, outWidth, outHeight, rotation, expected);
                const uint8_t* actual = &rendered[(static_cast<size_t>(py) * outWidth + px) * 4];
                int diff = 0;
                for (int c = 0; c < 3; c++) diff = std::max(diff, std::abs(static_cast<int>(actual[c]) - expected[c]));
                if (diff > maxDiff) {
                    maxDiff = diff;
                    worstX = px;
                    worstY = py;
                }
                if (diff > tolerance) badPixels++;
                sumDiff += diff;
            }
        }
    }
    if (getenv("FFMEDIA3_GL_DUMP")) {
        for (int py = 0; py < 2; py++) for (int px = 0; px < 3; px++) {
            uint8_t expected[4];
            referencePixel(image, colour, px, outHeight - 1 - py, outWidth, outHeight, rotation, expected);
            const uint8_t* actual = &rendered[(static_cast<size_t>(py) * outWidth + px) * 4];
            printf("  (%d,%d) rendered %3d %3d %3d expected %3d %3d %3d\n", px, py, actual[0], actual[1], actual[2], expected[0], expected[1], expected[2]);
        }
    }
    if (getenv("FFMEDIA3_GL_LEAK_CHECK") != nullptr && __lsan_do_recoverable_leak_check() != 0) {
        printf("LEAK in case %s\n", name);
    }
    printf("%-28s %s maxDiff=%d meanDiff=%.3f badPixels=%d/%d (worst at %d,%d)\n", name, ok ? "ok" : "RENDER FAILED",
           maxDiff, ok ? static_cast<double>(sumDiff) / (outWidth * outHeight) : 0.0, badPixels, outWidth * outHeight,
           worstX, worstY);
    av_freep(&image.frame->data[0]);
    av_freep(&image.frame->data[1]);
    av_freep(&image.frame->data[2]);
    av_frame_free(&image.frame);
    if (!ok || badPixels > 0) gFailures++;
    return ok && badPixels == 0;
}

}  // namespace

namespace {

// Reads a file like the player does (FFmpeg demuxer and decoder) and renders one frame.
int renderFile(const char* path, int frameIndex, const char* outPath) {
    class FileReader : public ffmedia3::ByteReader {
    public:
        explicit FileReader(const std::string& p) { file_ = fopen(p.c_str(), "rb"); }
        ~FileReader() override {
            if (file_) fclose(file_);
        }
        int read(uint8_t* buffer, int size) override {
            size_t n = fread(buffer, 1, static_cast<size_t>(size), file_);
            if (n == 0) return feof(file_) ? AVERROR_EOF : AVERROR(EIO);
            return static_cast<int>(n);
        }
        int64_t seek(int64_t position) override {
            if (fseeko(file_, static_cast<off_t>(position), SEEK_SET) != 0) return AVERROR(EIO);
            return position;
        }
        int64_t size() override {
            off_t current = ftello(file_);
            fseeko(file_, 0, SEEK_END);
            off_t end = ftello(file_);
            fseeko(file_, current, SEEK_SET);
            return end;
        }

    private:
        FILE* file_ = nullptr;
    };

    FileReader reader(path);
    ffmedia3::Demuxer demuxer(&reader);
    if (demuxer.open() < 0) {
        printf("cannot open %s\n", path);
        return 1;
    }
    int trackIndex = -1;
    for (int i = 0; i < demuxer.trackCount(); i++) {
        if (demuxer.track(i).type == ffmedia3::TrackInfo::kVideo) trackIndex = i;
    }
    if (trackIndex < 0) return 1;
    const ffmedia3::TrackInfo& track = demuxer.track(trackIndex);
    ffmedia3::VideoDecoder decoder(ffmedia3::videoDecoderForMimeType(track.mimeType),
                                   track.extradata.empty() ? nullptr : track.extradata.data(),
                                   static_cast<int>(track.extradata.size()), track.width, track.height);
    const AVPacket* packet = nullptr;
    int frames = 0;
    int64_t handle = 0;
    while (handle == 0 && demuxer.readPacket(&packet) == 0) {
        if (packet->stream_index != trackIndex) continue;
        decoder.sendPacket(packet->data, packet->size, packet->pts, false);
        while (handle == 0) {
            int64_t candidate = decoder.receiveFrame();
            if (candidate <= 0) break;
            if (frames++ == frameIndex) handle = candidate; else decoder.releaseFrame(candidate);
        }
    }
    if (handle == 0) {
        printf("frame %d not reached (%d frames)\n", frameIndex, frames);
        return 1;
    }
    const AVFrame* frame = ffmedia3::VideoDecoder::frameOf(handle);
    printf("decoded frame %dx%d %s trc=%d space=%d primaries=%d\n", frame->width, frame->height,
           av_get_pix_fmt_name(static_cast<AVPixelFormat>(frame->format)), frame->color_trc, frame->colorspace,
           frame->color_primaries);
    std::vector<uint8_t> rgba(static_cast<size_t>(frame->width) * frame->height * 4);
    ffmedia3::GlRenderer renderer;
    if (!renderer.renderOffscreen(frame, frame->width, frame->height, 0, rgba.data())) {
        printf("render failed\n");
        return 1;
    }
    FILE* out = fopen(outPath, "wb");
    if (out == nullptr) return 1;
    fprintf(out, "P6\n%d %d\n255\n", frame->width, frame->height);
    for (size_t i = 0; i < rgba.size(); i += 4) fwrite(&rgba[i], 1, 3, out);
    fclose(out);
    decoder.releaseFrame(handle);
    printf("rendered %s -> %s\n", path, outPath);
    return 0;
}

}  // namespace

// Renders a flat full-range 10-bit image (neutral chroma) and returns the displayed R value.
// The expected values below are taken from the ST 2084 / HLG definitions (ITU-R BT.2100), not
// from the reference model, so that a mistake shared by the shader and the model is still caught:
//   PQ   code 256 = 5.2 cd/m2, 384 = 24.7, 512 = 92.7, 603 = 221, 768 = 990 (clipped)
//   HLG  signal 0.25/0.375/0.5 through the reference OOTF, 0.75 = reference white
bool checkToneMappingAnchors() {
    struct Anchor { int transfer; int bt2020; int code; int expected; };
    const Anchor anchors[] = {
        {0, 0, 512, 128},  // SDR pass-through
        {0, 1, 512, 128},  // SDR BT.2020: the gamut matrix must keep white white
        {1, 0, 512, 179},  // PQ without gamut mapping
        {1, 1, 256, 48},   {1, 1, 384, 98},   {1, 1, 512, 179},  {1, 1, 603, 253},  {1, 1, 768, 255},
        {2, 0, 512, 143},  // HLG without gamut mapping
        {2, 1, 256, 72},   {2, 1, 384, 107},  {2, 1, 512, 143},  {2, 1, 768, 255},
    };
    bool ok = true;
    for (const Anchor& anchor : anchors) {
        TestImage image = makeImage(AV_PIX_FMT_YUV420P10LE, 10, 16, 16, 16, 16, 0, 0, 0);
        for (int y = 0; y < 16; y++) {
            uint16_t* row = reinterpret_cast<uint16_t*>(image.frame->data[0] + y * image.frame->linesize[0]);
            for (int x = 0; x < 16; x++) row[x] = static_cast<uint16_t>(anchor.code);
        }
        for (int plane = 1; plane <= 2; plane++) {
            uint8_t* data = image.frame->data[plane];
            if (data == nullptr) continue;
            for (int y = 0; y < 8; y++) {
                uint16_t* row = reinterpret_cast<uint16_t*>(data + y * image.frame->linesize[plane]);
                for (int x = 0; x < 8; x++) row[x] = 512;
            }
        }
        Colour colour;
        colour.transfer = anchor.transfer;
        colour.bt2020 = anchor.bt2020 != 0;
        colour.fullRange = true;
        applyColour(image.frame, colour);
        std::vector<uint8_t> rendered(16 * 16 * 4, 0xEE);
        ffmedia3::GlRenderer renderer;
        if (!renderer.renderOffscreen(image.frame, 16, 16, 0, rendered.data())) ok = false;
        const uint8_t* px = &rendered[(8 * 16 + 8) * 4];
        int diff = std::max(std::abs(static_cast<int>(px[0]) - anchor.expected),
                            std::max(std::abs(static_cast<int>(px[1]) - anchor.expected),
                                     std::abs(static_cast<int>(px[2]) - anchor.expected)));
        printf("anchor transfer=%d bt2020=%d code=%d -> (%d, %d, %d) expected %d: %s\n", anchor.transfer,
               anchor.bt2020, anchor.code, px[0],
               px[1], px[2], anchor.expected, diff <= 3 ? "ok" : "FAIL");
        if (diff > 3) ok = false;
        av_freep(&image.frame->data[0]);
        av_freep(&image.frame->data[1]);
        av_freep(&image.frame->data[2]);
        av_frame_free(&image.frame);
    }
    return ok;
}

int main(int argc, char** argv) {
    if (argc >= 5 && strcmp(argv[1], "--render") == 0) return renderFile(argv[2], atoi(argv[3]), argv[4]);
    if (!checkToneMappingAnchors()) gFailures++;
    gIntegerTextures = getenv("FFMEDIA3_GL_FORCE_INTEGER_TEXTURES") != nullptr;
    printf("integer textures for high bit depth: %s\n", gIntegerTextures ? "yes" : "no");

    Colour sdr709;
    Colour sdr601;
    sdr601.matrix = 601;
    Colour fullRange709;
    fullRange709.fullRange = true;
    Colour fullRange601;
    fullRange601.fullRange = true;
    fullRange601.matrix = 601;
    Colour pq;
    pq.transfer = 1;
    pq.bt2020 = true;
    pq.matrix = 2020;
    Colour hlg;
    hlg.transfer = 2;
    hlg.bt2020 = true;
    hlg.matrix = 2020;
    Colour sdr2020;
    sdr2020.bt2020 = true;
    sdr2020.matrix = 2020;

    runCase("yuv420p bt709", AV_PIX_FMT_YUV420P, 8, sdr709);
    runCase("yuv420p bt601 full range", AV_PIX_FMT_YUV420P, 8, fullRange601);
    runCase("nv12 bt709", AV_PIX_FMT_NV12, 8, sdr709);
    runCase("yuv420p10 bt709", AV_PIX_FMT_YUV420P10LE, 10, sdr709);
    runCase("yuv420p10 bt709 stride", AV_PIX_FMT_YUV420P10LE, 10, sdr709, 0, 0, 6);
    runCase("yuv420p10 pq bt2020", AV_PIX_FMT_YUV420P10LE, 10, pq);
    runCase("yuv420p10 hlg bt2020", AV_PIX_FMT_YUV420P10LE, 10, hlg);
    runCase("yuv420p12 pq bt2020", AV_PIX_FMT_YUV420P12LE, 12, pq);
    runCase("yuv420p16 sdr bt2020", AV_PIX_FMT_YUV420P16LE, 16, sdr2020);
    runCase("p010 pq bt2020", AV_PIX_FMT_P010LE, 10, pq);
    runCase("yuv420p10 pq cropped", AV_PIX_FMT_YUV420P10LE, 10, pq, 0, 4);
    runCase("yuv420p10 rot90", AV_PIX_FMT_YUV420P10LE, 10, sdr709, 90);
    runCase("yuv420p10 rot180", AV_PIX_FMT_YUV420P10LE, 10, sdr709, 180);
    runCase("yuv420p10 rot270", AV_PIX_FMT_YUV420P10LE, 10, sdr709, 270);
    // 8-bit chroma under PQ: the PQ curve amplifies the 8-bit sampling error of the chroma
    // texture (about one level) to a few dozen output levels, so only a loose bound holds.
    // Deep sources never take this route (the conversion fallback keeps their bit depth).
    runCase("nv12 pq", AV_PIX_FMT_NV12, 8, pq, 0, 0, 0, 80);
    runCase("yuv420p10 bt601 full", AV_PIX_FMT_YUV420P10LE, 10, fullRange601);

    // Formats without a direct path go through swscale; check that they still render something.
    TestImage yuv422 = makeImage(AV_PIX_FMT_YUV422P10LE, 10, 32, 32, 32, 32, 0, 0, 0);
    applyColour(yuv422.frame, sdr709);
    std::vector<uint8_t> rendered(32 * 32 * 4, 0);
    ffmedia3::GlRenderer renderer;
    bool ok = renderer.renderOffscreen(yuv422.frame, 32, 32, 0, rendered.data());
    long long sum = 0;
    for (size_t i = 0; i < rendered.size(); i += 4) sum += rendered[i] + rendered[i + 1] + rendered[i + 2];
    printf("%-28s %s meanChannel=%.1f\n", "yuv422p10 (swscale path)", ok ? "ok" : "RENDER FAILED",
           static_cast<double>(sum) / (32 * 32 * 3));
    if (!ok || sum == 0) gFailures++;
    av_freep(&yuv422.frame->data[0]);
    av_freep(&yuv422.frame->data[1]);
    av_freep(&yuv422.frame->data[2]);
    av_frame_free(&yuv422.frame);

    printf(gFailures == 0 ? "ALL PASSED\n" : "%d FAILED\n", gFailures);
    return gFailures == 0 ? 0 : 1;
}
