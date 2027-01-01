#include "egl_surface_renderer.h"

#include "video_math.h"

#include <android/log.h>
#include <cstring>
#include <vector>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "NextFFmpeg", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "NextFFmpeg", __VA_ARGS__)

namespace nextffmpeg {

namespace {

constexpr const char* kVertexShader = R"(
attribute vec2 aPosition;
attribute vec2 aTexCoord;
varying vec2 vTexCoord;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
  vTexCoord = aTexCoord;
}
)";

constexpr const char* kFragmentShader = R"(
precision mediump float;
varying vec2 vTexCoord;
uniform sampler2D uTexture;
void main() {
  gl_FragColor = texture2D(uTexture, vTexCoord);
}
)";

const char* EglErrorName(EGLint error) {
    switch (error) {
        case EGL_SUCCESS: return "success";
        case EGL_NOT_INITIALIZED: return "not initialized";
        case EGL_BAD_ACCESS: return "bad access";
        case EGL_BAD_ALLOC: return "bad alloc";
        case EGL_BAD_ATTRIBUTE: return "bad attribute";
        case EGL_BAD_CONFIG: return "bad config";
        case EGL_BAD_CONTEXT: return "bad context";
        case EGL_BAD_CURRENT_SURFACE: return "bad current surface";
        case EGL_BAD_DISPLAY: return "bad display";
        case EGL_BAD_MATCH: return "bad match";
        case EGL_BAD_NATIVE_PIXMAP: return "bad native pixmap";
        case EGL_BAD_NATIVE_WINDOW: return "bad native window";
        case EGL_BAD_PARAMETER: return "bad parameter";
        case EGL_BAD_SURFACE: return "bad surface";
        case EGL_CONTEXT_LOST: return "context lost";
        default: return "unknown";
    }
}

GLuint CompileShader(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    if (shader == 0) return 0;
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint compiled = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (compiled == 0) {
        GLint length = 0;
        glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &length);
        std::vector<char> log(static_cast<size_t>(length) + 1, '\0');
        glGetShaderInfoLog(shader, length + 1, nullptr, log.data());
        LOGE("OpenGL ES shader compilation failed: %s", log.data());
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

bool IsPowerOfTwo(int value) {
    return value > 0 && (value & (value - 1)) == 0;
}

}  // namespace

EglSurfaceRenderer::~EglSurfaceRenderer() {
    Release();
}

void EglSurfaceRenderer::Release() {
    if (display_ != EGL_NO_DISPLAY) {
        if (surface_ != EGL_NO_SURFACE && context_ != EGL_NO_CONTEXT &&
            thread_ == std::this_thread::get_id()) {
            // GL objects can only be deleted while their context is current.
            eglMakeCurrent(display_, surface_, surface_, context_);
            if (texture_ != 0) {
                glDeleteTextures(1, &texture_);
                texture_ = 0;
            }
            if (program_ != 0) {
                glDeleteProgram(program_);
                program_ = 0;
            }
        }
        // Unbinding with EGL_NO_CONTEXT is valid without an EGL extension and
        // disconnects the EGL producer together with eglDestroySurface below.
        eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface_ != EGL_NO_SURFACE) {
            eglDestroySurface(display_, surface_);
            surface_ = EGL_NO_SURFACE;
        }
        if (context_ != EGL_NO_CONTEXT) {
            eglDestroyContext(display_, context_);
            context_ = EGL_NO_CONTEXT;
        }
        // eglTerminate is deliberately not called: the display is shared with
        // the rest of the process.
    }
    if (window_ != nullptr) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
    textureWidth_ = 0;
    textureHeight_ = 0;
    maxTextureSize_ = 0;
    npotTextures_ = false;
    positionHandle_ = texCoordHandle_ = textureHandle_ = -1;
    failed_ = false;
}

bool EglSurfaceRenderer::CreateSurface(ANativeWindow* window) {
    if (display_ == EGL_NO_DISPLAY) {
        display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display_ == EGL_NO_DISPLAY) {
            LOGE("eglGetDisplay failed: %s", EglErrorName(eglGetError()));
            return false;
        }
        EGLint major = 0;
        EGLint minor = 0;
        if (!eglInitialize(display_, &major, &minor)) {
            LOGE("eglInitialize failed: %s", EglErrorName(eglGetError()));
            display_ = EGL_NO_DISPLAY;
            return false;
        }
        const EGLint rgbaAttribs[] = {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_DEPTH_SIZE, 0,
            EGL_STENCIL_SIZE, 0,
            EGL_NONE,
        };
        const EGLint rgbAttribs[] = {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_DEPTH_SIZE, 0,
            EGL_STENCIL_SIZE, 0,
            EGL_NONE,
        };
        EGLConfig configs[1] = {nullptr};
        EGLint count = 0;
        if (!eglChooseConfig(display_, rgbaAttribs, configs, 1, &count) || count < 1) {
            count = 0;
            if (!eglChooseConfig(display_, rgbAttribs, configs, 1, &count) || count < 1) {
                LOGE("eglChooseConfig found no OpenGL ES 2 window config: %s", EglErrorName(eglGetError()));
                return false;
            }
        }
        config_ = configs[0];
        const EGLint contextAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
        context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, contextAttribs);
        if (context_ == EGL_NO_CONTEXT) {
            LOGE("eglCreateContext failed: %s", EglErrorName(eglGetError()));
            return false;
        }
    }

    surface_ = eglCreateWindowSurface(display_, config_, window, nullptr);
    if (surface_ == EGL_NO_SURFACE) {
        // The buffer queue of a new Surface can reject the first attempt with
        // EGL_BAD_ALLOC; one retry is the established workaround.
        surface_ = eglCreateWindowSurface(display_, config_, window, nullptr);
    }
    if (surface_ == EGL_NO_SURFACE) {
        LOGE("eglCreateWindowSurface failed: %s", EglErrorName(eglGetError()));
        return false;
    }
    window_ = window;
    ANativeWindow_acquire(window_);
    if (!eglMakeCurrent(display_, surface_, surface_, context_)) {
        LOGE("eglMakeCurrent failed: %s", EglErrorName(eglGetError()));
        Release();
        return false;
    }
    thread_ = std::this_thread::get_id();
    // The renderer paces frames by their media timestamps. Waiting for vsync
    // as well would block the playback thread, which also writes audio.
    eglSwapInterval(display_, 0);
    return true;
}

bool EglSurfaceRenderer::CreateProgram() {
    GLuint vertexShader = CompileShader(GL_VERTEX_SHADER, kVertexShader);
    if (vertexShader == 0) return false;
    GLuint fragmentShader = CompileShader(GL_FRAGMENT_SHADER, kFragmentShader);
    if (fragmentShader == 0) {
        glDeleteShader(vertexShader);
        return false;
    }
    program_ = glCreateProgram();
    if (program_ == 0) {
        glDeleteShader(vertexShader);
        glDeleteShader(fragmentShader);
        return false;
    }
    glAttachShader(program_, vertexShader);
    glAttachShader(program_, fragmentShader);
    glLinkProgram(program_);
    glDeleteShader(vertexShader);
    glDeleteShader(fragmentShader);
    GLint linked = 0;
    glGetProgramiv(program_, GL_LINK_STATUS, &linked);
    if (linked == 0) {
        LOGE("OpenGL ES program link failed: 0x%x", glGetError());
        glDeleteProgram(program_);
        program_ = 0;
        return false;
    }
    positionHandle_ = glGetAttribLocation(program_, "aPosition");
    texCoordHandle_ = glGetAttribLocation(program_, "aTexCoord");
    textureHandle_ = glGetUniformLocation(program_, "uTexture");
    if (positionHandle_ < 0 || texCoordHandle_ < 0 || textureHandle_ < 0) {
        LOGE("OpenGL ES program is missing a vertex attribute or the texture uniform");
        glDeleteProgram(program_);
        program_ = 0;
        return false;
    }

    // Limits that decide whether a frame can be textured at all. A texture
    // above the size limit or, without NPOT support, not a power of two is
    // incomplete and would draw as black without any error being reported.
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &maxTextureSize_);
    const char* extensions = reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));
    npotTextures_ = extensions != nullptr && strstr(extensions, "GL_OES_texture_npot") != nullptr;
    if (!npotTextures_) {
        LOGW("OpenGL ES 2 without GL_OES_texture_npot; power-of-two frames only");
    }

    glGenTextures(1, &texture_);
    glBindTexture(GL_TEXTURE_2D, texture_);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_BLEND);
    // The frame is opaque, so write the converted pixels unchanged, like the
    // CPU path does when it copies them into the locked window buffer.
    return glGetError() == GL_NO_ERROR;
}

bool EglSurfaceRenderer::Render(
    ANativeWindow* window,
    const uint8_t* rgba,
    int width,
    int height,
    int rotation) {
    if (failed_) return false;
    if (window == nullptr || rgba == nullptr || !IsValidVideoDimension(width, height)) {
        return false;
    }
    return RenderInternal(window, rgba, width, height, rotation, /*allowContextRetry= */ true);
}

bool EglSurfaceRenderer::RenderInternal(
    ANativeWindow* window,
    const uint8_t* rgba,
    int width,
    int height,
    int rotation,
    bool allowContextRetry) {
    rotation = NormalizeRotation(rotation);
    if (surface_ == EGL_NO_SURFACE || window_ != window) {
        // A new window needs its own EGL surface. Releasing the old one is
        // what disconnects the EGL producer from the previous window.
        Release();
        if (!CreateSurface(window)) {
            failed_ = true;
            return false;
        }
    }
    if (thread_ != std::this_thread::get_id()) {
        LOGE("The video Surface is rendered from a different thread; using the CPU path");
        failed_ = true;
        return false;
    }
    if (program_ == 0 && !CreateProgram()) {
        Release();
        failed_ = true;
        return false;
    }
    if (maxTextureSize_ > 0 && (width > maxTextureSize_ || height > maxTextureSize_)) {
        LOGW("Video frame %dx%d exceeds GL_MAX_TEXTURE_SIZE %d; using the CPU path",
             width, height, maxTextureSize_);
        Release();
        failed_ = true;
        return false;
    }
    if (!npotTextures_ && (!IsPowerOfTwo(width) || !IsPowerOfTwo(height))) {
        Release();
        failed_ = true;
        return false;
    }

    // glTexImage2D reads tightly packed rows. A new size reallocates the
    // texture, later frames only replace its pixels.
    glBindTexture(GL_TEXTURE_2D, texture_);
    if (textureWidth_ != width || textureHeight_ != height) {
        while (glGetError() != GL_NO_ERROR) {
            // Drop errors of earlier calls so the check below sees this one.
        }
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        const GLenum allocationError = glGetError();
        if (allocationError != GL_NO_ERROR) {
            LOGE("glTexImage2D(%dx%d) failed: 0x%x; using the CPU path", width, height, allocationError);
            Release();
            failed_ = true;
            return false;
        }
        textureWidth_ = width;
        textureHeight_ = height;
    } else {
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    }

    EGLint surfaceWidth = 0;
    EGLint surfaceHeight = 0;
    if (!eglQuerySurface(display_, surface_, EGL_WIDTH, &surfaceWidth) ||
        !eglQuerySurface(display_, surface_, EGL_HEIGHT, &surfaceHeight) ||
        surfaceWidth <= 0 || surfaceHeight <= 0) {
        LOGE("eglQuerySurface failed: %s", EglErrorName(eglGetError()));
        Release();
        failed_ = true;
        return false;
    }
    glViewport(0, 0, surfaceWidth, surfaceHeight);
    glUseProgram(program_);

    // Triangle strip in clip space: bottom-left, bottom-right, top-left,
    // top-right. The image rows are uploaded top first, which is texture row
    // zero, so a source corner (sx, sy) with sy measured from the top maps to
    // the texture coordinate (s = sx, t = sy) directly.
    static const GLfloat kPositions[8] = {-1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f};
    // Destination corners in image space (x to the right, y downwards) in the
    // same order as kPositions.
    static const int kCorners[4][2] = {{0, 1}, {1, 1}, {0, 0}, {1, 0}};
    GLfloat texCoords[8];
    for (int i = 0; i < 4; ++i) {
        int sx = 0;
        int sy = 0;
        RotatedSourceCorner(rotation, kCorners[i][0], kCorners[i][1], &sx, &sy);
        texCoords[i * 2] = static_cast<GLfloat>(sx);
        texCoords[i * 2 + 1] = static_cast<GLfloat>(sy);
    }
    glVertexAttribPointer(positionHandle_, 2, GL_FLOAT, GL_FALSE, 0, kPositions);
    glVertexAttribPointer(texCoordHandle_, 2, GL_FLOAT, GL_FALSE, 0, texCoords);
    glEnableVertexAttribArray(positionHandle_);
    glEnableVertexAttribArray(texCoordHandle_);
    glActiveTexture(GL_TEXTURE0);
    glUniform1i(textureHandle_, 0);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    if (!eglSwapBuffers(display_, surface_)) {
        const EGLint swapError = eglGetError();
        if (swapError == EGL_CONTEXT_LOST && allowContextRetry) {
            // A lost context can be recreated; give the window one fresh try.
            LOGW("EGL context lost while drawing a video frame; recreating it");
            Release();
            return RenderInternal(window, rgba, width, height, rotation, /*allowContextRetry= */ false);
        }
        LOGE("eglSwapBuffers failed: %s", EglErrorName(swapError));
        Release();
        failed_ = true;
        return false;
    }
    return true;
}

}  // namespace nextffmpeg
