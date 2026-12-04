#!/usr/bin/env bash
# Checks the Nintendo DS HD renderer's shaders on the build machine.
#
# Retra runs melonDS's desktop OpenGL renderer on OpenGL ES 3 and translates
# its GLSL 1.40 shaders with app/src/main/cpp/ds_gl/ds_gl_translate.cpp. This
# builds glslang (third_party/shader-tools) for the host, translates every
# shader program the renderer builds and compiles + links each one as
# GLSL ES 3.00. Run it after changing the translator or the melonDS lock.
#
# Needs: tools/prepare_melonds.py and tools/prepare_shader_tools.py, CMake and
# a C++17 compiler. Environment overrides: CMAKE, CXX, CMAKE_ARGS (extra
# configure arguments, e.g. a generator or compilers), RETRA_DS_SHADER_CHECK_DIR.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BUILD="${RETRA_DS_SHADER_CHECK_DIR:-$ROOT/build/ds-gles-shaders}"
GLSLANG="$ROOT/third_party/shader-tools/glslang"
MELONDS="$ROOT/third_party/melonDS/src"
CMAKE="${CMAKE:-cmake}"
CXX="${CXX:-c++}"

if [[ ! -f "$GLSLANG/CMakeLists.txt" ]]; then
  echo "glslang source is missing: run python3 tools/prepare_shader_tools.py" >&2
  exit 1
fi
if [[ ! -f "$MELONDS/GPU3D_OpenGL_shaders.h" ]]; then
  echo "melonDS source is missing: run python3 tools/prepare_melonds.py" >&2
  exit 1
fi

# shellcheck disable=SC2086 # CMAKE_ARGS is a list of arguments
"$CMAKE" -S "$GLSLANG" -B "$BUILD/glslang" ${CMAKE_ARGS:-} \
  -DCMAKE_BUILD_TYPE=Release \
  -DENABLE_OPT=OFF -DENABLE_SPIRV=OFF -DENABLE_HLSL=OFF \
  -DGLSLANG_TESTS=OFF -DBUILD_TESTING=OFF \
  -DENABLE_GLSLANG_BINARIES=OFF -DGLSLANG_ENABLE_INSTALL=OFF >/dev/null
"$CMAKE" --build "$BUILD/glslang" --target glslang --parallel >/dev/null

mapfile -t LIBS < <(find "$BUILD/glslang" -name '*.a' | sort)
# shellcheck disable=SC2086 # CXX may be a command with arguments ("zig c++")
$CXX -std=c++17 -O1 \
  -I"$MELONDS" -I"$ROOT/app/src/main/cpp/ds_gl" -I"$GLSLANG" -I"$BUILD/glslang/include" \
  "$ROOT/tools/ds-gles-shaders/validate_ds_gles_shaders.cpp" \
  "$ROOT/app/src/main/cpp/ds_gl/ds_gl_translate.cpp" \
  "$GLSLANG/glslang/ResourceLimits/ResourceLimits.cpp" \
  -Wl,--start-group "${LIBS[@]}" -Wl,--end-group -lpthread \
  -o "$BUILD/validate_ds_gles_shaders"

"$BUILD/validate_ds_gles_shaders"
