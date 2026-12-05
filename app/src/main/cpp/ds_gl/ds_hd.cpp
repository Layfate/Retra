// See ds_hd.h.

#include "ds_hd.h"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#include <cstring>

#include "ds_gles_shim_api.h"

namespace retra_ds_hd {

namespace {

EGLDisplay gDisplay = EGL_NO_DISPLAY;
EGLContext gContext = EGL_NO_CONTEXT;
EGLSurface gSurface = EGL_NO_SURFACE;
bool gTriedContext = false;
bool gReady = false;

GLuint gProgram = 0;
GLuint gVertexArray = 0;
GLuint gVertexBuffer = 0;
GLuint gFramebuffer = 0;
GLuint gFrameTexture = 0;
int gFrameWidth = 0;
int gFrameHeight = 0;

const char* const kComposeVs = R"(#version 300 es
in vec2 aPosition;
in vec2 aTexcoord;
out vec2 vTexcoord;
void main() {
    vTexcoord = aTexcoord;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
)";

// melonDS's output already holds the bytes in Android's ARGB order (blue in
// the red channel); force opaque alpha and keep the rest as it is.
const char* const kComposeFs = R"(#version 300 es
precision mediump float;
uniform sampler2D uScreens;
in vec2 vTexcoord;
out vec4 oColor;
void main() {
    oColor = vec4(texture(uScreens, vTexcoord).rgb, 1.0);
}
)";

void logError(const char* what) {
    __android_log_print(ANDROID_LOG_WARN, "RetraDS", "HD renderer unavailable: %s (EGL 0x%x)", what, eglGetError());
}

GLuint compile(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint status = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &status);
    if (status != GL_TRUE) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        __android_log_print(ANDROID_LOG_ERROR, "RetraDS", "HD compose shader: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

bool buildComposePass() {
    const GLuint vs = compile(GL_VERTEX_SHADER, kComposeVs);
    const GLuint fs = compile(GL_FRAGMENT_SHADER, kComposeFs);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return false;
    }
    gProgram = glCreateProgram();
    glBindAttribLocation(gProgram, 0, "aPosition");
    glBindAttribLocation(gProgram, 1, "aTexcoord");
    glAttachShader(gProgram, vs);
    glAttachShader(gProgram, fs);
    glLinkProgram(gProgram);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint linked = GL_FALSE;
    glGetProgramiv(gProgram, GL_LINK_STATUS, &linked);
    if (linked != GL_TRUE) {
        glDeleteProgram(gProgram);
        gProgram = 0;
        return false;
    }
    glUseProgram(gProgram);
    glUniform1i(glGetUniformLocation(gProgram, "uScreens"), 0);

    glGenVertexArrays(1, &gVertexArray);
    glGenBuffers(1, &gVertexBuffer);
    glBindVertexArray(gVertexArray);
    glBindBuffer(GL_ARRAY_BUFFER, gVertexBuffer);
    glBufferData(GL_ARRAY_BUFFER, sizeof(float) * 4 * 12, nullptr, GL_DYNAMIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(float) * 4, reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(float) * 4, reinterpret_cast<void*>(sizeof(float) * 2));
    glBindVertexArray(0);

    glGenFramebuffers(1, &gFramebuffer);
    glGenTextures(1, &gFrameTexture);
    gFrameWidth = gFrameHeight = 0;
    return true;
}

void destroyComposePass() {
    if (gFrameTexture) glDeleteTextures(1, &gFrameTexture);
    if (gFramebuffer) glDeleteFramebuffers(1, &gFramebuffer);
    if (gVertexBuffer) glDeleteBuffers(1, &gVertexBuffer);
    if (gVertexArray) glDeleteVertexArrays(1, &gVertexArray);
    if (gProgram) glDeleteProgram(gProgram);
    gFrameTexture = gFramebuffer = gVertexBuffer = gVertexArray = gProgram = 0;
    gFrameWidth = gFrameHeight = 0;
}

bool resizeTarget(int width, int height) {
    if (width == gFrameWidth && height == gFrameHeight) return true;
    glBindTexture(GL_TEXTURE_2D, gFrameTexture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindFramebuffer(GL_FRAMEBUFFER, gFramebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gFrameTexture, 0);
    const GLenum attachment = GL_COLOR_ATTACHMENT0;
    glDrawBuffers(1, &attachment);
    const bool complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    gFrameWidth = complete ? width : 0;
    gFrameHeight = complete ? height : 0;
    return complete;
}

// Six vertices (two triangles) mapping `rect` of the frame to rows
// [v0, v1] of the screens texture. Frame row 0 is read back first, so the
// rect's top edge goes to the low NDC y.
float* putQuad(float* out, const Rect& rect, int width, int height, float v0, float v1) {
    const float x0 = 2.0f * rect.x / width - 1.0f;
    const float x1 = 2.0f * (rect.x + rect.w) / width - 1.0f;
    const float y0 = 2.0f * rect.y / height - 1.0f;
    const float y1 = 2.0f * (rect.y + rect.h) / height - 1.0f;
    const float corners[6][4] = {
        {x0, y0, 0.0f, v0}, {x1, y0, 1.0f, v0}, {x1, y1, 1.0f, v1},
        {x0, y0, 0.0f, v0}, {x1, y1, 1.0f, v1}, {x0, y1, 0.0f, v1},
    };
    std::memcpy(out, corners, sizeof(corners));
    return out + 24;
}

// Pipelined readback: two pixel-pack buffers, each filled by glReadPixels and
// guarded by a fence. The emulation thread reads a buffer only after the GPU
// has finished writing it.
struct ReadSlot {
    GLuint buffer = 0;
    GLsizeiptr capacity = 0;
    GLsync fence = nullptr;
    int width = 0;
    int height = 0;
    bool queued = false;
};
constexpr int kSlotCount = 2;
ReadSlot gSlots[kSlotCount];
int gNewest = -1;

void releaseSlot(ReadSlot& slot) {
    if (slot.fence) glDeleteSync(slot.fence);
    slot.fence = nullptr;
    slot.queued = false;
}

void destroySlots() {
    for (ReadSlot& slot : gSlots) {
        releaseSlot(slot);
        if (slot.buffer) glDeleteBuffers(1, &slot.buffer);
        slot = ReadSlot{};
    }
    gNewest = -1;
}

bool readSlot(ReadSlot& slot, uint32_t* destination, int width, int height) {
    if (!slot.queued || !destination || slot.width != width || slot.height != height) return false;
    // Normally already signalled; the timeout only bounds a hung driver.
    glClientWaitSync(slot.fence, GL_SYNC_FLUSH_COMMANDS_BIT, 100000000ull);
    releaseSlot(slot);
    const GLsizeiptr bytes = static_cast<GLsizeiptr>(width) * height * 4;
    glBindBuffer(GL_PIXEL_PACK_BUFFER, slot.buffer);
    const void* pixels = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, bytes, GL_MAP_READ_BIT);
    bool ok = false;
    if (pixels) {
        std::memcpy(destination, pixels, static_cast<size_t>(bytes));
        ok = true;
    }
    glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    return ok;
}

} // namespace

bool contextReady() { return gReady; }

bool ensureContext() {
    if (gReady) return true;
    if (gTriedContext) return false;
    gTriedContext = true;

    gDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (gDisplay == EGL_NO_DISPLAY || !eglInitialize(gDisplay, nullptr, nullptr)) {
        logError("no EGL display");
        gDisplay = EGL_NO_DISPLAY;
        return false;
    }
    const EGLint configAttributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLConfig config = nullptr;
    EGLint configCount = 0;
    if (!eglChooseConfig(gDisplay, configAttributes, &config, 1, &configCount) || configCount < 1) {
        logError("no OpenGL ES 3 config");
        destroyContext();
        return false;
    }
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    gContext = eglCreateContext(gDisplay, config, EGL_NO_CONTEXT, contextAttributes);
    const EGLint surfaceAttributes[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    gSurface = gContext != EGL_NO_CONTEXT ? eglCreatePbufferSurface(gDisplay, config, surfaceAttributes) : EGL_NO_SURFACE;
    if (gContext == EGL_NO_CONTEXT || gSurface == EGL_NO_SURFACE ||
        !eglMakeCurrent(gDisplay, gSurface, gSurface, gContext)) {
        logError("could not create an OpenGL ES 3 context");
        destroyContext();
        return false;
    }

    const char* version = reinterpret_cast<const char*>(glGetString(GL_VERSION));
    const char* renderer = reinterpret_cast<const char*>(glGetString(GL_RENDERER));
    __android_log_print(ANDROID_LOG_INFO, "RetraDS", "HD renderer context: %s on %s",
                        version ? version : "?", renderer ? renderer : "?");

    const bool ok = retra_gl::InitShim() && buildComposePass();
    eglMakeCurrent(gDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (!ok) {
        destroyContext();
        return false;
    }
    gReady = true;
    return true;
}

void destroyContext() {
    if (gDisplay != EGL_NO_DISPLAY && gContext != EGL_NO_CONTEXT && gSurface != EGL_NO_SURFACE &&
        eglMakeCurrent(gDisplay, gSurface, gSurface, gContext)) {
        destroySlots();
        destroyComposePass();
        eglMakeCurrent(gDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    if (gSurface != EGL_NO_SURFACE) eglDestroySurface(gDisplay, gSurface);
    if (gContext != EGL_NO_CONTEXT) eglDestroyContext(gDisplay, gContext);
    gSurface = EGL_NO_SURFACE;
    gContext = EGL_NO_CONTEXT;
    // A device that could not create the context is not retried; one whose
    // working context was torn down may build a new one.
    if (gReady) gTriedContext = false;
    gReady = false;
    // gDisplay stays initialised: eglTerminate would affect other EGL users in
    // the process, such as the gameplay GLSurfaceView.
}

Scope::Scope() {
    if (!gReady) return;
    if (eglGetCurrentContext() == gContext) {
        ok_ = true;
        return;
    }
    ok_ = eglMakeCurrent(gDisplay, gSurface, gSurface, gContext) == EGL_TRUE;
    owner_ = ok_;
    if (!ok_) logError("eglMakeCurrent failed");
}

Scope::~Scope() {
    if (owner_) eglMakeCurrent(gDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
}

bool compose(int width, int height, int scale, const Rect& top, const Rect& bottom) {
    if (!gReady || width <= 0 || height <= 0 || scale <= 0) return false;
    // resizeTarget binds our frame texture on the active unit: keep the
    // caller's screens texture (unit 0) and put it back afterwards.
    glActiveTexture(GL_TEXTURE0);
    GLint screens = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &screens);
    const bool resized = resizeTarget(width, height);
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(screens));
    if (!resized) return false;

    // The bound texture is melonDS's output: 256*s x 386*s with the screens
    // 2*s rows apart.
    const float rows = 386.0f;
    float vertices[48];
    float* cursor = vertices;
    int count = 0;
    if (top.w > 0 && top.h > 0) {
        cursor = putQuad(cursor, top, width, height, 0.0f, 192.0f / rows);
        count += 6;
    }
    if (bottom.w > 0 && bottom.h > 0) {
        cursor = putQuad(cursor, bottom, width, height, 194.0f / rows, 1.0f);
        count += 6;
    }

    // Ignore errors left by melonDS's frame (bounded: a lost context keeps reporting one).
    for (int i = 0; i < 32 && glGetError() != GL_NO_ERROR; ++i) {}
    glBindFramebuffer(GL_FRAMEBUFFER, gFramebuffer);
    glViewport(0, 0, width, height);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_BLEND);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);

    if (count > 0) {
        glUseProgram(gProgram);
        glBindVertexArray(gVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, gVertexBuffer);
        glBufferSubData(GL_ARRAY_BUFFER, 0, sizeof(float) * 4 * count, vertices);
        glDrawArrays(GL_TRIANGLES, 0, count);
        glBindVertexArray(0);
    }

    // Read back into a pixel buffer object: glReadPixels returns at once and
    // the copy happens on the GPU, so the emulation thread never stalls on a
    // synchronous readback (the old path waited for the whole 3D frame).
    const int slotIndex = gNewest < 0 ? 0 : (gNewest + 1) % kSlotCount;
    ReadSlot& slot = gSlots[slotIndex];
    releaseSlot(slot);
    const GLsizeiptr bytes = static_cast<GLsizeiptr>(width) * height * 4;
    if (!slot.buffer) glGenBuffers(1, &slot.buffer);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, slot.buffer);
    if (slot.capacity < bytes) {
        glBufferData(GL_PIXEL_PACK_BUFFER, bytes, nullptr, GL_STREAM_READ);
        slot.capacity = bytes;
    }
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glReadBuffer(GL_COLOR_ATTACHMENT0);
    glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (glGetError() != GL_NO_ERROR) return false;
    slot.fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    // Start the GPU now instead of when the context is released.
    glFlush();
    slot.width = width;
    slot.height = height;
    slot.queued = slot.fence != nullptr;
    if (slot.queued) gNewest = slotIndex;
    return slot.queued;
}

bool readLatest(uint32_t* destination, int width, int height) {
    if (!gReady || gNewest < 0) return false;
    // Anything older than the newest frame is stale now.
    for (int i = 0; i < kSlotCount; ++i) {
        if (i != gNewest) releaseSlot(gSlots[i]);
    }
    return readSlot(gSlots[gNewest], destination, width, height);
}

bool readPrevious(uint32_t* destination, int width, int height) {
    if (!gReady || gNewest < 0) return false;
    const int previous = (gNewest + kSlotCount - 1) % kSlotCount;
    return readSlot(gSlots[previous], destination, width, height);
}

void dropQueued() {
    if (!gReady) return;
    for (ReadSlot& slot : gSlots) releaseSlot(slot);
    gNewest = -1;
}

} // namespace retra_ds_hd
