// Desktop OpenGL entry points used by melonDS's renderer, implemented on
// OpenGL ES 3.0 (+ indexed colour masks). See retra_gles_shim.h.
//
// This file deliberately includes only the plain ES headers so the calls
// below reach the real driver functions, not the shim macros.

#include "ds_gles_shim_api.h"

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <unordered_set>
#include <vector>

namespace retra_gl {

namespace {

constexpr GLenum kBgra = 0x80E1;
constexpr GLenum kUnsignedShort1555Rev = 0x8366;
constexpr GLenum kReadOnly = 0x88B8;
constexpr GLenum kWriteOnly = 0x88B9;

using ColorMaskiFn = void (*)(GLuint, GLboolean, GLboolean, GLboolean, GLboolean);
ColorMaskiFn gColorMaski = nullptr;

// Pixel-pack buffers that received a BGRA read (done as RGBA): swizzled on map.
std::unordered_set<GLuint> gBgraPackBuffers;

struct EmulatedMap {
    bool active = false;
    bool write = false;
    std::vector<uint8_t> data;
};
EmulatedMap gPackMap;     // GL_PIXEL_PACK_BUFFER, read
EmulatedMap gUniformMap;  // GL_UNIFORM_BUFFER (and any other target), write

GLuint boundBuffer(GLenum target) {
    GLenum binding = 0;
    switch (target) {
        case GL_PIXEL_PACK_BUFFER: binding = GL_PIXEL_PACK_BUFFER_BINDING; break;
        case GL_PIXEL_UNPACK_BUFFER: binding = GL_PIXEL_UNPACK_BUFFER_BINDING; break;
        case GL_UNIFORM_BUFFER: binding = GL_UNIFORM_BUFFER_BINDING; break;
        case GL_ARRAY_BUFFER: binding = GL_ARRAY_BUFFER_BINDING; break;
        case GL_ELEMENT_ARRAY_BUFFER: binding = GL_ELEMENT_ARRAY_BUFFER_BINDING; break;
        default: return 0;
    }
    GLint id = 0;
    glGetIntegerv(binding, &id);
    return static_cast<GLuint>(id);
}

GLint bufferSize(GLenum target) {
    GLint size = 0;
    glGetBufferParameteriv(target, GL_BUFFER_SIZE, &size);
    return size;
}

void swapRedBlue(uint8_t* pixels, size_t count) {
    for (size_t i = 0; i < count; ++i) std::swap(pixels[i * 4], pixels[i * 4 + 2]);
}

// Desktop GL_UNSIGNED_SHORT_1_5_5_5_REV (A1 B5 G5 R5, red in the low bits, the
// DS palette layout) -> ES GL_UNSIGNED_SHORT_5_5_5_1 (R5 G5 B5 A1). Same
// internal format and normalised values as the desktop upload.
void convert1555Rev(const void* source, size_t count, std::vector<uint16_t>& out) {
    out.resize(count);
    const auto* in = static_cast<const uint16_t*>(source);
    for (size_t i = 0; i < count; ++i) {
        const uint16_t v = in[i];
        const uint16_t r = v & 0x1F;
        const uint16_t g = (v >> 5) & 0x1F;
        const uint16_t b = (v >> 10) & 0x1F;
        const uint16_t a = (v >> 15) & 0x1;
        out[i] = static_cast<uint16_t>((r << 11) | (g << 6) | (b << 1) | a);
    }
}

} // namespace

bool InitShim() {
    gBgraPackBuffers.clear();
    gPackMap = {};
    gUniformMap = {};
    gColorMaski = nullptr;
    // ES 3.2 core, else GL_EXT_draw_buffers_indexed / GL_OES_draw_buffers_indexed.
    // eglGetProcAddress may return a do-nothing stub for an unsupported
    // function, so only ask for the name the driver says it supports.
    GLint major = 0, minor = 0;
    glGetIntegerv(GL_MAJOR_VERSION, &major);
    glGetIntegerv(GL_MINOR_VERSION, &minor);
    const char* entryPoint = nullptr;
    if (major > 3 || (major == 3 && minor >= 2)) {
        entryPoint = "glColorMaski";
    } else {
        GLint extensions = 0;
        glGetIntegerv(GL_NUM_EXTENSIONS, &extensions);
        for (GLint i = 0; i < extensions && !entryPoint; ++i) {
            const char* name = reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, static_cast<GLuint>(i)));
            if (!name) continue;
            if (std::strcmp(name, "GL_EXT_draw_buffers_indexed") == 0) entryPoint = "glColorMaskiEXT";
            else if (std::strcmp(name, "GL_OES_draw_buffers_indexed") == 0) entryPoint = "glColorMaskiOES";
        }
    }
    if (entryPoint) gColorMaski = reinterpret_cast<ColorMaskiFn>(eglGetProcAddress(entryPoint));
    if (!gColorMaski) {
        __android_log_print(ANDROID_LOG_WARN, "RetraDS", "HD renderer: no indexed colour masks on this GPU");
        return false;
    }
    return true;
}

void DepthRange(double nearValue, double farValue) {
    glDepthRangef(static_cast<GLfloat>(nearValue), static_cast<GLfloat>(farValue));
}

void ClearDepth(double depth) { glClearDepthf(static_cast<GLfloat>(depth)); }

void DrawBuffer(GLenum buffer) { glDrawBuffers(1, &buffer); }

void* MapBuffer(GLenum target, GLenum access) {
    const GLint size = bufferSize(target);
    if (size <= 0) return nullptr;

    if (access == kReadOnly) {
        // Copy out at once (swizzling BGRA reads) and unmap, so the caller's
        // later glUnmapBuffer has nothing left to do.
        void* mapped = glMapBufferRange(target, 0, size, GL_MAP_READ_BIT);
        if (!mapped) return nullptr;
        gPackMap.data.resize(static_cast<size_t>(size));
        std::memcpy(gPackMap.data.data(), mapped, static_cast<size_t>(size));
        ::glUnmapBuffer(target);
        if (target == GL_PIXEL_PACK_BUFFER && gBgraPackBuffers.count(boundBuffer(target))) {
            swapRedBlue(gPackMap.data.data(), static_cast<size_t>(size) / 4);
        }
        gPackMap.active = true;
        gPackMap.write = false;
        return gPackMap.data.data();
    }

    // Write mapping: hand out a CPU copy and upload it on unmap. melonDS
    // rewrites the whole uniform block each frame, so nothing is read back.
    gUniformMap.data.assign(static_cast<size_t>(size), 0);
    gUniformMap.active = true;
    gUniformMap.write = true;
    (void)kWriteOnly;
    return gUniformMap.data.data();
}

GLboolean UnmapBuffer(GLenum target) {
    if (gUniformMap.active && gUniformMap.write && target != GL_PIXEL_PACK_BUFFER) {
        glBufferSubData(target, 0, static_cast<GLsizeiptr>(gUniformMap.data.size()), gUniformMap.data.data());
        gUniformMap.active = false;
        return GL_TRUE;
    }
    if (gPackMap.active) {
        gPackMap.active = false;
        return GL_TRUE;
    }
    return ::glUnmapBuffer(target);
}

void ReadPixels(GLint x, GLint y, GLsizei width, GLsizei height, GLenum format, GLenum type, void* pixels) {
    if (format != kBgra) {
        ::glReadPixels(x, y, width, height, format, type, pixels);
        return;
    }
    // ES only guarantees RGBA / UNSIGNED_BYTE: read that and swap channels.
    ::glReadPixels(x, y, width, height, GL_RGBA, type, pixels);
    const GLuint pack = boundBuffer(GL_PIXEL_PACK_BUFFER);
    if (pack != 0) {
        gBgraPackBuffers.insert(pack);
    } else if (pixels) {
        swapRedBlue(static_cast<uint8_t*>(pixels), static_cast<size_t>(width) * height);
    }
}

void TexImage2D(GLenum target, GLint level, GLint internalFormat, GLsizei width, GLsizei height,
                GLint border, GLenum format, GLenum type, const void* pixels) {
    if (type != kUnsignedShort1555Rev) {
        ::glTexImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
        return;
    }
    std::vector<uint16_t> converted;
    if (pixels) convert1555Rev(pixels, static_cast<size_t>(width) * height, converted);
    ::glTexImage2D(target, level, GL_RGB5_A1, width, height, border, GL_RGBA,
                   GL_UNSIGNED_SHORT_5_5_5_1, pixels ? converted.data() : nullptr);
}

void TexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset, GLsizei width,
                   GLsizei height, GLenum format, GLenum type, const void* pixels) {
    if (type != kUnsignedShort1555Rev || !pixels) {
        ::glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
        return;
    }
    static std::vector<uint16_t> converted;
    convert1555Rev(pixels, static_cast<size_t>(width) * height, converted);
    ::glTexSubImage2D(target, level, xoffset, yoffset, width, height, GL_RGBA,
                      GL_UNSIGNED_SHORT_5_5_5_1, converted.data());
}

void FramebufferTexture(GLenum target, GLenum attachment, GLuint texture, GLint level) {
    // melonDS only attaches 2D textures.
    glFramebufferTexture2D(target, attachment, GL_TEXTURE_2D, texture, level);
}

void ColorMaski(GLuint index, GLboolean r, GLboolean g, GLboolean b, GLboolean a) {
    if (gColorMaski) gColorMaski(index, r, g, b, a);
    else if (index == 0) glColorMask(r, g, b, a);
}

void BindFragDataLocation(GLuint, GLuint, const GLchar*) {
    // Output locations are written into the shader source instead
    // (ds_gl_translate.cpp), because ES has no glBindFragDataLocation.
}

} // namespace retra_gl
