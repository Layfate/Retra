// Host check for the DS HD renderer: translates every shader program melonDS's
// OpenGL renderer builds (exactly as GPU3D_OpenGL.cpp / GPU_OpenGL.cpp put
// them together) with Retra's ES translator, then compiles and links each one
// as GLSL ES 3.00 with glslang. Run it through tools/ds-gles-shaders/check.sh.

#include <cstdio>
#include <string>
#include <vector>

#include "GPU3D_OpenGL_shaders.h"
#include "GPU_OpenGL_shaders.h"
#include "ds_gl_translate.h"

#include <glslang/Public/ResourceLimits.h>
#include <glslang/Public/ShaderLang.h>

using namespace melonDS;

struct ProgramSource {
    std::string name;
    std::string vs;
    std::string fs;
    std::vector<retra_gl::OutputLocation> outputs;
};

static bool compile(glslang::TShader& shader, const std::string& source, const std::string& label) {
    const char* text = source.c_str();
    shader.setStrings(&text, 1);
    const auto messages = static_cast<EShMessages>(EShMsgDefault);
    if (!shader.parse(GetDefaultResources(), 300, EEsProfile, false, false, messages)) {
        std::printf("FAIL %s\n%s\n--- source ---\n%s\n", label.c_str(), shader.getInfoLog(), source.c_str());
        return false;
    }
    return true;
}

int main(int argc, char** argv) {
    const bool dump = argc > 1 && std::string(argv[1]) == "--dump";
    glslang::InitializeProcess();

    std::vector<ProgramSource> programs;
    const std::vector<retra_gl::OutputLocation> twoOutputs = {{"oColor", 0}, {"oAttr", 1}};
    const std::vector<retra_gl::OutputLocation> oneOutput = {{"oColor", 0}};

    programs.push_back({"ClearShader", kClearVS, kClearFS, twoOutputs});
    struct RenderPair { const char* name; const char* vs; const char* fs; };
    const RenderPair render[] = {
        {"Render_ZO", kRenderVS_Z, kRenderFS_ZO}, {"Render_WO", kRenderVS_W, kRenderFS_WO},
        {"Render_ZE", kRenderVS_Z, kRenderFS_ZE}, {"Render_WE", kRenderVS_W, kRenderFS_WE},
        {"Render_ZT", kRenderVS_Z, kRenderFS_ZT}, {"Render_WT", kRenderVS_W, kRenderFS_WT},
        {"Render_ZSM", kRenderVS_Z, kRenderFS_ZSM}, {"Render_WSM", kRenderVS_W, kRenderFS_WSM},
    };
    for (const RenderPair& pair : render) {
        programs.push_back({pair.name,
                            std::string(kShaderHeader) + kRenderVSCommon + pair.vs,
                            std::string(kShaderHeader) + kRenderFSCommon + pair.fs,
                            twoOutputs});
    }
    programs.push_back({"FinalPassEdge", kFinalPassVS, kFinalPassEdgeFS, oneOutput});
    programs.push_back({"FinalPassFog", kFinalPassVS, kFinalPassFogFS, oneOutput});
    programs.push_back({"Compositor", kCompositorVS, kCompositorFS_Nearest, oneOutput});

    int failures = 0;
    for (const ProgramSource& program : programs) {
        const std::string vs = retra_gl::TranslateShaderToGles(program.vs, false, {});
        const std::string fs = retra_gl::TranslateShaderToGles(program.fs, true, program.outputs);
        if (dump) std::printf("=== %s VS ===\n%s\n=== %s FS ===\n%s\n", program.name.c_str(), vs.c_str(),
                              program.name.c_str(), fs.c_str());

        glslang::TShader vertex(EShLangVertex);
        glslang::TShader fragment(EShLangFragment);
        bool ok = compile(vertex, vs, program.name + " vertex");
        ok = compile(fragment, fs, program.name + " fragment") && ok;
        if (ok) {
            glslang::TProgram linked;
            linked.addShader(&vertex);
            linked.addShader(&fragment);
            if (!linked.link(EShMsgDefault)) {
                std::printf("FAIL %s link\n%s\n", program.name.c_str(), linked.getInfoLog());
                ok = false;
            }
        }
        std::printf("%s %s\n", ok ? "ok  " : "FAIL", program.name.c_str());
        if (!ok) ++failures;
    }

    glslang::FinalizeProcess();
    std::printf("%d of %zu programs compile as GLSL ES 3.00\n",
                static_cast<int>(programs.size()) - failures, programs.size());
    return failures == 0 ? 0 : 1;
}
