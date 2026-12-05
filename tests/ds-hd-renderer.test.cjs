const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');

test('DS HD builds melonDS OpenGL renderer against OpenGL ES 3 without modifying melonDS', () => {
  const cmake = read('app/src/main/cpp/CMakeLists.txt');
  // melonDS's own switch (desktop GL + glad + compute) stays off ...
  assert.match(cmake, /set\(ENABLE_OGLRENDERER OFF CACHE BOOL "" FORCE\)/);
  // ... Retra adds just the GL 3D renderer + compositor, the GLES shim and the shader translator.
  for (const file of ['GPU_OpenGL.cpp', 'GPU3D_OpenGL.cpp']) {
    assert.match(cmake, new RegExp(`\\$\\{RETRA_MELONDS_SOURCE_DIR\\}/src/${file.replace('.', '\\.')}`));
  }
  const glSources = /target_sources\(core PRIVATE([\s\S]*?)\)/.exec(cmake)[1];
  assert.doesNotMatch(glSources, /GPU3D_Compute\.cpp|OpenGLSupport\.cpp|glad/);
  for (const file of ['ds_gl_support.cpp', 'ds_gl_translate.cpp', 'ds_gles_shim.cpp', 'ds_hd.cpp']) {
    assert.match(cmake, new RegExp(`\\$\\{RETRA_DS_GL_DIR\\}/${file.replace('.', '\\.')}`));
  }
  assert.match(cmake, /MELONDS_GL_HEADER="retra_gles_shim\.h"/);
  assert.match(cmake, /target_link_libraries\(core PUBLIC GLESv3 EGL\)/);
  // prepare_melonds.py refuses a modified checkout, so the port must live in Retra's files.
  assert.match(read('tools/prepare_melonds.py'), /tracked local modifications/);
});

test('GLES shim maps every desktop-only call melonDS renderer makes', () => {
  const shim = read('app/src/main/cpp/ds_gl/retra_gles_shim.h');
  assert.match(shim, /#include <GLES3\/gl3\.h>/);
  for (const fn of ['DepthRange', 'ClearDepth', 'DrawBuffer', 'MapBuffer', 'UnmapBuffer', 'ReadPixels',
    'TexImage2D', 'TexSubImage2D', 'FramebufferTexture', 'ColorMaski', 'BindFragDataLocation']) {
    assert.match(shim, new RegExp(`#define gl${fn} retra_gl::${fn}\\b`), fn);
  }
  const impl = read('app/src/main/cpp/ds_gl/ds_gles_shim.cpp');
  // Indexed colour masks come from ES 3.2 or the EXT/OES extension; without them HD is unavailable.
  // Only a name the driver reports is looked up (eglGetProcAddress may hand out stubs).
  assert.match(impl, /if \(major > 3 \|\| \(major == 3 && minor >= 2\)\) \{\n\s*entryPoint = "glColorMaski";/);
  assert.match(impl, /"GL_EXT_draw_buffers_indexed"\) == 0\) entryPoint = "glColorMaskiEXT"/);
  assert.match(impl, /"GL_OES_draw_buffers_indexed"\) == 0\) entryPoint = "glColorMaskiOES"/);
  // The DS palette (1_5_5_5_REV) is repacked as ES RGB5_A1 / 5_5_5_1 with the same normalised values.
  assert.match(impl, /GL_UNSIGNED_SHORT_5_5_5_1/);
  // BGRA reads become RGBA reads with a red/blue swap.
  assert.match(impl, /::glReadPixels\(x, y, width, height, GL_RGBA, type, pixels\)/);
});

test('shader translator targets GLSL ES 3.00 with explicit output locations and a host check', () => {
  const translate = read('app/src/main/cpp/ds_gl/ds_gl_translate.cpp');
  assert.match(translate, /#version 300 es\\n/);
  assert.match(translate, /precision highp usampler2D;/);
  assert.match(translate, /layout\(location = /);
  const support = read('app/src/main/cpp/ds_gl/ds_gl_support.cpp');
  assert.match(support, /TranslateShaderToGles\(vs, false, \{\}\)/);
  assert.match(support, /TranslateShaderToGles\(fs, true, outputs\)/);
  // CI compiles and links every translated program with glslang.
  const workflow = read('.github/workflows/regression.yml');
  assert.match(workflow, /bash tools\/ds-gles-shaders\/check\.sh/);
  assert.equal(workflow, read('regression.yml'));
  const validator = read('tools/ds-gles-shaders/validate_ds_gles_shaders.cpp');
  for (const name of ['kClearFS', 'kRenderFS_ZO', 'kRenderFS_WSM', 'kFinalPassEdgeFS', 'kFinalPassFogFS', 'kCompositorFS_Nearest']) {
    assert.match(validator, new RegExp(name));
  }
  assert.match(validator, /EEsProfile/);
});

test('DS core picks the OpenGL renderer for 2-4x and falls back to software 3D', () => {
  const core = read('app/src/main/cpp/ds_core.cpp');
  assert.match(core, /int gRenderScale = 2;/);
  assert.match(core, /key == "retra\.ds\.resolution"/);
  assert.match(core, /if \(scale > 1 && retra_ds_hd::ensureContext\(\)\)/);
  assert.match(core, /GLRenderer::New\(\)/);
  assert.match(core, /nds\.GPU\.SetRenderer3D\(std::make_unique<SoftRenderer>\(\)\)/);
  // Threaded 3D only applies to the software renderer.
  assert.match(core, /if \(current\.Accelerated\) return;/);
  // HD frames are laid out at the render scale and capped so they stay cheap to stream.
  assert.match(core, /constexpr long MAX_HD_FRAME_PIXELS = 1024L \* 1536L;/);
  assert.match(core, /composeFor\(gLayout, gSwap, gGap, s\.gl \? s\.scale : 1\)/);
  // Only the final frame of a fast-forward slice is composed and read back,
  // through pixel-buffer objects: direct at first, pipelined when frames run
  // over budget and in fast-forward.
  assert.match(core, /void runFrame\(uint32_t keys, bool present\)/);
  assert.match(core, /retra_ds_hd::compose\(width, height, s\.scale, top, bottom\)/);
  assert.match(core, /const bool pipelined = s\.pipelined \|\| turbo;/);
  assert.match(core, /retra_ds_hd::readPrevious\(/);
  assert.match(core, /retra_ds_hd::readLatest\(/);
  const nativeLib = read('app/src/main/cpp/native-lib.cpp');
  assert.match(nativeLib, /retra_ds::runFrame\(heldKeys \| tappedKeys, captureVideo == JNI_TRUE && i == frames - 1\)/);
  assert.doesNotMatch(nativeLib, /retra_ds::runFrames\(1,/);
  // Every entry that can touch melonDS's GL objects holds the context.
  for (const fn of ['shutdown', 'reset', 'saveState', 'loadState']) {
    // The multi-line definition (the 32-bit stubs are one-liners).
    const body = new RegExp(`\\n(?:bool|void) ${fn}\\([^)]*\\) \\{\\n([\\s\\S]*?)\\n\\}\\n`).exec(core);
    assert.ok(body, fn);
    assert.match(body[1], /retra_ds_hd::Scope gl;/, fn);
  }
  const hd = read('app/src/main/cpp/ds_gl/ds_hd.cpp');
  assert.match(hd, /EGL_CONTEXT_CLIENT_VERSION, 3/);
  assert.match(hd, /eglCreatePbufferSurface/);
  assert.match(hd, /194\.0f \/ rows/); // bottom screen starts 2 rows (x scale) below the top one
  assert.match(hd, /GL_PIXEL_PACK_BUFFER/);
  assert.match(hd, /glFenceSync\(GL_SYNC_GPU_COMMANDS_COMPLETE, 0\)/);
  assert.match(hd, /glMapBufferRange\(GL_PIXEL_PACK_BUFFER/);
});

test('DS touch never takes the core lock; rewind and cheats work on DS', () => {
  const core = read('app/src/main/cpp/ds_core.cpp');
  const nativeLib = read('app/src/main/cpp/native-lib.cpp');
  const touchJni = /Java_com_retra_emulator_DsNative_dsTouch\([\s\S]*?\n\}/.exec(nativeLib)[0];
  assert.doesNotMatch(touchJni, /lock_guard/);
  assert.match(core, /void applyPendingTouch\(Session& s\)/);
  assert.match(core, /gTouchPress\.exchange\(0/); // a tap shorter than a frame still lands
  // Rewind: DS snapshots once a second, routed by the shared JNI entry points.
  assert.match(core, /constexpr int64_t REWIND_INTERVAL_MS = 1000;/);
  assert.match(core, /captureRewind\(s\);/);
  assert.match(nativeLib, /if \(retra_ds::active\(\)\) return static_cast<jint>\(retra_ds::rewindAvailableSeconds\(\)\);/);
  assert.match(nativeLib, /retra_ds::rewindBySeconds\(static_cast<int>\(seconds\)\)/);
  // Action Replay DS accepts 16-digit pairs and label lines.
  assert.match(core, /if \(longestHexRun >= 8\) return false;/);
  // GB/GBA-only Link rows are hidden for DS games.
  const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');
  assert.match(gameplay, /\} else if \(!isDsSession\(\)\) \{\n[\s\S]*?"Link remote"/);
  const cheats = read('app/src/main/java/com/retra/emulator/CheatController.kt');
  assert.match(cheats, /row\.setOnLongClickListener \{[\s\S]*?showCheatActions\(dialog, cheat\)/);
  assert.match(cheats, /listOf\("Rename", "Edit code", "Delete"\)/);
});

test('Resolution setting: default Auto, settings pages and in-game menu', () => {
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  assert.match(ds, /const val RESOLUTION = "ds_resolution_v1"/);
  assert.match(ds, /const val DEFAULT_RESOLUTION = RESOLUTION_AUTO/);
  assert.match(ds, /"dsResolution" -> editor\.putInt\(RESOLUTION, value\.toIntOrNull\(\)\?\.coerceIn\(0, 4\)/);
  assert.match(ds, /setCoreConfigOption\("retra\.ds\.resolution", dsRequestedScale\(\)\.toString\(\)\)/);
  assert.match(ds, /internal fun MainActivity\.autoDsScale\(\): Int/);
  // A resolution change goes through syncDsLayout, which pauses emulation while the frame size changes.
  assert.match(ds, /\$\{prefs\.getInt\(DsPrefs\.SCREEN_GAP, 0\)\}\/\$\{dsRequestedScale\(\)\}"/);
  assert.match(ds, /addMenuAction\(parent, "Resolution", dsResolutionSummary\(\)\)/);
  assert.match(ds, /@JvmStatic external fun dsRenderScale\(\): Int/);
  assert.match(read('app/src/main/cpp/native-lib.cpp'), /Java_com_retra_emulator_DsNative_dsRenderScale/);

  const html = read('app/src/main/assets/retra/index.html');
  assert.match(html, /data-ds-choice="dsResolution"[\s\S]*?<strong>Resolution<\/strong>/);

  // The settings page shows when the running game renders below the chosen scale.
  const elements = {};
  const document = {
    getElementById: id => elements[id] || null,
    querySelectorAll: selector => {
      const key = /data-ds-label="(\w+)"/.exec(selector)?.[1];
      if (!key) return [];
      elements[`label-${key}`] ||= {textContent: ''};
      return [elements[`label-${key}`]];
    }
  };
  const state = {dsResolution: '4', dsRenderScale: 2};
  const window = {AndroidBridge: {getSettingsState: () => JSON.stringify(state), setSetting: () => {}}};
  vm.runInContext(read('app/src/main/assets/retra/ds-settings-ui.js'),
    vm.createContext({window, document, localStorage: {setItem() {}}, console}));
  assert.equal(elements['label-dsResolution'].textContent, '4× HD · running at 2×');
  // Display page also offers it.
  assert.match(html, /id="displayDsResolutionBtn"/);
});

test('Auto resolution names the scale it picks for this phone', () => {
  const elements = {};
  const document = {
    getElementById: id => elements[id] || null,
    querySelectorAll: selector => {
      const key = /data-ds-label="(\w+)"/.exec(selector)?.[1];
      if (!key) return [];
      elements[`label-${key}`] ||= {textContent: ''};
      return [elements[`label-${key}`]];
    }
  };
  const state = {dsResolution: '0', dsAutoScale: 3, dsRenderScale: 0};
  const window = {AndroidBridge: {getSettingsState: () => JSON.stringify(state), setSetting: () => {}}};
  vm.runInContext(read('app/src/main/assets/retra/ds-settings-ui.js'),
    vm.createContext({window, document, localStorage: {setItem() {}}, console}));
  assert.equal(elements['label-dsResolution'].textContent, 'Auto · 3× HD');
});
