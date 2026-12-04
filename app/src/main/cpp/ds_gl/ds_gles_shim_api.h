// Declarations of the desktop-GL replacements in ds_gles_shim.cpp.
#pragma once

#include <GLES3/gl3.h>

namespace retra_gl {

// Resolves extension entry points. Needs a current ES 3 context. Returns false
// when the device cannot run melonDS's renderer (no indexed colour masks).
bool InitShim();

void DepthRange(double nearValue, double farValue);
void ClearDepth(double depth);
void DrawBuffer(GLenum buffer);
void* MapBuffer(GLenum target, GLenum access);
GLboolean UnmapBuffer(GLenum target);
void ReadPixels(GLint x, GLint y, GLsizei width, GLsizei height, GLenum format, GLenum type, void* pixels);
void TexImage2D(GLenum target, GLint level, GLint internalFormat, GLsizei width, GLsizei height,
                GLint border, GLenum format, GLenum type, const void* pixels);
void TexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset, GLsizei width,
                   GLsizei height, GLenum format, GLenum type, const void* pixels);
void FramebufferTexture(GLenum target, GLenum attachment, GLuint texture, GLint level);
void ColorMaski(GLuint index, GLboolean r, GLboolean g, GLboolean b, GLboolean a);
void BindFragDataLocation(GLuint program, GLuint color, const GLchar* name);

} // namespace retra_gl
