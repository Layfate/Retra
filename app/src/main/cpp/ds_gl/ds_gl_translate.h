// Translates melonDS's desktop OpenGL shaders (GLSL 1.40) to GLSL ES 3.00 so
// its hardware 3D renderer runs on Android's OpenGL ES 3.
//
// The melonDS revision is pinned (third_party/melonDS.lock), so the rewrites
// target the constructs its shaders actually use: the version line, explicit
// fragment output locations (ES has no glBindFragDataLocation) and the few
// implicit int -> float conversions that desktop GLSL accepts and ES rejects.
// tools/validate_ds_gles_shaders checks every translated shader with glslang.
#pragma once

#include <string>
#include <utility>
#include <vector>

namespace retra_gl {

struct OutputLocation {
    std::string name;
    unsigned location;
};

std::string TranslateShaderToGles(const std::string& source, bool fragment,
                                  const std::vector<OutputLocation>& outputs);

} // namespace retra_gl
