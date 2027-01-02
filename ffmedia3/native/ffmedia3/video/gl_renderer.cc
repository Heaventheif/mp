#include "gl_renderer.h"

#if defined(FFMEDIA3_GL_ENABLED)

extern "C" {
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
}
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#if defined(__ANDROID__)
#include <android/native_window.h>
#endif

#include "yuv_buffer.h"

namespace ffmedia3 {
namespace {

const char* kVertexShader = R"(#version 300 es
in vec2 aPosition;
uniform int uRotation;      // clockwise degrees: 0, 90, 180 or 270
out vec2 vTex;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    // Display coordinates with (0,0) at the top-left. Clip space has y = -1 at the *bottom* of
    // the window and the first row of a texture (t = 0) is the *top* row of the picture, so the
    // vertical axis is turned around here: mapped directly, every frame is drawn upside down.
    vec2 d = vec2(aPosition.x * 0.5 + 0.5, 0.5 - aPosition.y * 0.5);
    if (uRotation == 90) {
        vTex = vec2(d.y, 1.0 - d.x);
    } else if (uRotation == 180) {
        vTex = vec2(1.0 - d.x, 1.0 - d.y);
    } else if (uRotation == 270) {
        vTex = vec2(1.0 - d.y, d.x);
    } else {
        vTex = d;
    }
})";

// Colour conversion shared by the 8-bit and the high bit depth fragment shaders. `y`, `u` and
// `v` are normalised to 0..1 at the nominal bit depth of the frame, so the matrix and offsets
// are the same for every depth.
const char* kColorChunk = R"(
uniform vec3 uOffset;      // (luma black level, chroma neutral level x2)
uniform mat3 uMatrix;      // YUV -> R'G'B' (non-linear, in the frame's primaries)
uniform vec4 uMode;        // x: transfer (0 gamma, 1 PQ, 2 HLG), y: 1 = BT.2020 primaries,
                           // z: 1 = interleaved chroma. A single vec4 so that drivers cannot
                           // pack scalar uniforms into spare matrix components.

// BT.2020 -> BT.709 in linear light (both use D65).
// Column-major literal; rows (R, G, B) sum to 1 so that white stays white.
const mat3 k2020To709 = mat3(1.6605, -0.1246, -0.0182,
                             -0.5876, 1.1329, -0.1006,
                             -0.0728, -0.0083, 1.1187);

vec3 yuvToRgb(float y, vec2 uv) {
    return uMatrix * (vec3(y, uv) - uOffset);
}

// ST 2084 electro-optical transfer: signal 0..1 -> luminance 0..1 (scaled by 10000 cd/m2).
vec3 pqToLinear(vec3 e) {
    const float m1 = 0.1593017578125;
    const float m2 = 78.84375;
    const float c1 = 0.8359375;
    const float c2 = 18.8515625;
    const float c3 = 18.6875;
    vec3 p = pow(e, vec3(1.0 / m2));
    vec3 num = max(p - c1, vec3(0.0));
    vec3 den = max(c2 - c3 * p, vec3(1e-6));
    return pow(num / den, vec3(1.0 / m1));
}

// Hybrid log-gamma inverse OETF: signal 0..1 -> scene light 0..1.
vec3 hlgToLinear(vec3 e) {
    const float a = 0.17883277;
    const float b = 0.28466892;
    const float c = 0.55991073;
    vec3 lower = e * e / 3.0;
    vec3 upper = (exp((e - c) / a) + b) / 12.0;
    return mix(lower, upper, step(vec3(0.5), e));
}

// Maps non-linear R'G'B' in the frame's primaries to display RGB (BT.709, gamma 2.2).
vec3 toDisplay(vec3 rgb) {
    if (uMode.x > 0.5 && uMode.x < 1.5) {
        // PQ: linear BT.2020 light, exposed so that reference white (203 cd/m2) becomes SDR
        // white, then gamut-mapped to BT.709. Highlights are compressed with a soft knee.
        vec3 lin = pqToLinear(clamp(rgb, 0.0, 1.0)) * 10000.0;  // cd/m2
        if (uMode.y > 0.5) lin = k2020To709 * lin;
        // Diffuse white in PQ (589 code value out of 1023) is 203 cd/m2: expose so that it
        // becomes SDR white.
        vec3 sdr = lin / 203.0;
        float luma = dot(sdr, vec3(0.2126, 0.7152, 0.0722));
        float mapped = luma <= 0.9 ? luma : 0.9 + 0.1 * (1.0 - exp(-(luma - 0.9) / 0.1));
        sdr *= mapped / max(luma, 1e-4);
        return pow(clamp(sdr, 0.0, 1.0), vec3(1.0 / 2.2));
    }
    if (uMode.x > 1.5) {
        // HLG: scene light through the reference OOTF (gamma 1.2, white at 75% signal) gives
        // the display light of an SDR screen; then gamut-mapped to BT.709.
        vec3 lin = max(hlgToLinear(clamp(rgb, 0.0, 1.0)), vec3(0.0));
        float y = dot(lin, vec3(0.2627, 0.6770, 0.0593));
        vec3 display = lin * pow(max(y / 0.265, 0.0), 0.2) / 0.265;
        if (uMode.y > 0.5) display = k2020To709 * display;
        return pow(clamp(display, 0.0, 1.0), vec3(1.0 / 2.4));
    }
    vec3 display = rgb;
    // SDR BT.2020 content is rare; the matrix in the non-linear domain is a good approximation.
    if (uMode.y > 0.5) display = k2020To709 * display;
    return clamp(display, 0.0, 1.0);
}
)";

// `sampleScale` multiplies the sampled values so that they are normalised to the nominal bit
// depth of the frame (for 16-bit textures that normalise to 65535).
std::string fragmentShader(bool highDepth, bool norm16) {
    // GL_EXT_texture_norm16 only adds texture formats; no #extension directive is needed (and
    // some drivers reject one), the normalised formats are sampled through a plain sampler2D.
    std::string source = "#version 300 es\n";
    if (highDepth && !norm16) {
        source += "precision highp float;\nprecision highp usampler2D;\n";
        source += R"(uniform usampler2D uTexY;
uniform usampler2D uTexU;
uniform usampler2D uTexV;
)";
    } else {
        source += "precision highp float;\nprecision highp sampler2D;\n";
        source += "uniform sampler2D uTexY;\nuniform sampler2D uTexU;\nuniform sampler2D uTexV;\n";
    }
    source += R"(
in vec2 vTex;
out vec4 fragColor;
uniform float uSampleScale;
uniform vec4 uLumaTransform;     // (scaleU, scaleV, offsetU, offsetV) into the luma texture
uniform vec4 uChromaTransform;   // same for the chroma texture(s)
)";
    source += kColorChunk;
    source += "\nvoid main() {\n";
    if (highDepth && !norm16) {
        source += R"(
    uvec4 yRow = texture(uTexY, uLumaTransform.zw + vTex * uLumaTransform.xy);
    vec2 c = uChromaTransform.zw + vTex * uChromaTransform.xy;
    uvec2 uvRow = uMode.z > 0.5 ? texture(uTexU, c).rg
                                     : uvec2(texture(uTexU, c).r, texture(uTexV, c).r);
    float y = float(yRow.r) * uSampleScale / 65535.0;
    vec2 uv = vec2(uvRow) * uSampleScale / 65535.0;
)";
    } else if (highDepth) {
        source += R"(
    float y = texture(uTexY, uLumaTransform.zw + vTex * uLumaTransform.xy).r * uSampleScale;
    vec2 c = uChromaTransform.zw + vTex * uChromaTransform.xy;
    vec2 uv = (uMode.z > 0.5 ? texture(uTexU, c).rg
                                 : vec2(texture(uTexU, c).r, texture(uTexV, c).r)) * uSampleScale;
)";
    } else {
        source += R"(
    float y = texture(uTexY, uLumaTransform.zw + vTex * uLumaTransform.xy).r;
    vec2 c = uChromaTransform.zw + vTex * uChromaTransform.xy;
    vec2 uv = uMode.z > 0.5 ? texture(uTexU, c).rg
                                : vec2(texture(uTexU, c).r, texture(uTexV, c).r);
)";
    }
    source += R"(
    fragColor = vec4(toDisplay(yuvToRgb(y, uv)), 1.0);
}
)";
    return source;
}

const GLfloat kQuadVertices[] = {-1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f};

enum Layout {
    kUnsupportedLayout = 0,
    kPlanar8,        // YUV420P, YUVJ420P
    kInterleaved8,   // NV12
    kPlanar16,       // YUV420P9/10/12/14/16
    kInterleaved16,  // P010, P016
};

Layout layoutOf(AVPixelFormat format) {
    switch (format) {
        case AV_PIX_FMT_YUV420P:
        case AV_PIX_FMT_YUVJ420P:
            return kPlanar8;
        case AV_PIX_FMT_NV12:
            return kInterleaved8;
        case AV_PIX_FMT_YUV420P9LE:
        case AV_PIX_FMT_YUV420P10LE:
        case AV_PIX_FMT_YUV420P12LE:
        case AV_PIX_FMT_YUV420P14LE:
        case AV_PIX_FMT_YUV420P16LE:
            return kPlanar16;
        case AV_PIX_FMT_P010LE:
        case AV_PIX_FMT_P016LE:
            return kInterleaved16;
        default:
            return kUnsupportedLayout;
    }
}

// Bits actually used by the samples of a 16-bit layout. P010 stores 10 bits left-aligned in
// 16-bit words, which is equivalent to a 16-bit sample for the normalisation below.
int sampleBits(AVPixelFormat format) {
    switch (format) {
        case AV_PIX_FMT_YUV420P9LE:
            return 9;
        case AV_PIX_FMT_YUV420P10LE:
            return 10;
        case AV_PIX_FMT_YUV420P12LE:
            return 12;
        case AV_PIX_FMT_YUV420P14LE:
            return 14;
        default:
            return 16;  // 16-bit planar, and P010/P016 whose samples are stored in 16-bit words
    }
}

int bytesPerSample(AVPixelFormat format) { return layoutOf(format) >= kPlanar16 ? 2 : 1; }

// Output format of the conversion fallback: keeps the depth of deep sources.
AVPixelFormat conversionTargetFor(AVPixelFormat source) {
    const AVPixFmtDescriptor* descriptor = av_pix_fmt_desc_get(source);
    if (descriptor == nullptr || descriptor->nb_components < 1) return AV_PIX_FMT_NONE;
    const int depth = descriptor->comp[0].depth;
    if (depth <= 8) return AV_PIX_FMT_NV12;
    if (depth <= 10) return AV_PIX_FMT_YUV420P10LE;
    if (depth <= 12) return AV_PIX_FMT_YUV420P12LE;
    return AV_PIX_FMT_YUV420P16LE;
}

// Builds the YUV -> RGB matrix for a colour primaries system given the Kr/Kb weights.
// Video-range code values scale with the bit depth (black 16 -> 64 at 10 bits, etc.); `bits` is
// the nominal sample depth that uSampleScale normalises to.
void colorMatrix(double kr, double kb, bool fullRange, int bits, float* out) {
    const double max = static_cast<double>((1 << bits) - 1);
    const double shift = static_cast<double>(1 << (bits - 8));
    const double yScale = fullRange ? 1.0 : max / (219.0 * shift);
    const double cScale = fullRange ? 1.0 : max / (224.0 * shift);
    const double rCr = 2.0 * (1.0 - kr);
    const double bCb = 2.0 * (1.0 - kb);
    const double gCr = rCr * kr / (1.0 - kr - kb);
    const double gCb = bCb * kb / (1.0 - kr - kb);
    // Row-major: one row per output channel (R, G, B), columns are (Y, U, V).
    out[0] = static_cast<float>(yScale);
    out[1] = 0.0f;
    out[2] = static_cast<float>(rCr * cScale);
    out[3] = static_cast<float>(yScale);
    out[4] = static_cast<float>(-gCb * cScale);
    out[5] = static_cast<float>(-gCr * cScale);
    out[6] = static_cast<float>(yScale);
    out[7] = static_cast<float>(bCb * cScale);
    out[8] = 0.0f;
}

void matrixForFrame(const AVFrame* frame, bool fullRange, int bits, float* out) {
    switch (frame->colorspace) {
        case AVCOL_SPC_BT470BG:
        case AVCOL_SPC_SMPTE170M:
        case AVCOL_SPC_FCC:
            colorMatrix(0.299, 0.114, fullRange, bits, out);  // BT.601
            break;
        case AVCOL_SPC_BT709:
            colorMatrix(0.2126, 0.0722, fullRange, bits, out);
            break;
        case AVCOL_SPC_BT2020_NCL:
        case AVCOL_SPC_BT2020_CL:
            colorMatrix(0.2627, 0.0593, fullRange, bits, out);
            break;
        default:
            // Unspecified: BT.601 was the norm for SD and BT.709 for HD.
            if (frame->height >= 720 || frame->width > 1024) {
                colorMatrix(0.2126, 0.0722, fullRange, bits, out);
            } else {
                colorMatrix(0.299, 0.114, fullRange, bits, out);
            }
            break;
    }
}

// 0 = gamma (SDR), 1 = PQ, 2 = HLG.
int transferOf(const AVFrame* frame) {
    if (frame->color_trc == AVCOL_TRC_SMPTE2084) return 1;
    if (frame->color_trc == AVCOL_TRC_ARIB_STD_B67) return 2;
    return 0;
}

bool isBt2020(const AVFrame* frame) {
    // HDR transfers are only defined with BT.2020 primaries; for SDR look at the signalling.
    if (transferOf(frame) != 0) return true;
    return frame->color_primaries == AVCOL_PRI_BT2020 || frame->colorspace == AVCOL_SPC_BT2020_NCL ||
           frame->colorspace == AVCOL_SPC_BT2020_CL;
}

// Coded (uncropped) size of a frame; see yuv_buffer.h for the checks it applies.
bool codedSize(const AVFrame* frame, int* outWidth, int* outHeight) {
    return ffmedia3::codedSize(frame->width, frame->height, frame->crop_left, frame->crop_right, frame->crop_top,
                               frame->crop_bottom, outWidth, outHeight);
}

// Whether the context lists `name` among its extensions. glGetString(GL_EXTENSIONS) is
// deprecated with ES 3 (some drivers answer an empty string), so the indexed query is used;
// the plain string remains as the fallback of a context that does not have the indexed one.
bool hasExtension(const char* name) {
    GLint count = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &count);
    for (GLint i = 0; i < count; i++) {
        const char* extension =
            reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, static_cast<GLuint>(i)));
        if (extension != nullptr && strcmp(extension, name) == 0) return true;
    }
    const char* extensions = reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));
    return extensions != nullptr && strstr(extensions, name) != nullptr;
}

}  // namespace

GlRenderer::~GlRenderer() { release(); }

bool GlRenderer::render(const AVFrame* frame, void* nativeWindow, int64_t presentationTimeNs, int rotationDegrees) {
    if (!ensureContext() || !ensureSurface(nativeWindow)) return false;
    const AVFrame* drawFrame = prepareFrame(frame);
    // A frame that could not be uploaded is not presented: swapping would show the previous
    // frame's textures as if they were this one's.
    if (drawFrame == nullptr || !draw(drawFrame, rotationDegrees)) return false;

#if defined(__ANDROID__)
    PFNEGLPRESENTATIONTIMEANDROIDPROC eglPresentationTimeANDROID =
        reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(eglGetProcAddress("eglPresentationTimeANDROID"));
    if (eglPresentationTimeANDROID != nullptr && presentationTimeNs > 0) {
        eglPresentationTimeANDROID(display_, surface_, static_cast<EGLnsecsANDROID>(presentationTimeNs));
    }
#endif
    return eglSwapBuffers(display_, surface_) == EGL_TRUE;
}

#if defined(FFMEDIA3_GL_HOST)
bool GlRenderer::renderOffscreen(const AVFrame* frame, int width, int height, int rotationDegrees, uint8_t* rgbaOut) {
    if (!ensureContext()) {
        fprintf(stderr, "egl error after ensureContext: 0x%x\n", eglGetError());
        return false;
    }
    if (surface_ != EGL_NO_SURFACE && (pbufferWidth_ != width || pbufferHeight_ != height)) {
        eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroySurface(display_, surface_);
        surface_ = EGL_NO_SURFACE;
    }
    if (surface_ == EGL_NO_SURFACE) {
        const EGLint attributes[] = {EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE};
        surface_ = eglCreatePbufferSurface(display_, config_, attributes);
        if (surface_ == EGL_NO_SURFACE) {
            fprintf(stderr, "eglCreatePbufferSurface failed: 0x%x\n", eglGetError());
            return false;
        }
        pbufferWidth_ = width;
        pbufferHeight_ = height;
    }
    if (!eglMakeCurrent(display_, surface_, surface_, context_)) {
        fprintf(stderr, "eglMakeCurrent failed: 0x%x\n", eglGetError());
        return false;
    }
    const AVFrame* drawFrame = prepareFrame(frame);
    if (drawFrame == nullptr) {
        fprintf(stderr, "prepareFrame failed (gl error 0x%x)\n", glGetError());
        return false;
    }
    if (!draw(drawFrame, rotationDegrees)) return false;
    GLenum drawError = glGetError();
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgbaOut);
    GLenum readError = glGetError();
    if (drawError != GL_NO_ERROR || readError != GL_NO_ERROR) fprintf(stderr, "gl errors: draw 0x%x read 0x%x\n", drawError, readError);
    return drawError == GL_NO_ERROR && readError == GL_NO_ERROR;
}
#endif

void GlRenderer::release() {
    if (display_ != EGL_NO_DISPLAY) {
        if (context_ != EGL_NO_CONTEXT) {
            // Delete the GL objects while their context is current: without a current context
            // the delete calls are silently ignored, and with another context current (another
            // component's, on this thread) they would delete that one's objects of the same
            // names. The context can only be made current with a surface, so this is done when
            // the renderer still has one; otherwise the objects die with the context below.
            const bool current = surface_ != EGL_NO_SURFACE &&
                                 eglMakeCurrent(display_, surface_, surface_, context_) == EGL_TRUE;
            if (current) {
                if (program8_.id != 0) glDeleteProgram(program8_.id);
                if (program16_.id != 0) glDeleteProgram(program16_.id);
                glDeleteTextures(3, textures_);
                if (buffer_ != 0) glDeleteBuffers(1, &buffer_);
            }
            program8_ = Program();
            program16_ = Program();
            programsReady_ = false;
            eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            eglDestroyContext(display_, context_);
        }
        if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
        // Deliberately no eglTerminate(): other components (the app, Media3's video effects)
        // may own contexts on the same display.
        eglReleaseThread();
    }
#if defined(__ANDROID__)
    if (window_ != nullptr) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
#endif
    display_ = EGL_NO_DISPLAY;
    context_ = EGL_NO_CONTEXT;
    surface_ = EGL_NO_SURFACE;
    buffer_ = 0;
    textureWidths_[0] = textureWidths_[1] = textureWidths_[2] = 0;
    textureLayout_ = -1;
    if (converted_ != nullptr) {
        av_frame_free(&converted_);
    }
    if (sws_ != nullptr) {
        sws_freeContext(sws_);
        sws_ = nullptr;
    }
    if (convertedData_[0] != nullptr) {
        av_freep(&convertedData_[0]);
    }
    convertedSize_ = 0;
    contextFailed_ = false;
}

bool GlRenderer::ensureContext() {
    if (context_ != EGL_NO_CONTEXT) return true;
    if (contextFailed_) return false;
    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display_ == EGL_NO_DISPLAY) {
        contextFailed_ = true;
        return false;
    }
    EGLint major = 0;
    EGLint minor = 0;
    if (!eglInitialize(display_, &major, &minor)) {
        contextFailed_ = true;
        return false;
    }
#if defined(__ANDROID__)
    const EGLint surfaceType = EGL_WINDOW_BIT;
#else
    const EGLint surfaceType = EGL_PBUFFER_BIT;
#endif
#ifndef EGL_RECORDABLE_ANDROID
#define EGL_RECORDABLE_ANDROID 0x3142
#endif
    // Indices 10/11 are reserved for the optional recordable attribute below.
    EGLint configAttributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, surfaceType,
        EGL_RED_SIZE,        8,                  EGL_GREEN_SIZE,   8,
        EGL_BLUE_SIZE,       8,                  EGL_ALPHA_SIZE,   8,
        EGL_NONE,            EGL_NONE,           EGL_NONE};
#if defined(__ANDROID__)
    // A recordable config is what SurfaceFlinger (and screen recording) expect for window
    // surfaces; some devices only display frames rendered into one.
    configAttributes[10] = EGL_RECORDABLE_ANDROID;
    configAttributes[11] = EGL_TRUE;
#endif
    EGLConfig config = nullptr;
    EGLint numConfigs = 0;
    bool haveConfig = eglChooseConfig(display_, configAttributes, &config, 1, &numConfigs) && numConfigs >= 1;
#if defined(__ANDROID__)
    if (!haveConfig) {
        // No recordable config on this device; retry with a plain window config.
        configAttributes[10] = EGL_NONE;
        configAttributes[11] = EGL_NONE;
        config = nullptr;
        haveConfig = eglChooseConfig(display_, configAttributes, &config, 1, &numConfigs) && numConfigs >= 1;
    }
#endif
    if (!haveConfig) {
        contextFailed_ = true;
        return false;
    }
    config_ = config;
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, contextAttributes);
    if (context_ == EGL_NO_CONTEXT) {
        // The display was initialised above; give this thread's EGL resources back (the display
        // itself is kept, as other components may share it).
        eglReleaseThread();
        contextFailed_ = true;
        return false;
    }
    return true;
}

bool GlRenderer::ensureSurface(void* nativeWindow) {
#if defined(__ANDROID__)
    // Compares window identity by pointer. ANativeWindow_fromSurface() hands out the same
    // window object for as long as the Surface lives, so a different pointer means a different
    // (or re-created) Surface; the EGL surface is then re-created for it.
    auto* window = static_cast<ANativeWindow*>(nativeWindow);
    if (window_ != window) {
        if (surface_ != EGL_NO_SURFACE) {
            eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            eglDestroySurface(display_, surface_);
            surface_ = EGL_NO_SURFACE;
        }
        if (window_ != nullptr) ANativeWindow_release(window_);
        window_ = window;
        if (window_ != nullptr) ANativeWindow_acquire(window_);
        // Textures and programs are owned by the context, so they survive a surface change.
    }
    if (surface_ == EGL_NO_SURFACE && window_ != nullptr) {
        surface_ = eglCreateWindowSurface(display_, config_, window_, nullptr);
        if (surface_ == EGL_NO_SURFACE) return false;
    }
#else
    (void) nativeWindow;
#endif
    if (surface_ == EGL_NO_SURFACE) return false;
    if (!eglMakeCurrent(display_, surface_, surface_, context_)) {
        if (eglGetError() == EGL_BAD_SURFACE) {
            // The surface went invalid (its window was destroyed, or the compositor gave up on
            // it): keeping it would fail every frame from here on. Drop it so the next one is
            // made anew — for the same window if it recovered, or a new one otherwise.
            eglDestroySurface(display_, surface_);
            surface_ = EGL_NO_SURFACE;
        }
        return false;
    }
    return true;
}

bool GlRenderer::buildProgram(const char* fragmentSource, Program* out) {
    GLuint vertexShader = glCreateShader(GL_VERTEX_SHADER);
    glShaderSource(vertexShader, 1, &kVertexShader, nullptr);
    glCompileShader(vertexShader);
    GLuint fragmentShader = glCreateShader(GL_FRAGMENT_SHADER);
    glShaderSource(fragmentShader, 1, &fragmentSource, nullptr);
    glCompileShader(fragmentShader);
#if defined(FFMEDIA3_GL_HOST)
    GLint compiled = 0;
    glGetShaderiv(fragmentShader, GL_COMPILE_STATUS, &compiled);
    if (compiled != GL_TRUE) {
        char log[4096];
        glGetShaderInfoLog(fragmentShader, sizeof(log), nullptr, log);
        fprintf(stderr, "fragment shader compile failed: %s\n", log);
    }
    glGetShaderiv(vertexShader, GL_COMPILE_STATUS, &compiled);
    if (compiled != GL_TRUE) {
        char log[4096];
        glGetShaderInfoLog(vertexShader, sizeof(log), nullptr, log);
        fprintf(stderr, "vertex shader compile failed: %s\n", log);
    }
#endif
    GLuint program = glCreateProgram();
    glAttachShader(program, vertexShader);
    glAttachShader(program, fragmentShader);
    glLinkProgram(program);
    glDeleteShader(vertexShader);
    glDeleteShader(fragmentShader);
    GLint linked = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (linked != GL_TRUE) {
#if defined(FFMEDIA3_GL_HOST)
        char log[4096];
        glGetProgramInfoLog(program, sizeof(log), nullptr, log);
        fprintf(stderr, "program link failed: %s\n", log);
#endif
        glDeleteProgram(program);
        return false;
    }
    out->id = program;
    out->texY = glGetUniformLocation(program, "uTexY");
    out->texU = glGetUniformLocation(program, "uTexU");
    out->texV = glGetUniformLocation(program, "uTexV");
    out->sampleScale = glGetUniformLocation(program, "uSampleScale");
    out->matrix = glGetUniformLocation(program, "uMatrix");
    out->offset = glGetUniformLocation(program, "uOffset");
    out->mode = glGetUniformLocation(program, "uMode");
    out->lumaTransform = glGetUniformLocation(program, "uLumaTransform");
    out->chromaTransform = glGetUniformLocation(program, "uChromaTransform");
    out->rotation = glGetUniformLocation(program, "uRotation");
    out->position = glGetAttribLocation(program, "aPosition");
#if defined(FFMEDIA3_GL_HOST)
    fprintf(stderr, "program %d: texY=%d texU=%d texV=%d sampleScale=%d matrix=%d offset=%d mode=%d luma=%d chroma=%d rotation=%d position=%d\n",
            out->id, out->texY, out->texU, out->texV, out->sampleScale, out->matrix, out->offset, out->mode,
            out->lumaTransform, out->chromaTransform, out->rotation, out->position);
#endif
    return true;
}

bool GlRenderer::ensurePrograms() {
    if (programsReady_) return true;
    norm16_ = hasExtension("GL_EXT_texture_norm16");
#if defined(FFMEDIA3_GL_HOST)
    // Lets the host test exercise the integer-texture fallback on machines that have the extension.
    norm16_ = norm16_ && getenv("FFMEDIA3_GL_FORCE_INTEGER_TEXTURES") == nullptr;
#endif
    if (!buildProgram(fragmentShader(false, false).c_str(), &program8_)) return false;
    if (!buildProgram(fragmentShader(true, norm16_).c_str(), &program16_)) return false;
    glGenTextures(3, textures_);
    textureLayout_ = -1;
    glGenBuffers(1, &buffer_);
    glBindBuffer(GL_ARRAY_BUFFER, buffer_);
    glBufferData(GL_ARRAY_BUFFER, sizeof(kQuadVertices), kQuadVertices, GL_STATIC_DRAW);
    programsReady_ = true;
    return true;
}

// Returns the frame to draw: the input itself, or a conversion of it to 4:2:0 (8 or 16-bit) when
// the layout cannot be sampled directly (4:2:2, 4:4:4, palettes, grayscale, RGB, big-endian...).
const AVFrame* GlRenderer::prepareFrame(const AVFrame* frame) {
    if (!ensurePrograms()) return nullptr;
    // Every frame, also one drawn without conversion, needs pixel data and a sane size: the
    // texture coordinates divide by the coded size, so a zero edge would poison the draw.
    int codedWidth = 0;
    int codedHeight = 0;
    if (frame->data[0] == nullptr || !codedSize(frame, &codedWidth, &codedHeight)) return nullptr;
    if (layoutOf(static_cast<AVPixelFormat>(frame->format)) != kUnsupportedLayout) return frame;

    // A YUVJ pixel format means full range whatever the range field says (FFmpeg derives the
    // field from the codec, not from the format), and swscale judges by the format.
    const AVPixFmtDescriptor* sourceDescriptor = av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format));
    const bool jpegFormat = sourceDescriptor != nullptr && sourceDescriptor->name != nullptr &&
                            strncmp(sourceDescriptor->name, "yuvj", 4) == 0;
    const bool fullRange = frame->color_range == AVCOL_RANGE_JPEG || jpegFormat;
    // Keep the bit depth of deep sources: 8-bit chroma is not enough for HDR transfers, and
    // the 16-bit texture path costs nothing extra. Only true 8-bit sources become NV12.
    const AVPixelFormat target = conversionTargetFor(static_cast<AVPixelFormat>(frame->format));
    if (target == AV_PIX_FMT_NONE) return nullptr;
    SwsContext* sws = sws_getCachedContext(
        sws_, codedWidth, codedHeight, static_cast<AVPixelFormat>(frame->format), codedWidth, codedHeight, target,
        SWS_BILINEAR | SWS_ACCURATE_RND, nullptr, nullptr, nullptr);
    if (sws == nullptr) return nullptr;
    sws_ = sws;
    int colorSpace = SWS_CS_DEFAULT;
    if (frame->colorspace == AVCOL_SPC_BT709) colorSpace = SWS_CS_ITU709;
    if (frame->colorspace == AVCOL_SPC_BT470BG || frame->colorspace == AVCOL_SPC_SMPTE170M) colorSpace = SWS_CS_ITU601;
    if (frame->colorspace == AVCOL_SPC_BT2020_NCL || frame->colorspace == AVCOL_SPC_BT2020_CL) {
        colorSpace = SWS_CS_BT2020;
    }
    const int* coefficients = sws_getCoefficients(colorSpace);
    // libswscale: 1 = full (JPEG) range, 0 = limited (MPEG) range, for the source and the output.
    sws_setColorspaceDetails(sws, coefficients, fullRange ? 1 : 0, coefficients, fullRange ? 1 : 0, 0, 1 << 16,
                             1 << 16);

    const int bytes = bytesPerSample(target);
    const bool planar = layoutOf(target) == kPlanar16;
    // Swscale likes 16-byte aligned strides.
    const int stride = alignedStride(codedWidth, bytes);
    const size_t lumaSize = static_cast<size_t>(stride) * codedHeight;
    // One 4:2:0 chroma plane (U and V interleaved for NV12, U alone for planar). With an odd
    // height swscale writes (h + 1) / 2 chroma rows, which is more than a quarter of the luma
    // plane; sizing the planes as luma / 4 made it write past the buffer (see yuv_buffer.h).
    const size_t chromaSize = chromaPlaneBytes(stride, codedHeight, !planar);
    const size_t requiredSize = conversionBufferSize(stride, codedHeight, !planar);
    if (convertedSize_ < requiredSize) {
        av_freep(&convertedData_[0]);
        convertedData_[0] = static_cast<uint8_t*>(av_mallocz(requiredSize));
        if (convertedData_[0] == nullptr) return nullptr;
        convertedSize_ = requiredSize;
    }
    convertedWidth_ = codedWidth;
    convertedHeight_ = codedHeight;
    convertedLinesize_[0] = stride;
    // Interleaved chroma (NV12) has two samples per pixel and therefore the luma stride;
    // planar chroma has half as many samples per row as the luma plane.
    convertedLinesize_[1] = planar ? stride / 2 : stride;
    convertedData_[1] = convertedData_[0] + lumaSize;
    convertedLinesize_[2] = planar ? stride / 2 : 0;
    convertedData_[2] = planar ? convertedData_[1] + chromaSize : nullptr;
    convertedLinesize_[3] = 0;
    const uint8_t* const srcSlices[4] = {frame->data[0], frame->data[1], frame->data[2], frame->data[3]};
    const int srcStride[4] = {frame->linesize[0], frame->linesize[1], frame->linesize[2], frame->linesize[3]};
    int result = sws_scale(sws, srcSlices, srcStride, 0, codedHeight, convertedData_, convertedLinesize_);
    if (result < 0) return nullptr;

    if (converted_ == nullptr) converted_ = av_frame_alloc();
    if (converted_ == nullptr) return nullptr;
    av_frame_unref(converted_);
    converted_->format = target;
    converted_->width = frame->width;
    converted_->height = frame->height;
    converted_->data[0] = convertedData_[0];
    converted_->data[1] = convertedData_[1];
    converted_->data[2] = convertedData_[2];
    converted_->linesize[0] = convertedLinesize_[0];
    converted_->linesize[1] = convertedLinesize_[1];
    converted_->linesize[2] = convertedLinesize_[2];
    // Keep the colour signalling so that the matrix and transfer stay correct; the range is the
    // one the conversion used (a YUVJ source was read as full range).
    converted_->colorspace = frame->colorspace;
    converted_->color_range = fullRange ? AVCOL_RANGE_JPEG : frame->color_range;
    converted_->color_primaries = frame->color_primaries;
    converted_->color_trc = frame->color_trc;
    // Restore the visible size and crop so that the texture coordinates are computed correctly.
    converted_->crop_left = frame->crop_left;
    converted_->crop_right = frame->crop_right;
    converted_->crop_top = frame->crop_top;
    converted_->crop_bottom = frame->crop_bottom;
    return converted_;
}

bool GlRenderer::uploadTextures(const AVFrame* frame) {
    // An error left over from an earlier GL call (another component's, typically) must not
    // fail this upload: the flag is drained before it is read below. Each glGetError() clears
    // one error, so this ends once the flag is clean.
    while (glGetError() != GL_NO_ERROR) {
    }
    const AVPixelFormat format = static_cast<AVPixelFormat>(frame->format);
    const Layout layout = layoutOf(format);
    if (layout == kUnsupportedLayout) return false;
    const bool interleaved = layout == kInterleaved8 || layout == kInterleaved16;
    const bool highDepth = layout == kPlanar16 || layout == kInterleaved16;
    int codedWidth = 0;
    int codedHeight = 0;
    if (!codedSize(frame, &codedWidth, &codedHeight)) return false;
    const int chromaWidth = (codedWidth + 1) / 2;
    const int chromaHeight = (codedHeight + 1) / 2;
    const int sampleBytes = bytesPerSample(format);

    if (textureLayout_ != static_cast<int>(format)) {
        for (int plane = 0; plane < 3; plane++) {
            glBindTexture(GL_TEXTURE_2D, textures_[plane]);
            // Integer textures cannot be filtered; normalised 8/16-bit textures can.
            const GLenum filter = highDepth && !norm16_ ? GL_NEAREST : GL_LINEAR;
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            textureWidths_[plane] = 0;
        }
        textureLayout_ = static_cast<int>(format);
    }

    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    const int planes = interleaved ? 2 : 3;
    for (int plane = 0; plane < planes; plane++) {
        const bool luma = plane == 0;
        // Negative strides (bottom-up frames) are not a valid GL_UNPACK_ROW_LENGTH.
        if (frame->data[plane] == nullptr || frame->linesize[plane] <= 0) return false;
        const int width = luma ? codedWidth : chromaWidth;
        const int height = luma ? codedHeight : chromaHeight;
        GLenum internalFormat;
        GLenum dataFormat;
        GLenum type;
        if (!highDepth) {
            internalFormat = !luma && interleaved ? GL_RG8 : GL_R8;
            dataFormat = !luma && interleaved ? GL_RG : GL_RED;
            type = GL_UNSIGNED_BYTE;
        } else if (norm16_) {
            internalFormat = !luma && interleaved ? GL_RG16 : GL_R16;
            dataFormat = !luma && interleaved ? GL_RG : GL_RED;
            type = GL_UNSIGNED_SHORT;
        } else {
            internalFormat = !luma && interleaved ? GL_RG16UI : GL_R16UI;
            dataFormat = !luma && interleaved ? GL_RG_INTEGER : GL_RED_INTEGER;
            type = GL_UNSIGNED_SHORT;
        }
        // The row length is counted in pixels: 16-bit samples count half, and interleaved chroma
        // stores two samples (U and V) per pixel.
        const int samplesPerPixel = !luma && interleaved ? 2 : 1;
        const int rowUnit = sampleBytes * samplesPerPixel;
        if (frame->linesize[plane] % rowUnit != 0) return false;  // a row length in samples is not exact
        glPixelStorei(GL_UNPACK_ROW_LENGTH, frame->linesize[plane] / rowUnit);
        glActiveTexture(GL_TEXTURE0 + plane);
        glBindTexture(GL_TEXTURE_2D, textures_[plane]);
        if (textureWidths_[plane] != width || textureHeights_[plane] != height) {
            glTexImage2D(GL_TEXTURE_2D, 0, internalFormat, width, height, 0, dataFormat, type, frame->data[plane]);
            textureWidths_[plane] = width;
            textureHeights_[plane] = height;
        } else {
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, dataFormat, type, frame->data[plane]);
        }
    }
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    GLenum error = glGetError();
#if defined(FFMEDIA3_GL_HOST)
    if (error != GL_NO_ERROR) fprintf(stderr, "uploadTextures: gl error 0x%x (format %d, plane layout %d)\n", error, format, textureLayout_);
#else
    (void) error;
#endif
    return error == GL_NO_ERROR;
}

bool GlRenderer::draw(const AVFrame* frame, int rotationDegrees) {
    if (!uploadTextures(frame)) return false;
    const AVPixelFormat format = static_cast<AVPixelFormat>(frame->format);
    const Layout layout = layoutOf(format);
    const bool interleaved = layout == kInterleaved8 || layout == kInterleaved16;
    const bool highDepth = layout == kPlanar16 || layout == kInterleaved16;
    const Program& program = highDepth ? program16_ : program8_;
    int codedWidth = 0;
    int codedHeight = 0;
    if (!codedSize(frame, &codedWidth, &codedHeight)) return false;
    const int chromaWidth = (codedWidth + 1) / 2;
    const int chromaHeight = (codedHeight + 1) / 2;

    glUseProgram(program.id);
    glUniform1i(program.texY, 0);
    glUniform1i(program.texU, 1);
    glUniform1i(program.texV, 2);
    if (highDepth) {
        // Rescales the samples to the nominal bit depth of the frame (see fragmentShader()).
        glUniform1f(program.sampleScale, 65535.0f / static_cast<float>((1 << sampleBits(format)) - 1));
    }

    glUniform1i(program.rotation, ((rotationDegrees % 360) + 360) % 360);

    const float lumaScaleU = static_cast<float>(frame->width) / codedWidth;
    const float lumaScaleV = static_cast<float>(frame->height) / codedHeight;
    glUniform4f(program.lumaTransform, lumaScaleU, lumaScaleV, static_cast<float>(frame->crop_left) / codedWidth,
                static_cast<float>(frame->crop_top) / codedHeight);
    glUniform4f(program.chromaTransform, lumaScaleU, lumaScaleV,
                static_cast<float>(frame->crop_left / 2) / chromaWidth,
                static_cast<float>(frame->crop_top / 2) / chromaHeight);

    const bool fullRange = frame->color_range == AVCOL_RANGE_JPEG || frame->format == AV_PIX_FMT_YUVJ420P;
    float matrix[9];
    // Range constants are expressed in the frame's real sample depth (8-bit frames are sampled
    // as R8/RG8 without rescaling).
    const int bits = highDepth ? sampleBits(format) : 8;
    matrixForFrame(frame, fullRange, bits, matrix);
    // The matrix is laid out row by row (rows = R, G, B; columns = Y, U, V), so ask GL to transpose.
    glUniformMatrix3fv(program.matrix, 1, GL_TRUE, matrix);
    const float bitsMax = static_cast<float>((1 << bits) - 1);
    const float neutral = static_cast<float>(128 << (bits - 8)) / bitsMax;
    const float black = static_cast<float>(16 << (bits - 8)) / bitsMax;
    glUniform3f(program.offset, fullRange ? 0.0f : black, neutral, neutral);
    glUniform4f(program.mode, static_cast<float>(transferOf(frame)), isBt2020(frame) ? 1.0f : 0.0f,
                interleaved ? 1.0f : 0.0f, 0.0f);

    EGLint surfaceWidth = 0;
    EGLint surfaceHeight = 0;
    eglQuerySurface(display_, surface_, EGL_WIDTH, &surfaceWidth);
    eglQuerySurface(display_, surface_, EGL_HEIGHT, &surfaceHeight);
    glViewport(0, 0, surfaceWidth, surfaceHeight);

    glDisable(GL_BLEND);
    glDisable(GL_CULL_FACE);
    glBindBuffer(GL_ARRAY_BUFFER, buffer_);
    glEnableVertexAttribArray(program.position);
    glVertexAttribPointer(program.position, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisableVertexAttribArray(program.position);
    return true;
}

}  // namespace ffmedia3

#else  // no EGL/GLES on this platform

namespace ffmedia3 {

GlRenderer::~GlRenderer() = default;

bool GlRenderer::render(const AVFrame*, void*, int64_t, int) { return false; }

void GlRenderer::release() {}

}  // namespace ffmedia3

#endif  // FFMEDIA3_GL_ENABLED
