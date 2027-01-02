// OpenGL ES 3 renderer that draws FFmpeg YUV frames onto an Android Surface.
//
// 8-bit planar/semi-planar frames are uploaded as R8/RG8 textures, 9-16-bit frames as 16-bit
// textures (normalised when GL_EXT_texture_norm16 is available, integer otherwise). The
// fragment shader converts YUV to RGB with the colour matrix and range signalled by the frame,
// and maps HDR transfers (PQ, HLG) and wide gamut (BT.2020) to SDR BT.709. Presentation
// timestamps are handed to the compositor through eglPresentationTimeANDROID so that frames
// are displayed in sync with the audio clock.
#pragma once

#include <cstdint>

extern "C" {
#include <libavutil/frame.h>
}

#if defined(__ANDROID__) || defined(FFMEDIA3_GL_HOST)
#define FFMEDIA3_GL_ENABLED 1
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES3/gl3ext.h>
extern "C" {
#include <libswscale/swscale.h>
}
#ifndef GL_R16
#define GL_R16 0x822A  // GL_EXT_texture_norm16
#endif
#ifndef GL_RG16
#define GL_RG16 0x822C
#endif
#endif
#if defined(__ANDROID__)
struct ANativeWindow;
#endif

namespace ffmedia3 {

class GlRenderer {
public:
    GlRenderer() = default;
    ~GlRenderer();

    GlRenderer(const GlRenderer&) = delete;
    GlRenderer& operator=(const GlRenderer&) = delete;

    // Draws `frame` onto `window`. `rotationDegrees` (0/90/180/270) is applied clockwise.
    // Returns false when the frame could not be rendered. Must be called on one thread only.
    bool render(const AVFrame* frame, void* nativeWindow, int64_t presentationTimeNs, int rotationDegrees);

    // Releases the EGL surface, context and GL resources. Must be called on the rendering thread.
    void release();

#if defined(FFMEDIA3_GL_HOST)
    // Host test support: draws `frame` into an offscreen `width` x `height` buffer without
    // presenting it and reads the result back as RGBA8. As with every OpenGL framebuffer, row 0
    // of the readback is the *bottom* row of the picture (the row a window surface shows at the
    // bottom of the screen); row `height - 1` is the top.
    bool renderOffscreen(const AVFrame* frame, int width, int height, int rotationDegrees, uint8_t* rgbaOut);
#endif

private:
    bool ensureContext();
    bool ensureSurface(void* nativeWindow);
    const AVFrame* prepareFrame(const AVFrame* frame);
    // Draws `frame`; false when its pixels could not be uploaded or its size is unusable.
    bool draw(const AVFrame* frame, int rotationDegrees);

#if defined(FFMEDIA3_GL_ENABLED)
    struct Program {
        GLuint id = 0;
        GLint texY = -1;
        GLint texU = -1;
        GLint texV = -1;
        GLint sampleScale = -1;
        GLint matrix = -1;
        GLint offset = -1;
        GLint mode = -1;
        GLint lumaTransform = -1;
        GLint chromaTransform = -1;
        GLint rotation = -1;
        GLint position = -1;
    };

    bool buildProgram(const char* fragmentSource, Program* out);
    bool ensurePrograms();
    bool uploadTextures(const AVFrame* frame);

    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    EGLConfig config_ = nullptr;
#if defined(__ANDROID__)
    ANativeWindow* window_ = nullptr;
#else
    int pbufferWidth_ = 0;
    int pbufferHeight_ = 0;
#endif
    Program program8_;    // 8-bit frames
    Program program16_;   // 9-16 bit frames
    bool programsReady_ = false;
    bool norm16_ = false;  // GL_EXT_texture_norm16: filterable normalised 16-bit textures
    GLuint textures_[3] = {0, 0, 0};
    int textureWidths_[3] = {0, 0, 0};
    int textureHeights_[3] = {0, 0, 0};
    int textureLayout_ = -1;  // AVPixelFormat the texture parameters were set up for
    GLuint buffer_ = 0;
    bool contextFailed_ = false;
    // Converted frame when the decoder outputs a layout we cannot sample directly.
    AVFrame* converted_ = nullptr;
    SwsContext* sws_ = nullptr;
    uint8_t* convertedData_[4] = {nullptr, nullptr, nullptr, nullptr};
    int convertedLinesize_[4] = {0, 0, 0, 0};
    int convertedWidth_ = 0;
    int convertedHeight_ = 0;
    size_t convertedSize_ = 0;
#endif
};

}  // namespace ffmedia3
