cmake_minimum_required(VERSION 3.22.1)

project("retra")

# ============================================================
# mGBA CONFIGURATION
# ============================================================

# Build mGBA as a library for Retra.
set(LIBMGBA_ONLY ON CACHE BOOL "" FORCE)

# Enable Game Boy Advance + Game Boy cores.
set(M_CORE_GBA ON CACHE BOOL "" FORCE)
set(M_CORE_GB ON CACHE BOOL "" FORCE)

# ============================================================
# THREADING / LOCAL LINK
# ============================================================
#
# Retra Local Link uses:
#
#   mCoreThread
#   mLockstepThreadUser
#   GBASIOLockstepCoordinator
#
# mGBA's threading.h automatically defines DISABLE_THREADING
# if USE_PTHREADS is missing.
#
# Android uses POSIX pthreads, so threading must stay enabled.
#

set(
        DISABLE_THREADING
        OFF
        CACHE BOOL
        "Enable mGBA threading for Retra Local Link"
        FORCE
)

# ============================================================
# ADD mGBA
# ============================================================
#
# Folder structure:
#
# AndroidStudioProjects/
# ├── Retra/
# │   └── app/
# │       └── src/main/cpp/
# │
# └── mgba/
#

# Prefer a project-local checkout for reproducible builds, while remaining
# compatible with the older sibling-folder layout. RETRA_MGBA_SOURCE_DIR can
# always override both locations from Android Studio/CMake.
set(RETRA_MGBA_BUNDLED_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/mgba")
set(RETRA_MGBA_SIBLING_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../mgba")
if(EXISTS "${RETRA_MGBA_BUNDLED_DIR}/CMakeLists.txt")
    set(RETRA_MGBA_DEFAULT_DIR "${RETRA_MGBA_BUNDLED_DIR}")
else()
    set(RETRA_MGBA_DEFAULT_DIR "${RETRA_MGBA_SIBLING_DIR}")
endif()
set(RETRA_MGBA_SOURCE_DIR "${RETRA_MGBA_DEFAULT_DIR}"
    CACHE PATH "Path to the mGBA source checkout")
if(NOT EXISTS "${RETRA_MGBA_SOURCE_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "mGBA source is missing. Run tools/prepare_mgba.py to fetch Retra's locked revision, "
        "or set RETRA_MGBA_SOURCE_DIR to a checkout of that exact revision. See README.md.")
endif()

# Reproducible native builds: Retra is validated against one exact mGBA commit.
# Do not silently build against whatever happens to be present on a developer's
# machine. A normal Git checkout is verified directly; source archives may carry
# a .retra-mgba-revision marker created from a verified checkout.
set(RETRA_MGBA_EXPECTED_REVISION "543a197582c30364584d773a974d7f991892fa43")
find_package(Git QUIET)
set(RETRA_MGBA_ACTUAL_REVISION "")
if(GIT_FOUND)
    execute_process(
        COMMAND "${GIT_EXECUTABLE}" -C "${RETRA_MGBA_SOURCE_DIR}" rev-parse HEAD
        RESULT_VARIABLE RETRA_MGBA_GIT_RESULT
        OUTPUT_VARIABLE RETRA_MGBA_GIT_HEAD
        ERROR_QUIET
        OUTPUT_STRIP_TRAILING_WHITESPACE
    )
    if(RETRA_MGBA_GIT_RESULT EQUAL 0)
        string(TOLOWER "${RETRA_MGBA_GIT_HEAD}" RETRA_MGBA_ACTUAL_REVISION)
        execute_process(
            COMMAND "${GIT_EXECUTABLE}" -C "${RETRA_MGBA_SOURCE_DIR}" status --porcelain --untracked-files=no
            OUTPUT_VARIABLE RETRA_MGBA_DIRTY
            ERROR_QUIET
            OUTPUT_STRIP_TRAILING_WHITESPACE
        )
        if(NOT RETRA_MGBA_DIRTY STREQUAL "")
            message(FATAL_ERROR
                "mGBA has tracked local modifications. Retra release builds require the clean locked source revision.")
        endif()
    endif()
endif()
if(RETRA_MGBA_ACTUAL_REVISION STREQUAL "" AND EXISTS "${RETRA_MGBA_SOURCE_DIR}/.retra-mgba-revision")
    file(READ "${RETRA_MGBA_SOURCE_DIR}/.retra-mgba-revision" RETRA_MGBA_MARKER)
    string(STRIP "${RETRA_MGBA_MARKER}" RETRA_MGBA_ACTUAL_REVISION)
    string(TOLOWER "${RETRA_MGBA_ACTUAL_REVISION}" RETRA_MGBA_ACTUAL_REVISION)
endif()
if(RETRA_MGBA_ACTUAL_REVISION STREQUAL "")
    message(FATAL_ERROR
        "Could not verify the mGBA source revision. Use tools/prepare_mgba.py or provide a verified "
        "source archive containing .retra-mgba-revision.")
endif()
if(NOT RETRA_MGBA_ACTUAL_REVISION STREQUAL RETRA_MGBA_EXPECTED_REVISION)
    message(FATAL_ERROR
        "Wrong mGBA revision. Retra requires ${RETRA_MGBA_EXPECTED_REVISION}, "
        "but ${RETRA_MGBA_ACTUAL_REVISION} is checked out.")
endif()
message(STATUS "Retra verified mGBA revision: ${RETRA_MGBA_ACTUAL_REVISION}")

# ============================================================
# CORE PERFORMANCE
# ============================================================
#
# The ARM/SM83 interpreters, PPU renderer and audio resampler are tight hot
# loops. The NDK's Debug flags (-O0) made Android Studio "Run" builds emulate
# several times slower than release, so Debug now keeps full debug info but is
# always optimized. Release (AGP uses RelWithDebInfo) moves from -O2 to -O3.
# These flags are set before add_subdirectory() so the mGBA core inherits them
# without touching the locked mGBA sources.
set(CMAKE_C_FLAGS_DEBUG "-O2 -g -fno-limit-debug-info")
set(CMAKE_CXX_FLAGS_DEBUG "-O2 -g -fno-limit-debug-info")
set(CMAKE_C_FLAGS_RELWITHDEBINFO "-O3 -g -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELWITHDEBINFO "-O3 -g -DNDEBUG")
set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG")

# ThinLTO for release builds lets the linker inline across the mGBA static
# library and Retra's JNI bridge. Debug builds skip it to keep link times fast.
# Enabled with explicit flags: CMake 3.22's check_ipo_supported() probes with
# -fuse-ld=gold on Android, which current NDKs no longer ship, so the probe
# always fails even though NDK clang + lld fully support ThinLTO.
foreach(RETRA_LTO_CONFIG RELWITHDEBINFO RELEASE)
    string(APPEND CMAKE_C_FLAGS_${RETRA_LTO_CONFIG} " -flto=thin")
    string(APPEND CMAKE_CXX_FLAGS_${RETRA_LTO_CONFIG} " -flto=thin")
    string(APPEND CMAKE_SHARED_LINKER_FLAGS_${RETRA_LTO_CONFIG} " -flto=thin")
endforeach()

add_subdirectory(
        "${RETRA_MGBA_SOURCE_DIR}"
        "${CMAKE_CURRENT_BINARY_DIR}/mgba"
)

# ============================================================
# NINTENDO DS (melonDS + DSperate)
# ============================================================
#
# Retra's DS backend (nds/, rebuilt on PokeDaisy's DS cores, GPL-3.0-or-later):
#
#  - melonDS (GPL-3.0), pinned in third_party/melonDS.lock, with PokeDaisy's
#    patches (third_party/patches) applied by tools/prepare_melonds.py: its
#    OpenGL renderer on OpenGL ES 3, frame skip for frames nobody sees, a
#    plain NDS::Current. Built where melonDS has a JIT: arm64-v8a, x86_64.
#  - DSperate (GPL-3.0-or-later), pinned in third_party/dsperate.lock and
#    fetched with tools/prepare_dsperate.py: the lightweight core, with ARMv8
#    and ARMv7 recompilers. Built for arm64-v8a, armeabi-v7a and x86_64, so
#    32-bit phones play DS games too.
#
# Builds without either source compile the backend as stubs and report DS as
# unsupported.
set(RETRA_MELONDS_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/melonDS"
    CACHE PATH "Path to the melonDS source checkout")
set(RETRA_DSPERATE_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/dsperate"
    CACHE PATH "Path to the DSperate source checkout")
set(RETRA_NDS_MELONDS OFF)
set(RETRA_NDS_DSPERATE OFF)
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    if(EXISTS "${RETRA_MELONDS_SOURCE_DIR}/src/NDS.cpp")
        # The patched tree is required: the backend uses what the patches add.
        file(READ "${RETRA_MELONDS_SOURCE_DIR}/src/GPU.h" RETRA_MELONDS_GPU_H)
        string(FIND "${RETRA_MELONDS_GPU_H}" "SkipDrawNext" RETRA_MELONDS_PATCHED)
        file(READ "${RETRA_MELONDS_SOURCE_DIR}/src/NDS.h" RETRA_MELONDS_NDS_H)
        string(FIND "${RETRA_MELONDS_NDS_H}" "CompactSavestate" RETRA_MELONDS_COMPACT_REWIND)
        if(RETRA_MELONDS_PATCHED EQUAL -1 OR RETRA_MELONDS_COMPACT_REWIND EQUAL -1)
            message(FATAL_ERROR "third_party/melonDS is not patched for Retra. Run: python tools/prepare_melonds.py")
        endif()
        set(RETRA_NDS_MELONDS ON)
        set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
                "${RETRA_MELONDS_SOURCE_DIR}/src/GPU.h" "${RETRA_MELONDS_SOURCE_DIR}/src/NDS.h")
    else()
        message(WARNING "melonDS source is missing; the melonDS core is not built. Run tools/prepare_melonds.py.")
    endif()
endif()
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "armeabi-v7a" OR ANDROID_ABI STREQUAL "x86_64")
    if(EXISTS "${RETRA_DSPERATE_SOURCE_DIR}/src/core/nds.h")
        set(RETRA_NDS_DSPERATE ON)
    else()
        message(WARNING "DSperate source is missing; the DSperate core is not built. Run tools/prepare_dsperate.py.")
    endif()
endif()

if(RETRA_NDS_MELONDS)
    include(CheckLibraryExists)
    list(APPEND CMAKE_MODULE_PATH "${RETRA_MELONDS_SOURCE_DIR}/cmake")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(ARCHITECTURE ARM64)
        add_compile_definitions(ARCHITECTURE_ARM64=1)
    else()
        set(ARCHITECTURE x86_64)
        add_compile_definitions(ARCHITECTURE_x86_64=1)
    endif()
    set(ENABLE_JIT ON CACHE BOOL "" FORCE)
    set(ENABLE_JIT_PROFILING OFF CACHE BOOL "" FORCE)
    # melonDS's own OpenGL switch builds the desktop GL path (glad, GL 3.2,
    # compute renderer). Retra adds just the OpenGL 3D renderer and its
    # support code below, built against OpenGL ES 3.2 (the patch's GLES port).
    set(ENABLE_OGLRENDERER OFF CACHE BOOL "" FORCE)
    set(ENABLE_GDBSTUB OFF CACHE BOOL "" FORCE)
    set(TEAKRA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(TEAKRA_BUILD_UNIT_TESTS OFF CACHE BOOL "" FORCE)
    set(TEAKRA_WARNINGS_AS_ERRORS OFF CACHE BOOL "" FORCE)
    add_subdirectory(
            "${RETRA_MELONDS_SOURCE_DIR}/src"
            "${CMAKE_CURRENT_BINARY_DIR}/melonDS"
            EXCLUDE_FROM_ALL
    )
    target_sources(core PRIVATE
            "${RETRA_MELONDS_SOURCE_DIR}/src/GPU_OpenGL.cpp"
            "${RETRA_MELONDS_SOURCE_DIR}/src/GPU3D_OpenGL.cpp"
            "${RETRA_MELONDS_SOURCE_DIR}/src/OpenGLSupport.cpp")
    target_compile_definitions(core PUBLIC
            OGLRENDERER_ENABLED
            MELONDS_GLES
            [[MELONDS_GL_HEADER=<GLES3/gl32.h>]])
    target_link_libraries(core PUBLIC GLESv3 EGL)
    message(STATUS "Retra DS core melonDS (PokeDaisy patches): enabled for ${ANDROID_ABI}")
else()
    message(STATUS "Retra DS core melonDS: not built for ${ANDROID_ABI}")
endif()

if(RETRA_NDS_DSPERATE)
    include("${CMAKE_CURRENT_SOURCE_DIR}/nds/dsperate.cmake")
    message(STATUS "Retra DS core DSperate: enabled for ${ANDROID_ABI}")
else()
    message(STATUS "Retra DS core DSperate: not built for ${ANDROID_ABI}")
endif()

# ============================================================
# RETRA NATIVE LIBRARY
# ============================================================

add_library(
        emulator
        SHARED
        native-lib.cpp
)

# ============================================================
# RETRA COMPILE DEFINITIONS
# ============================================================

target_compile_definitions(
        emulator
        PRIVATE

        # Required by Retra / mGBA.
        ENABLE_VFS
        ENABLE_DIRECTORIES

        # IMPORTANT:
        # Prevent mgba-util/threading.h from automatically
        # defining DISABLE_THREADING.
        USE_PTHREADS
)

# ============================================================
# ANDROID LIBRARIES
# ============================================================

find_library(
        log-lib
        log
)

# ============================================================
# LINK LIBRARIES
# ============================================================

target_link_libraries(
        emulator

        # mGBA emulator core.
        mgba

        # Android logging.
        ${log-lib}
)

# The DS session and both cores' frontends (always compiled: stubs without a core).
target_sources(emulator PRIVATE
        nds/retra_nds.cpp
        nds/nds_gl.cpp
        nds/nds_melonds.cpp
        nds/nds_melonds_platform.cpp
        nds/nds_dsperate.cpp)
target_link_libraries(emulator android EGL GLESv3)
if(RETRA_NDS_MELONDS)
    target_compile_definitions(emulator PRIVATE RETRA_NDS_MELONDS=1)
    target_include_directories(emulator PRIVATE "${RETRA_MELONDS_SOURCE_DIR}/src")
    target_link_libraries(emulator core dl)
endif()
if(RETRA_NDS_DSPERATE)
    target_compile_definitions(emulator PRIVATE RETRA_NDS_DSPERATE=1)
    target_include_directories(emulator PRIVATE "${RETRA_DSPERATE_SOURCE_DIR}/src")
    target_link_libraries(emulator dsperate_core)
endif()

# Google Play / Android 15+ native compatibility: keep the final shared object
# aligned for devices that use 16 KB memory pages. NDK r28+ also enables this
# by default; the explicit linker option keeps the requirement visible here.
target_link_options(
        emulator
        PRIVATE
        "-Wl,-z,max-page-size=16384"
        # Keep any remaining static-library symbols (mGBA already builds mostly
        # hidden) internal to libemulator.so, so essentially only Retra's JNI
        # entry points are exported.
        "-Wl,--exclude-libs,ALL"
        "-Wl,--gc-sections"
)

# ============================================================
# RETROARCH SLANG SHADERS (optional)
# ============================================================
#
# libretra_shaders compiles RetroArch .slang shaders (Vulkan GLSL) to SPIR-V with glslang and
# emits GLSL ES 3.00 with SPIRV-Cross, like RetroArch's own GL core driver. The sources are
# pinned in third_party/shader-tools.lock; run tools/prepare_shader_tools.py to fetch them.
# Without them the app still builds and falls back to its smaller text converter.
set(RETRA_SHADER_TOOLS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/shader-tools"
    CACHE PATH "Folder holding the locked glslang and SPIRV-Cross checkouts")
set(RETRA_GLSLANG_DIR "${RETRA_SHADER_TOOLS_DIR}/glslang")
set(RETRA_SPIRV_CROSS_DIR "${RETRA_SHADER_TOOLS_DIR}/SPIRV-Cross")
if(EXISTS "${RETRA_GLSLANG_DIR}/CMakeLists.txt" AND EXISTS "${RETRA_SPIRV_CROSS_DIR}/spirv_glsl.cpp")
    set(ENABLE_OPT OFF CACHE BOOL "" FORCE)
    set(ENABLE_HLSL OFF CACHE BOOL "" FORCE)
    set(ENABLE_GLSLANG_BINARIES OFF CACHE BOOL "" FORCE)
    set(GLSLANG_TESTS OFF CACHE BOOL "" FORCE)
    set(GLSLANG_ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
    set(BUILD_EXTERNAL OFF CACHE BOOL "" FORCE)
    add_subdirectory("${RETRA_GLSLANG_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/glslang" EXCLUDE_FROM_ALL)

    add_library(retra_spirv_cross STATIC
            "${RETRA_SPIRV_CROSS_DIR}/spirv_cross.cpp"
            "${RETRA_SPIRV_CROSS_DIR}/spirv_parser.cpp"
            "${RETRA_SPIRV_CROSS_DIR}/spirv_cross_parsed_ir.cpp"
            "${RETRA_SPIRV_CROSS_DIR}/spirv_cfg.cpp"
            "${RETRA_SPIRV_CROSS_DIR}/spirv_glsl.cpp")
    target_include_directories(retra_spirv_cross PUBLIC "${RETRA_SPIRV_CROSS_DIR}")

    add_library(retra_shaders SHARED slang_compiler.cpp slang_jni.cpp)
    target_include_directories(retra_shaders PRIVATE "${RETRA_GLSLANG_DIR}")
    target_link_libraries(retra_shaders glslang glslang-default-resource-limits retra_spirv_cross)
    message(STATUS "Retra slang shader compiler: enabled")
else()
    message(STATUS "Retra slang shader compiler: disabled (run tools/prepare_shader_tools.py)")
endif()
