// See ds_gl_translate.h. Pure string work: no GL calls, so it can be tested
// on the build machine.

#include "ds_gl_translate.h"

#include <regex>

namespace retra_gl {

namespace {

const char* const kEsHeader =
    "#version 300 es\n"
    "precision highp float;\n"
    "precision highp int;\n"
    "precision highp sampler2D;\n"
    "precision highp usampler2D;\n";

std::string replaceAll(const std::string& text, const std::regex& pattern, const char* replacement) {
    return std::regex_replace(text, pattern, replacement);
}

} // namespace

std::string TranslateShaderToGles(const std::string& source, bool fragment,
                                  const std::vector<OutputLocation>& outputs) {
    std::string out = source;

    // 1. Version line. melonDS starts every shader with "#version 140".
    static const std::regex versionLine(R"(^\s*#version[^\n]*\n?)");
    if (std::regex_search(out, versionLine)) {
        out = std::regex_replace(out, versionLine, kEsHeader, std::regex_constants::format_first_only);
    } else {
        out = std::string(kEsHeader) + out;
    }

    // 2. Fragment outputs: ES needs explicit locations once there is more than
    //    one output, and has no glBindFragDataLocation.
    if (fragment) {
        for (const OutputLocation& output : outputs) {
            const std::regex declaration("\\bout\\s+(\\w+)\\s+" + output.name + "\\s*;");
            out = std::regex_replace(out, declaration,
                                     "layout(location = " + std::to_string(output.location) + ") out $1 " +
                                         output.name + ";");
        }
    }

    // 3. Implicit int -> float conversions (desktop GLSL allows them, ES does not).
    // "oAttr.g = 0;" / "ret.a = 1;": a single float component set to an int literal.
    static const std::regex componentAssign(R"((\b[A-Za-z_]\w*\.[rgbaxyzw])\s*=\s*(-?\d+)\s*;)");
    out = replaceAll(out, componentAssign, "$1 = $2.0;");
    // "attr.g != 0": float attribute channels compared with an int literal.
    static const std::regex attrCompare(R"((\battr\.[rgba])\s*(!=|==)\s*(\d+)(?![\w.]))");
    out = replaceAll(out, attrCompare, "$1 $2 $3.0");
    // "30.5/31": float divided by an int literal.
    static const std::regex floatOverInt(R"((\d+\.\d+)\s*/\s*(\d+)(?![\w.]))");
    out = replaceAll(out, floatOverInt, "$1/$2.0");
    // "int(vcol.r * 31)": vertex colour channel scaled by an int literal.
    static const std::regex colorTimesInt(R"((\bvcol\.[rgba]\s*\*\s*)(\d+)(?![\w.]))");
    out = replaceAll(out, colorTimesInt, "$1$2.0");
    // "(pixel.r>0)?1:alpha0": int and float branches of one ?: expression.
    static const std::regex ternaryOne(R"(\?\s*1\s*:\s*alpha0)");
    out = replaceAll(out, ternaryOne, "?1.0:alpha0");
    // "mod(fTexcoord.y, 192)".
    static const std::regex modInt(R"(\bmod\(([^,()]+),\s*(\d+)\))");
    out = replaceAll(out, modInt, "mod($1, $2.0)");
    // "vec2(xpos, ypos)*u3DScale": vec2 times a uint uniform.
    static const std::regex timesScale(R"(\*\s*u3DScale\b)");
    out = replaceAll(out, timesScale, "*float(u3DScale)");

    return out;
}

} // namespace retra_gl
