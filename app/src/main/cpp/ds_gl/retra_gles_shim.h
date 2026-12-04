// melonDS's OpenGL renderer is written for desktop OpenGL 3.2. Retra builds it
// against OpenGL ES 3.0 by pointing MELONDS_GL_HEADER at this file (see
// CMakeLists.txt). The few desktop-only entry points melonDS calls are mapped
// to ES equivalents in ds_gles_shim.cpp; melonDS's own sources stay unmodified.
#pragma once

#include <GLES3/gl3.h>

#ifndef GL_BGRA
#define GL_BGRA 0x80E1
#endif
#ifndef GL_UNSIGNED_SHORT_1_5_5_5_REV
#define GL_UNSIGNED_SHORT_1_5_5_5_REV 0x8366
#endif
#ifndef GL_READ_ONLY
#define GL_READ_ONLY 0x88B8
#endif
#ifndef GL_WRITE_ONLY
#define GL_WRITE_ONLY 0x88B9
#endif
#ifndef GL_COMPUTE_SHADER
#define GL_COMPUTE_SHADER 0x91B9
#endif

#include "ds_gles_shim_api.h"

#define glDepthRange retra_gl::DepthRange
#define glClearDepth retra_gl::ClearDepth
#define glDrawBuffer retra_gl::DrawBuffer
#define glMapBuffer retra_gl::MapBuffer
#define glUnmapBuffer retra_gl::UnmapBuffer
#define glReadPixels retra_gl::ReadPixels
#define glTexImage2D retra_gl::TexImage2D
#define glTexSubImage2D retra_gl::TexSubImage2D
#define glFramebufferTexture retra_gl::FramebufferTexture
#define glColorMaski retra_gl::ColorMaski
#define glBindFragDataLocation retra_gl::BindFragDataLocation
