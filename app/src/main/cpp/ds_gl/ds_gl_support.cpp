// Retra's replacement for melonDS's OpenGLSupport.cpp: compiles melonDS's
// shaders as GLSL ES 3.00 (ds_gl_translate.cpp). The desktop shader cache is
// left out; it only ever held compute shaders, which Retra does not build.

#include "OpenGLSupport.h"

#include <android/log.h>

#include <vector>

#include "ds_gl_translate.h"

namespace melonDS::OpenGL {

namespace {

bool compileShader(GLuint id, const std::string& source, const std::string& name, const char* type) {
    const char* text = source.c_str();
    const GLint length = static_cast<GLint>(source.size());
    glShaderSource(id, 1, &text, &length);
    glCompileShader(id);
    GLint status = GL_FALSE;
    glGetShaderiv(id, GL_COMPILE_STATUS, &status);
    if (status == GL_TRUE) return true;

    GLint logLength = 0;
    glGetShaderiv(id, GL_INFO_LOG_LENGTH, &logLength);
    std::vector<char> log(static_cast<size_t>(logLength > 1 ? logLength : 1024) + 1, '\0');
    glGetShaderInfoLog(id, static_cast<GLsizei>(log.size()), nullptr, log.data());
    __android_log_print(ANDROID_LOG_ERROR, "RetraDS", "HD renderer: %s shader %s failed: %s",
                        type, name.c_str(), log.data());
    return false;
}

} // namespace

void LoadShaderCache() {}
void SaveShaderCache() {}

bool CompileVertexFragmentProgram(GLuint& result,
    const std::string& vs, const std::string& fs,
    const std::string& name,
    const std::initializer_list<AttributeTarget>& vertexInAttrs,
    const std::initializer_list<AttributeTarget>& fragmentOutAttrs)
{
    std::vector<retra_gl::OutputLocation> outputs;
    for (const AttributeTarget& target : fragmentOutAttrs) outputs.push_back({target.Name, target.Location});

    const std::string esVertex = retra_gl::TranslateShaderToGles(vs, false, {});
    const std::string esFragment = retra_gl::TranslateShaderToGles(fs, true, outputs);

    GLuint shaders[2] = {glCreateShader(GL_VERTEX_SHADER), glCreateShader(GL_FRAGMENT_SHADER)};
    result = glCreateProgram();
    bool linked = false;

    if (compileShader(shaders[0], esVertex, name, "vertex") &&
        compileShader(shaders[1], esFragment, name, "fragment")) {
        for (const AttributeTarget& target : vertexInAttrs) {
            glBindAttribLocation(result, target.Location, target.Name);
        }
        glAttachShader(result, shaders[0]);
        glAttachShader(result, shaders[1]);
        glLinkProgram(result);
        glDetachShader(result, shaders[0]);
        glDetachShader(result, shaders[1]);

        GLint status = GL_FALSE;
        glGetProgramiv(result, GL_LINK_STATUS, &status);
        linked = status == GL_TRUE;
        if (!linked) {
            GLint logLength = 0;
            glGetProgramiv(result, GL_INFO_LOG_LENGTH, &logLength);
            std::vector<char> log(static_cast<size_t>(logLength > 1 ? logLength : 1024) + 1, '\0');
            glGetProgramInfoLog(result, static_cast<GLsizei>(log.size()), nullptr, log.data());
            __android_log_print(ANDROID_LOG_ERROR, "RetraDS", "HD renderer: linking %s failed: %s",
                                name.c_str(), log.data());
        }
    }

    glDeleteShader(shaders[1]);
    glDeleteShader(shaders[0]);
    if (!linked) {
        glDeleteProgram(result);
        result = 0;
    }
    return linked;
}

bool CompileComputeProgram(GLuint& result, const std::string&, const std::string&) {
    result = 0;
    return false; // Compute renderer is not built for Android.
}

} // namespace melonDS::OpenGL
