#pragma once

#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <android/native_window.h>

#include <cstdint>
#include <thread>

namespace nextffmpeg {

// Draws RGBA frames into an ANativeWindow through an EGL window surface.
//
// A Surface accepts one producer API at a time. The CPU path
// (ANativeWindow_lock) connects as the CPU producer and stays connected until
// the Surface is destroyed, so MediaCodec cannot connect to the same Surface
// afterwards. An EGL surface is disconnected by eglDestroySurface, which only
// uses public EGL API. Releasing this renderer therefore frees the window for
// MediaCodec when the decoder is switched at runtime.
//
// All methods must be called from one thread, or serialized by the caller.
class EglSurfaceRenderer {
public:
    EglSurfaceRenderer() = default;
    ~EglSurfaceRenderer();

    EglSurfaceRenderer(const EglSurfaceRenderer&) = delete;
    EglSurfaceRenderer& operator=(const EglSurfaceRenderer&) = delete;

    // Draws an RGBA8888 image of width x height tightly packed pixels into
    // window, rotated clockwise by 0, 90, 180 or 270 degrees. Returns false
    // when EGL or OpenGL ES is unavailable, when the image exceeds what the
    // GPU can texture, or when a GL call fails; the caller can then draw the
    // frame with the CPU path instead.
    bool Render(ANativeWindow* window, const uint8_t* rgba, int width, int height, int rotation);

    // Destroys the EGL surface and context. The window is free for another
    // producer afterwards. Safe to call more than once.
    void Release();

private:
    bool CreateSurface(ANativeWindow* window);
    bool CreateProgram();
    // allowContextRetry is false on the retry made after an EGL_CONTEXT_LOST,
    // so a context that is lost again ends the attempt instead of looping.
    bool RenderInternal(
        ANativeWindow* window,
        const uint8_t* rgba,
        int width,
        int height,
        int rotation,
        bool allowContextRetry);

    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLConfig config_ = nullptr;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    // Own reference to the window the EGL surface was created for.
    ANativeWindow* window_ = nullptr;
    GLuint program_ = 0;
    GLuint texture_ = 0;
    GLint positionHandle_ = -1;
    GLint texCoordHandle_ = -1;
    GLint textureHandle_ = -1;
    int textureWidth_ = 0;
    int textureHeight_ = 0;
    // Limits of the GPU, queried once per context.
    int maxTextureSize_ = 0;
    bool npotTextures_ = false;
    // Set when a GL failure was seen for this window. Later frames use the
    // CPU path instead of retrying a broken context for every frame.
    bool failed_ = false;
    std::thread::id thread_;
};

}  // namespace nextffmpeg
