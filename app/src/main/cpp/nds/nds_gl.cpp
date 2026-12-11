// See nds_gl.h. The compositor's colour maths are melonDS's own (its GL
// compositor, GPU_OpenGL_shaders.h), as PokeDaisy's pk_nds_gl.cpp carries them.

#include "nds_gl.h"

#ifndef RETRA_NDS_MELONDS

#include <android/native_window.h>

// No melonDS in this build: the DS's frames never go to the GPU.
namespace retra_nds::gl {
Scope::Scope() {}
Scope::~Scope() {}
int setScale(melonDS::NDS&, int, bool) { return 1; }
int scale() { return 1; }
int supported() { return 0; }
void end(melonDS::NDS*) {}
void setWindow(ANativeWindow* window)
{
    if (window) ANativeWindow_release(window);
}
void setWindowEnabled(bool) {}
bool present(melonDS::NDS&, const Layout&) { return false; }
bool readback(melonDS::NDS&, const Layout&, uint32_t*) { return false; }
} // namespace retra_nds::gl

#else

#include <NDS.h>
#include <GPU.h>
#include <GPU3D_OpenGL.h>
#include <GPU3D_Soft.h>
#include <OpenGLSupport.h>

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl32.h>

#include <android/log.h>
#include <android/native_window.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <memory>
#include <mutex>

#define LOG_TAG "RetraDS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using namespace melonDS;

namespace retra_nds::gl {
namespace {

constexpr int W = 256, H = 192;

const char* kVS = R"(#version 300 es
in vec2 aPos;
uniform int uFlip;   // 1: DS row 0 at the top of a window image, 0: at the target's row 0 (a readback)
out vec2 vDs;
void main()
{
    float fy = uFlip != 0 ? 0.5 - 0.5 * aPos.y : 0.5 + 0.5 * aPos.y;
    vDs = vec2((0.5 + 0.5 * aPos.x) * 256.0, fy * 192.0);
    gl_Position = vec4(aPos, 0.0, 1.0);
}
)";

const char* kFS = R"(#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
precision highp usampler2D;

uniform usampler2D uScreen;   // both screens' 2D lines, melonDS's accelerated layout: 3 x 256 + 1 words a line
uniform sampler2D u3D;        // the frame's 3D (B, G, R, A, as melonDS's renderer writes it)
uniform ivec4 u3DView;        // the screen's (0, 0) at (x, y) in it, w x h DS pixels
uniform int u3DScale;
uniform int uRowBase;         // 0: the top screen's lines, 192: the bottom screen's
uniform int uSwap;            // 1: write B, G, R, A (Android ARGB ints on readback)

in vec2 vDs;
out vec4 oColor;

ivec4 Fetch3D(vec2 p)
{
    ivec2 c = ivec2(floor((p + vec2(u3DView.xy)) * float(u3DScale)));
    if (any(lessThan(c, ivec2(0))) || any(greaterThanEqual(c, u3DView.zw * u3DScale))) return ivec4(0);
    return ivec4(texelFetch(u3D, c, 0).bgra * vec4(63.0, 63.0, 63.0, 31.0));
}

ivec4 Brightness(ivec4 pixel, int mode, int evy)
{
    evy = min(evy, 16);
    if (mode == 1) pixel += ((0x3F - pixel) * evy) >> 4;
    else if (mode == 2) pixel -= ((pixel * evy) + 0xF) >> 4;
    return pixel;
}

ivec4 Screen(ivec2 ip, vec2 p, int rowBase)
{
    ivec4 pixel = ivec4(texelFetch(uScreen, ivec2(ip.x, ip.y + rowBase), 0));
    ivec4 mbright = ivec4(texelFetch(uScreen, ivec2(768, ip.y + rowBase), 0));
    int dispmode = mbright.b & 0x3;
    // mbright.a == HOFS bit0..7, mbright.b bit7 == HOFS bit8 (sign)
    float xoff = float(mbright.a - ((mbright.b & 0x80) * 2));

    if (dispmode == 1)
    {
        ivec4 val1 = pixel;
        ivec4 val2 = ivec4(texelFetch(uScreen, ivec2(ip.x + 256, ip.y + rowBase), 0));
        ivec4 val3 = ivec4(texelFetch(uScreen, ivec2(ip.x + 512, ip.y + rowBase), 0));
        int compmode = val3.a & 0xF;
        ivec4 _3dpix = compmode <= 4 ? Fetch3D(vec2(p.x + xoff, p.y)) : ivec4(0);

        if (compmode == 4)
        {
            // 3D on top, blending
            if (_3dpix.a > 0)
            {
                int eva = (_3dpix.a & 0x1F) + 1;
                int evb = 32 - eva;
                val1 = min(((_3dpix * eva) + (val1 * evb) + 0x10) >> 5, 0x3F);
            }
            else
                val1 = val2;
        }
        else if (compmode == 1)
        {
            // 3D on bottom, blending
            if (_3dpix.a > 0)
                val1 = min(((val1 * val3.g) + (_3dpix * val3.b) + 0x8) >> 4, 0x3F);
            else
                val1 = val2;
        }
        else if (compmode <= 3)
        {
            // 3D on top, normal / fade
            if (_3dpix.a > 0)
            {
                int evy = val3.g;
                val1 = _3dpix;
                if (compmode == 2) val1 += (((0x3F - val1) * evy) + 0x8) >> 4;
                else if (compmode == 3) val1 -= ((val1 * evy) + 0x7) >> 4;
            }
            else
                val1 = val2;
        }
        pixel = val1;
    }

    if (dispmode != 0) pixel = Brightness(pixel, mbright.g >> 6, mbright.r & 0x1F);
    return pixel;
}

void main()
{
    ivec2 ip = clamp(ivec2(floor(vDs)), ivec2(0), ivec2(255, 191));
    ivec3 c = Screen(ip, vDs, uRowBase).rgb;
    c = (c << 2) | (c >> 4);
    vec4 color = vec4(vec3(c) / 255.0, 1.0);
    oColor = uSwap != 0 ? color.bgra : color;
}
)";

struct Gl {
    EGLDisplay dpy = EGL_NO_DISPLAY;
    EGLConfig cfg = nullptr;
    EGLContext ctx = EGL_NO_CONTEXT;
    EGLSurface pbuf = EGL_NO_SURFACE;
    EGLSurface winSurf = EGL_NO_SURFACE;
    ANativeWindow* win = nullptr;
    int winW = 0, winH = 0;
    int supported = -1;
    int scale = 1;
    int maxTexture = 4096;
    PFNEGLPRESENTATIONTIMEANDROIDPROC presentationTime = nullptr;

    GLRenderer* renderer = nullptr;   // owned by the NDS's GPU3D
    int shownColor = 0;               // the colour texture the frame now ending shows (recorded at its VBlank)
    GLRenderer::View shownView {};

    GLuint prog = 0, vao = 0, vbo = 0;
    GLuint screenTex = 0;
    GLuint readFbo = 0, readTex = 0;
    int readW = 0, readH = 0;
    GLint uFlip = -1, u3DView = -1, u3DScale = -1, uRowBase = -1, uSwap = -1;

    std::mutex winLock;
    bool winPending = false;
    ANativeWindow* winNext = nullptr;
};

Gl gl;
std::atomic<bool> gWindowEnabled{false};

const char* eglErr()
{
    static char buf[16];
    snprintf(buf, sizeof(buf), "0x%04X", eglGetError());
    return buf;
}

EGLSurface drawSurface() { return gl.winSurf != EGL_NO_SURFACE ? gl.winSurf : gl.pbuf; }

bool hasExtension(const char* name)
{
    GLint n = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &n);
    for (GLint i = 0; i < n; i++) {
        const char* ext = reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, static_cast<GLuint>(i)));
        if (ext && !std::strcmp(ext, name)) return true;
    }
    return false;
}

void destroyContext()
{
    eglMakeCurrent(gl.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (gl.winSurf != EGL_NO_SURFACE) eglDestroySurface(gl.dpy, gl.winSurf);
    if (gl.pbuf != EGL_NO_SURFACE) eglDestroySurface(gl.dpy, gl.pbuf);
    if (gl.ctx != EGL_NO_CONTEXT) eglDestroyContext(gl.dpy, gl.ctx);
    gl.winSurf = EGL_NO_SURFACE;
    gl.pbuf = EGL_NO_SURFACE;
    gl.ctx = EGL_NO_CONTEXT;
    gl.winW = gl.winH = 0;
}

// An OpenGL ES 3 context of our own (a 16 x 16 pbuffer until a window comes):
// 3.2, or 3.0 / 3.1 with OES / EXT_draw_buffers_indexed (melonDS's renderer
// masks its two colour targets apart). Leaves it current on this thread.
bool ensureContext()
{
    if (gl.supported == 0) return false;
    if (gl.ctx != EGL_NO_CONTEXT) {
        if (eglGetCurrentContext() == gl.ctx) return true;
        return eglMakeCurrent(gl.dpy, drawSurface(), drawSurface(), gl.ctx) == EGL_TRUE;
    }
    gl.supported = 0;
    gl.dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (gl.dpy == EGL_NO_DISPLAY || !eglInitialize(gl.dpy, nullptr, nullptr)) {
        LOGE("DS GPU: no EGL display (%s)", eglErr());
        return false;
    }
    const EGLint attrs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLint n = 0;
    if (!eglChooseConfig(gl.dpy, attrs, &gl.cfg, 1, &n) || n < 1) {
        LOGE("DS GPU: no OpenGL ES 3 config (%s)", eglErr());
        return false;
    }
    int minor = 2;
    for (; minor >= 0 && gl.ctx == EGL_NO_CONTEXT; minor--) {
        const EGLint ctxAttrs[] = {EGL_CONTEXT_MAJOR_VERSION_KHR, 3, EGL_CONTEXT_MINOR_VERSION_KHR, minor, EGL_NONE};
        gl.ctx = eglCreateContext(gl.dpy, gl.cfg, EGL_NO_CONTEXT, ctxAttrs);
    }
    const int gotMinor = minor + 1;
    if (gl.ctx == EGL_NO_CONTEXT) {
        LOGI("DS GPU: no OpenGL ES 3 context (%s); 3D stays on the CPU", eglErr());
        return false;
    }
    const EGLint pbAttrs[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
    gl.pbuf = eglCreatePbufferSurface(gl.dpy, gl.cfg, pbAttrs);
    if (gl.pbuf == EGL_NO_SURFACE || !eglMakeCurrent(gl.dpy, gl.pbuf, gl.pbuf, gl.ctx)) {
        LOGE("DS GPU: no pbuffer (%s)", eglErr());
        destroyContext();
        return false;
    }
    // ES 3.2 has glColorMaski; before it, the extension's. Only a name the
    // driver reports is looked up (eglGetProcAddress can hand out stubs).
    OpenGL::ColorMaski = nullptr;
    const char* names[] = {"glColorMaski", "glColorMaskiOES", "glColorMaskiEXT"};
    const char* exts[] = {nullptr, "GL_OES_draw_buffers_indexed", "GL_EXT_draw_buffers_indexed"};
    for (int i = 0; i < 3 && !OpenGL::ColorMaski; i++) {
        if (i == 0 ? gotMinor < 2 : !hasExtension(exts[i])) continue;
        OpenGL::ColorMaski = reinterpret_cast<PFNGLCOLORMASKIPROC>(eglGetProcAddress(names[i]));
    }
    if (!OpenGL::ColorMaski) {
        LOGI("DS GPU: OpenGL ES %s without draw_buffers_indexed; 3D stays on the CPU",
             reinterpret_cast<const char*>(glGetString(GL_VERSION)));
        destroyContext();
        return false;
    }
    gl.presentationTime = reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(
        eglGetProcAddress("eglPresentationTimeANDROID"));
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &gl.maxTexture);
    LOGI("DS GPU context: %s, %s (textures up to %d)", reinterpret_cast<const char*>(glGetString(GL_VERSION)),
         reinterpret_cast<const char*>(glGetString(GL_RENDERER)), gl.maxTexture);
    gl.supported = 1;
    return true;
}

GLuint compile(GLenum type, const char* src)
{
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        LOGE("DS compositor shader: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

bool ensureCompositor()
{
    if (gl.prog) return true;
    GLuint vs = compile(GL_VERTEX_SHADER, kVS);
    GLuint fs = compile(GL_FRAGMENT_SHADER, kFS);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return false;
    }
    gl.prog = glCreateProgram();
    glAttachShader(gl.prog, vs);
    glAttachShader(gl.prog, fs);
    glBindAttribLocation(gl.prog, 0, "aPos");
    glLinkProgram(gl.prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(gl.prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetProgramInfoLog(gl.prog, sizeof(log), nullptr, log);
        LOGE("DS compositor link: %s", log);
        glDeleteProgram(gl.prog);
        gl.prog = 0;
        return false;
    }
    glUseProgram(gl.prog);
    glUniform1i(glGetUniformLocation(gl.prog, "uScreen"), 0);
    glUniform1i(glGetUniformLocation(gl.prog, "u3D"), 1);
    gl.uFlip = glGetUniformLocation(gl.prog, "uFlip");
    gl.u3DView = glGetUniformLocation(gl.prog, "u3DView");
    gl.u3DScale = glGetUniformLocation(gl.prog, "u3DScale");
    gl.uRowBase = glGetUniformLocation(gl.prog, "uRowBase");
    gl.uSwap = glGetUniformLocation(gl.prog, "uSwap");

    const float quad[] = {-1, -1, 1, -1, -1, 1, 1, 1};
    glGenVertexArrays(1, &gl.vao);
    glBindVertexArray(gl.vao);
    glGenBuffers(1, &gl.vbo);
    glBindBuffer(GL_ARRAY_BUFFER, gl.vbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
    glBindVertexArray(0);

    glGenTextures(1, &gl.screenTex);
    glBindTexture(GL_TEXTURE_2D, gl.screenTex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8UI, 256 * 3 + 1, 192 * 2, 0, GL_RGBA_INTEGER, GL_UNSIGNED_BYTE, nullptr);
    glBindTexture(GL_TEXTURE_2D, 0);
    return true;
}

void dropCompositor()
{
    if (gl.prog) glDeleteProgram(gl.prog);
    if (gl.vao) glDeleteVertexArrays(1, &gl.vao);
    if (gl.vbo) glDeleteBuffers(1, &gl.vbo);
    if (gl.screenTex) glDeleteTextures(1, &gl.screenTex);
    if (gl.readTex) glDeleteTextures(1, &gl.readTex);
    if (gl.readFbo) glDeleteFramebuffers(1, &gl.readFbo);
    gl.prog = gl.vao = gl.vbo = gl.screenTex = gl.readTex = gl.readFbo = 0;
    gl.readW = gl.readH = 0;
}

void dropWindowSurface()
{
    if (gl.winSurf == EGL_NO_SURFACE) return;
    if (eglGetCurrentContext() == gl.ctx) eglMakeCurrent(gl.dpy, gl.pbuf, gl.pbuf, gl.ctx);
    eglDestroySurface(gl.dpy, gl.winSurf);
    gl.winSurf = EGL_NO_SURFACE;
    gl.winW = gl.winH = 0;
}

// A window handed over by setWindow: the old one's surface goes, the new one's comes.
void takeWindow()
{
    ANativeWindow* next;
    {
        std::lock_guard<std::mutex> l(gl.winLock);
        if (!gl.winPending) return;
        gl.winPending = false;
        next = gl.winNext;
        gl.winNext = nullptr;
    }
    dropWindowSurface();
    if (gl.win) ANativeWindow_release(gl.win);
    gl.win = next;
    if (!gl.win || gl.ctx == EGL_NO_CONTEXT) return;
    gl.winSurf = eglCreateWindowSurface(gl.dpy, gl.cfg, gl.win, nullptr);
    if (gl.winSurf == EGL_NO_SURFACE) {
        LOGE("DS GPU: eglCreateWindowSurface %s", eglErr());
        return;
    }
    if (!eglMakeCurrent(gl.dpy, gl.winSurf, gl.winSurf, gl.ctx)) {
        LOGE("DS GPU: eglMakeCurrent(window) %s", eglErr());
        dropWindowSurface();
        return;
    }
    // Never wait on the window: the SurfaceTexture keeps only the newest frame.
    eglSwapInterval(gl.dpy, 0);
    LOGI("DS GPU: frames go straight to the game view");
}

void onBlit(const GPU&, GLRenderer& renderer, void*)
{
    // At this frame's VBlank: its 3D is the colour texture drawn last (the
    // next frame's is drawn at line 215, before the frame is done).
    gl.shownColor = renderer.GetCurrentColor();
    gl.shownView = renderer.GetView(gl.shownColor);
}

int64_t nowNanos()
{
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return static_cast<int64_t>(t.tv_sec) * 1000000000LL + t.tv_nsec;
}

// Binds the compositor with this frame's 2D lines and 3D. False when the frame
// has no picture yet.
bool bindFrame(NDS& nds)
{
    if (!gl.renderer || !gl.prog) return false;
    GPU& gpu = nds.GPU;
    const int fb = gpu.FrontBuffer;
    if (!gpu.Framebuffer[fb][0] || !gpu.Framebuffer[fb][1]) return false;

    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_BLEND);
    glDisable(GL_SCISSOR_TEST);
    glColorMaski(0, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glUseProgram(gl.prog);
    glBindVertexArray(gl.vao);

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, gl.screenTex);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 256 * 3 + 1, 192, GL_RGBA_INTEGER, GL_UNSIGNED_BYTE,
                    gpu.Framebuffer[fb][0].get());
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 192, 256 * 3 + 1, 192, GL_RGBA_INTEGER, GL_UNSIGNED_BYTE,
                    gpu.Framebuffer[fb][1].get());
    const GLRenderer::View& v = gl.shownView;
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, gl.renderer->GetColorTexture(gl.shownColor));
    glUniform4i(gl.u3DView, v.OffX, v.OffY, v.ViewW, v.ViewH);
    glUniform1i(gl.u3DScale, std::max(1, v.Scale));
    return true;
}

// Draws the layout into the bound framebuffer, [height] tall. [window]: DS row
// 0 at the image's top (the SurfaceTexture); otherwise at the target's row 0.
void drawLayout(const Layout& layout, bool window, bool swapChannels)
{
    glViewport(0, 0, layout.width, layout.height);
    glClearColor(0.f, 0.f, 0.f, 1.f);
    glClear(GL_COLOR_BUFFER_BIT);
    glUniform1i(gl.uFlip, window ? 1 : 0);
    glUniform1i(gl.uSwap, swapChannels ? 1 : 0);
    const Rect* rects[2] = {&layout.top, &layout.bottom};
    for (int screen = 0; screen < 2; ++screen) {
        const Rect& r = *rects[screen];
        if (r.w <= 0 || r.h <= 0) continue;
        const int y = window ? layout.height - (r.y + r.h) : r.y;
        glViewport(r.x, y, r.w, r.h);
        glUniform1i(gl.uRowBase, screen == 0 ? 0 : 192);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
}

void unbind()
{
    glBindVertexArray(0);
    glUseProgram(0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glActiveTexture(GL_TEXTURE0);
}

} // namespace

Scope::Scope()
{
    if (gl.ctx == EGL_NO_CONTEXT) return;
    if (eglGetCurrentContext() == gl.ctx) {
        ok_ = true;
        return;
    }
    ok_ = eglMakeCurrent(gl.dpy, drawSurface(), drawSurface(), gl.ctx) == EGL_TRUE;
    owned_ = ok_;
    if (!ok_) LOGE("DS GPU: eglMakeCurrent %s", eglErr());
}

Scope::~Scope()
{
    if (owned_) eglMakeCurrent(gl.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
}

int setScale(NDS& nds, int scale, bool threaded3D)
{
    scale = std::clamp(scale, 1, 4);
    if (scale < 2) {
        if (gl.renderer) {
            Scope s;
            nds.GPU.SetRenderer3D(std::make_unique<SoftRenderer>());
            gl.renderer = nullptr;
            LOGI("DS 3D on the CPU");
        }
        static_cast<SoftRenderer&>(nds.GPU.GetRenderer3D()).SetThreaded(threaded3D, nds.GPU);
        gl.scale = 1;
        return 1;
    }
    const bool hadContext = gl.ctx != EGL_NO_CONTEXT;
    const bool wasCurrent = hadContext && eglGetCurrentContext() == gl.ctx;
    if (!ensureContext() || !ensureCompositor()) {
        if (gl.ctx != EGL_NO_CONTEXT && !wasCurrent) eglMakeCurrent(gl.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        return setScale(nds, 1, threaded3D);
    }
    int result = scale;
    if (!gl.renderer) {
        std::unique_ptr<GLRenderer> r = GLRenderer::New();
        if (!r) {
            LOGE("DS GPU: melonDS's OpenGL renderer did not start; 3D stays on the CPU");
            gl.supported = 0;
            result = 0;
        } else {
            r->SetRenderSettings(false, scale);
            r->BlitHook = onBlit;
            gl.renderer = r.get();
            nds.GPU.SetRenderer3D(std::move(r));
            LOGI("DS 3D on the GPU at %dx", scale);
        }
    } else {
        gl.renderer->SetRenderSettings(false, scale);
    }
    if (result) {
        gl.scale = scale;
        gl.shownColor = 0;
        gl.shownView = GLRenderer::View();
    }
    if (!wasCurrent) eglMakeCurrent(gl.dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    return result ? scale : setScale(nds, 1, threaded3D);
}

int scale() { return gl.renderer ? gl.scale : 1; }

int supported() { return gl.supported; }

void end(NDS* nds)
{
    if (gl.ctx == EGL_NO_CONTEXT) return;
    const bool current = eglGetCurrentContext() == gl.ctx ||
        eglMakeCurrent(gl.dpy, drawSurface(), drawSurface(), gl.ctx) == EGL_TRUE;
    if (nds && gl.renderer) {
        // The OpenGL renderer frees its GL objects in its destructor.
        nds->GPU.SetRenderer3D(std::make_unique<SoftRenderer>());
    }
    gl.renderer = nullptr;
    if (current) dropCompositor();
    gl.prog = 0;
    dropWindowSurface();
    if (gl.win) {
        // Kept for the next game: the view's SurfaceTexture outlives the game.
        std::lock_guard<std::mutex> l(gl.winLock);
        if (!gl.winPending) {
            gl.winNext = gl.win;
            gl.winPending = true;
        } else {
            ANativeWindow_release(gl.win);
        }
        gl.win = nullptr;
    }
    destroyContext();
    gl.scale = 1;
    gl.supported = -1;   // the next game tries again
}

void setWindow(ANativeWindow* window)
{
    std::lock_guard<std::mutex> l(gl.winLock);
    if (gl.winNext) ANativeWindow_release(gl.winNext);
    gl.winNext = window;
    gl.winPending = true;
}

void setWindowEnabled(bool enabled) { gWindowEnabled.store(enabled, std::memory_order_release); }

bool present(NDS& nds, const Layout& layout)
{
    takeWindow();
    if (gl.winSurf == EGL_NO_SURFACE || !gWindowEnabled.load(std::memory_order_acquire)) return false;
    if (layout.width <= 0 || layout.height <= 0) return false;
    if (layout.width > gl.maxTexture || layout.height > gl.maxTexture) return false;
    if (eglGetCurrentSurface(EGL_DRAW) != gl.winSurf &&
        !eglMakeCurrent(gl.dpy, gl.winSurf, gl.winSurf, gl.ctx)) {
        dropWindowSurface();
        return false;
    }
    if (gl.winW != layout.width || gl.winH != layout.height) {
        // The next buffer the window hands out has the new size.
        gl.winW = layout.width;
        gl.winH = layout.height;
        ANativeWindow_setBuffersGeometry(gl.win, layout.width, layout.height, WINDOW_FORMAT_RGBA_8888);
    }
    if (!bindFrame(nds)) {
        unbind();
        return false;
    }
    EGLint sw = 0, sh = 0;
    eglQuerySurface(gl.dpy, gl.winSurf, EGL_WIDTH, &sw);
    eglQuerySurface(gl.dpy, gl.winSurf, EGL_HEIGHT, &sh);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (sw != layout.width || sh != layout.height) {
        // This buffer is still the old size: draw the layout scaled into it.
        Layout fit = layout;
        const float fx = static_cast<float>(sw) / layout.width;
        const float fy = static_cast<float>(sh) / layout.height;
        fit.width = sw;
        fit.height = sh;
        for (Rect* r : {&fit.top, &fit.bottom}) {
            r->x = static_cast<int>(r->x * fx);
            r->y = static_cast<int>(r->y * fy);
            r->w = static_cast<int>(r->w * fx);
            r->h = static_cast<int>(r->h * fy);
        }
        drawLayout(fit, true, false);
    } else {
        drawLayout(layout, true, false);
    }
    unbind();
    if (gl.presentationTime) gl.presentationTime(gl.dpy, gl.winSurf, nowNanos());
    if (!eglSwapBuffers(gl.dpy, gl.winSurf)) {
        // The SurfaceTexture went (the view's context was replaced); its
        // successor comes through setWindow.
        LOGI("DS GPU: eglSwapBuffers %s - window dropped", eglErr());
        dropWindowSurface();
        return false;
    }
    return true;
}

bool readback(NDS& nds, const Layout& layout, uint32_t* out)
{
    if (!out || layout.width <= 0 || layout.height <= 0) return false;
    if (layout.width > gl.maxTexture || layout.height > gl.maxTexture) return false;
    if (!bindFrame(nds)) {
        unbind();
        return false;
    }
    if (!gl.readFbo || gl.readW != layout.width || gl.readH != layout.height) {
        if (!gl.readFbo) {
            glGenFramebuffers(1, &gl.readFbo);
            glGenTextures(1, &gl.readTex);
        }
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, gl.readTex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, layout.width, layout.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glBindTexture(GL_TEXTURE_2D, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindFramebuffer(GL_FRAMEBUFFER, gl.readFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gl.readTex, 0);
        gl.readW = layout.width;
        gl.readH = layout.height;
    }
    glBindFramebuffer(GL_FRAMEBUFFER, gl.readFbo);
    drawLayout(layout, false, true);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glReadPixels(0, 0, layout.width, layout.height, GL_RGBA, GL_UNSIGNED_BYTE, out);
    unbind();
    return glGetError() == GL_NO_ERROR;
}

} // namespace retra_nds::gl

#endif // RETRA_NDS_MELONDS
