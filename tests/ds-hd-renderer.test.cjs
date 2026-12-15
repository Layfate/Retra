const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const exists = p => fs.existsSync(path.join(root, p));
const fnBody = (src, signature) => {
  const start = src.indexOf(signature);
  assert.ok(start >= 0, signature);
  return src.slice(start, src.indexOf('\n}\n', start));
};

const cmake = read('app/src/main/cpp/CMakeLists.txt');
const nativeLib = read('app/src/main/cpp/native-lib.cpp');
const core = read('app/src/main/cpp/nds/retra_nds.cpp');
const melon = read('app/src/main/cpp/nds/nds_melonds.cpp');
const dsperate = read('app/src/main/cpp/nds/nds_dsperate.cpp');
const gl = read('app/src/main/cpp/nds/nds_gl.cpp');

test('the old DS backend (shim, shader translator, readback HD) is gone', () => {
  for (const file of ['app/src/main/cpp/ds_core.cpp', 'app/src/main/cpp/ds_core.h', 'app/src/main/cpp/ds_platform.cpp',
    'app/src/main/cpp/ds_gl', 'app/src/main/cpp/ds_audio_dsp.h', 'tools/ds-gles-shaders']) {
    assert.ok(!exists(file), file);
  }
  assert.doesNotMatch(cmake, /\bds_core\.cpp|\bds_gl\b|retra_gles_shim|RETRA_DS_ENABLED/);
  assert.doesNotMatch(nativeLib, /retra_ds::|ds_core\.h/);
  const workflow = read('.github/workflows/regression.yml');
  assert.doesNotMatch(workflow, /ds-gles-shaders/);
  assert.equal(workflow, read('regression.yml'));
});

test('melonDS is built with PokeDaisy patches: OpenGL ES 3.2 renderer, frame skip, plain NDS::Current', () => {
  for (const patch of ['melonds-pokedaisy.patch', 'melonds-pokedaisy-mmap.patch', 'melonds-pokedaisy-metal.patch']) {
    assert.ok(exists(`third_party/patches/${patch}`), patch);
  }
  const main = read('third_party/patches/melonds-pokedaisy.patch');
  assert.match(main, /SkipDrawNext/);
  assert.match(main, /BlitHook/);
  const prepare = read('tools/prepare_melonds.py');
  assert.match(prepare, /"melonds-pokedaisy\.patch",\n\s*"melonds-pokedaisy-mmap\.patch",\n\s*"melonds-pokedaisy-metal\.patch",/);
  assert.match(prepare, /"apply", "--check"/);
  assert.match(prepare, /"reset", "--hard", revision/);
  // melonDS's own desktop GL switch stays off; Retra adds the renderer against GLES 3.2.
  assert.match(cmake, /set\(ENABLE_OGLRENDERER OFF CACHE BOOL "" FORCE\)/);
  for (const file of ['GPU_OpenGL.cpp', 'GPU3D_OpenGL.cpp', 'OpenGLSupport.cpp']) {
    assert.match(cmake, new RegExp(`\\$\\{RETRA_MELONDS_SOURCE_DIR\\}/src/${file.replace('.', '\\.')}`));
  }
  assert.match(cmake, /MELONDS_GLES/);
  assert.match(cmake, /MELONDS_GL_HEADER=<GLES3\/gl32\.h>/);
  assert.match(cmake, /target_link_libraries\(core PUBLIC GLESv3 EGL\)/);
  // An unpatched checkout fails the configure instead of building the old renderer.
  assert.match(cmake, /string\(FIND "\$\{RETRA_MELONDS_GPU_H\}" "SkipDrawNext" RETRA_MELONDS_PATCHED\)/);
  assert.match(cmake, /message\(FATAL_ERROR "third_party\/melonDS is not patched for Retra/);
});

test('melonDS runs its ARM64 JIT with fast memory, off only where it cannot work', () => {
  assert.match(cmake, /set\(ENABLE_JIT ON CACHE BOOL "" FORCE\)/);
  assert.match(melon, /args\.JIT = JITArgs\{32, true, true, options\.fastMemory && !translated\};/);
  assert.match(melon, /__system_property_get\("ro\.product\.cpu\.abi", abi\)/);
  assert.match(core, /bool gFastMemory = true;/);
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  assert.match(ds, /const val FAST_MEMORY_DEFAULT = true/);
  assert.match(ds, /set\("retra\.ds\.fastmem", if \(prefs\.getBoolean\(DsPrefs\.FAST_MEMORY, DsPrefs\.FAST_MEMORY_DEFAULT\)\) "1" else "0"\)/);
  // Software 3D on melonDS's render thread beside the emulation.
  assert.match(melon, /SetThreaded\(threaded3D_, nds_->GPU\)/);
});

test('DSperate is the default core and the one 32-bit phones run', () => {
  assert.match(read('third_party/dsperate.lock'), /repository=https:\/\/github\.com\/beebono\/DSperate\.git/);
  assert.ok(exists('tools/prepare_dsperate.py'));
  assert.match(cmake, /ANDROID_ABI STREQUAL "armeabi-v7a"/);
  assert.match(cmake, /include\("\$\{CMAKE_CURRENT_SOURCE_DIR\}\/nds\/dsperate\.cmake"\)/);
  const glue = read('app/src/main/cpp/nds/dsperate.cmake');
  assert.match(glue, /set\(DSPERATE_HOST_ARM32 ON\)/);
  assert.match(glue, /dsperate_android\.h/);
  assert.match(dsperate, /ds::jit::attach\(\*nds_, true, true\)/);
  assert.match(dsperate, /n\.gpu\.set_frame_skip\(!drawNext\);/);
  // A save of another size is never cut or padded and written back.
  assert.match(dsperate, /load_save\(save\.data\(\), save\.size\(\)\)\.fitted/);
  // The user picks the core (applies to the next game); auto = DSperate where built.
  assert.match(core, /key == "retra\.ds\.core"/);
  assert.match(core, /return dsperateBuilt\(\) \? CORE_DSPERATE : CORE_MELONDS;/);
  // A save state boots the core that made it, so switching cores never
  // restarts a game; Reset then moves it onto the chosen core with the .sav.
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
  assert.match(ds, /fun dsStateCore\(file: java\.io\.File\): Int/);
  assert.match(ds, /fun MainActivity\.prepareDsCoreForLaunch\(state: java\.io\.File\?\)/);
  assert.match(ds, /fun MainActivity\.restartDsOnChosenCore\(\): Boolean/);
  assert.match(session, /prepareDsCoreForLaunch\(launchState\)/);
  assert.match(session, /if \(isDsRom\) restoreDsCoreChoice\(\)/);
  // HD adapts to the phone by default.
  assert.match(ds, /prefs\.getInt\(DsPrefs\.rendererKey\(romId\), DsPrefs\.AUTO_SCALE\)/);
  assert.match(ds, /fun MainActivity\.dsAdaptiveScale\(\): Int/);
  assert.match(read('.github/workflows/regression.yml'), /python3 tools\/prepare_dsperate\.py/);
});

test('HD frames go straight from melonDS to the game view SurfaceTexture, no readback', () => {
  // Our own EGL context, ES 3.2 first; window surface swap interval 0 so the
  // SurfaceTexture always holds the newest frame.
  assert.match(gl, /EGL_CONTEXT_MAJOR_VERSION_KHR|EGL_CONTEXT_CLIENT_VERSION/);
  assert.match(gl, /eglCreateWindowSurface/);
  assert.match(gl, /eglSwapInterval\(gl\.dpy, 0\)/);
  assert.match(gl, /r->BlitHook = onBlit;/);
  assert.match(gl, /bool present\(NDS& nds, const Layout& layout\)/);
  // The facade presents, and reads back only without a visible surface.
  const run = fnBody(core, 'FrameResult runFrame(');
  assert.match(run, /if \(core\.presentGpu\(toLayout\(c\)\)\) \{/);
  assert.match(run, /return FRAME_SURFACE;/);
  assert.match(run, /core\.readbackGpu\(toLayout\(c\), reinterpret_cast<uint32_t\*>\(pixels\)\)/);
  // JNI hands the view's Surface to the core and reports where each frame went.
  assert.match(nativeLib, /ANativeWindow_fromSurface\(env, surface\)/);
  assert.match(nativeLib, /Java_com_retra_emulator_DsNative_dsLastFrame/);
  assert.match(nativeLib, /Java_com_retra_emulator_DsNative_dsCaptureFrame/);
  // No JNI critical section is held while a frame is emulated.
  const turbo = /Java_com_retra_emulator_MainActivity_runTurboSlice\([\s\S]*?\n\}\n/.exec(nativeLib)[0];
  assert.doesNotMatch(turbo.slice(turbo.indexOf('retra_nds::active()'), turbo.indexOf('if (!core)')), /GetPrimitiveArrayCritical/);
  // Kotlin: a SurfaceTexture on the GL view, copied GPU-side into the shader pipeline's input.
  const view = read('app/src/main/java/com/retra/emulator/ShaderGameView.kt');
  assert.match(view, /SurfaceTexture\(dsOesTexture\)/);
  assert.match(view, /DsNative\.dsSetSurface\(surface\)/);
  assert.match(view, /if \(reusableMailboxFrame\.external\) \{\n\s*return copyDsFrame\(/);
  assert.match(view, /samplerExternalOES/);
  assert.match(view, /val enabled = surfaceAlive && isShown && rendererImpl\.hasDsSurface\(\)/);
  const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
  assert.match(session, /framePublishResult\.external = dsFrame == DsNative\.FRAME_SURFACE/);
  // Snapshots (state thumbnails, shader switch) read such a frame back.
  assert.match(read('app/src/main/java/com/retra/emulator/GameplayController.kt'), /copyPresentedOrLatest\(\)\?\.withDsPixels\(\)/);
});

test('DS core picks the GPU renderer for 2-4x and falls back to software 3D', () => {
  assert.match(core, /int gRenderScale = 2;/);
  assert.match(core, /key == "retra\.ds\.resolution"/);
  assert.match(gl, /GLRenderer::New\(\)/);
  assert.match(gl, /nds\.GPU\.SetRenderer3D\(std::make_unique<SoftRenderer>\(\)\)/);
  // HD frames are laid out at the render scale and capped.
  assert.match(core, /constexpr long MAX_HD_FRAME_PIXELS = 1024L \* 1536L;/);
  // Every melonDS entry that can touch its GL objects holds the context.
  for (const fn of ['bool saveState(std::vector<uint8_t>& out)', 'bool loadState(const uint8_t* data, size_t size)', 'void reset()']) {
    assert.match(fnBody(melon, fn), /gl::Scope scope;/, fn);
  }
  assert.match(fnBody(core, 'FrameResult runFrame('), /if \(core\.usesGl\(\) && !gSliceGl\) scope\.emplace\(\);/);
});

test('DS touch never takes the core lock; rewind and cheats work on DS', () => {
  const touchJni = /Java_com_retra_emulator_DsNative_dsTouch\([\s\S]*?\n\}/.exec(nativeLib)[0];
  assert.doesNotMatch(touchJni, /lock_guard/);
  assert.match(core, /void takeTouch\(Session& s\)/);
  assert.match(core, /gTouchPress\.exchange\(0/); // a tap shorter than a frame still lands
  // Rewind: DS snapshots once a second, routed by the shared JNI entry points.
  assert.match(core, /constexpr int64_t REWIND_INTERVAL_MS = 1000;/);
  assert.match(core, /captureRewind\(s\);/);
  assert.match(nativeLib, /if \(retra_nds::active\(\)\) return static_cast<jint>\(retra_nds::rewindAvailableSeconds\(\)\);/);
  assert.match(nativeLib, /retra_nds::rewindBySeconds\(static_cast<int>\(seconds\)\)/);
  // Action Replay DS accepts 16-digit pairs and label lines.
  assert.match(core, /if \(longestHexRun >= 8\) return false;/);
  // GB/GBA-only Link rows are hidden for DS games.
  const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');
  assert.match(gameplay, /\} else if \(!isDsSession\(\)\) \{\n[\s\S]*?"Link remote"/);
  const cheats = read('app/src/main/java/com/retra/emulator/CheatController.kt');
  assert.match(cheats, /row\.setOnLongClickListener \{[\s\S]*?showCheatActions\(dialog, cheat\)/);
  assert.match(cheats, /listOf\("Rename", "Edit code", "Delete"\)/);
});

test('DS audio reads never wait for the core lock', () => {
  for (const fn of ['readAudioSamples(', 'readAudioSamplesAtSpeed(']) {
    const body = new RegExp(`Java_com_retra_emulator_MainActivity_${fn.replace('(', '\\(')}[\\s\\S]*?\\n\\}\\n`).exec(nativeLib)[0];
    const ds = body.indexOf('if (retra_nds::active()) return readDsAudio(');
    const lock = body.indexOf('std::lock_guard<std::mutex> lock(coreMutex);');
    assert.ok(ds > 0 && lock > ds, fn);
  }
  assert.match(nativeLib, /gDsAudioOutputRate\.store\(requestedAudioOutputRateLocked\(\)/);
});

test('battery saves are written off the emulation thread, whole, and survive state loads', () => {
  const save = read('app/src/main/cpp/nds/nds_save.h');
  assert.match(save, /mkstemp/);
  assert.match(save, /fsync\(fd\)/);
  assert.match(save, /std::rename\(temporary\.c_str\(\), destination\.c_str\(\)\)/);
  assert.match(core, /class SaveWriter/);
  assert.match(core, /constexpr int SAVE_QUIET_FRAMES = 30;/);
  // A game closed mid-save gets a moment to finish writing it.
  assert.match(fnBody(core, 'void shutdown()'), /SAVE_FINISH_FRAMES/);
  // Loading a state or rewinding keeps the player's newest battery save.
  const keep = fnBody(core, 'bool loadKeepingSave(');
  assert.match(keep, /std::vector<uint8_t> save = s\.core->saveData\(\);/);
  assert.match(keep, /s\.core->restoreSave\(save\);/);
});

test('save states name their core and cart; old melonDS states still load safely', () => {
  assert.match(core, /constexpr uint32_t STATE_MAGIC = 0x53444E52u;/);
  assert.match(core, /constexpr uint32_t MELONDS_RAW_MAGIC = 0x4E4C454Du;/);
  const load = fnBody(core, 'bool loadState(const char* path)');
  assert.match(load, /if \(h\.core != s\.core->id\(\)\) \{/);
  assert.match(load, /if \(h\.gameCode != s\.core->gameCode\(\) \|\| h\.headerCrc != s\.core->headerCrc\(\)\) \{/);
  assert.match(load, /magic == MELONDS_RAW_MAGIC && s\.core->id\(\) == CORE_MELONDS/);
  // melonDS puts the machine back when a state does not load.
  // (Quick loads and rewinds share restore(): a copy taken first goes back on failure.)
  assert.match(fnBody(melon, 'bool loadState(const uint8_t* data, size_t size)'), /return restore\(data, size, false, 1\);/);
  const melonRestore = fnBody(melon, 'bool restore(const uint8_t* data, size_t size, bool compact, u32 stateShift)');
  assert.match(melonRestore, /if \(!loaded\) \{[\s\S]*Savestate back\(backup_\.data\(\), static_cast<u32>\(backupLength\), false\);\s*if \(!back\.Error\) nds_->DoSavestate\(&back\);/);
  // DSperate loads into a fresh machine and swaps it in only on success.
  assert.match(fnBody(dsperate, 'bool loadState(const uint8_t* data, size_t size)'), /auto next = boot\(\);/);
});



test('PokeDaisy attribution is kept where its license requires it', () => {
  const line = 'Based on PokeDaisy by Lidor Itzhari - https://pokedaisy.com';
  assert.ok(read('THIRD_PARTY_NOTICES.md').includes(line));
  assert.ok(read('README.md').includes(line));
  assert.ok(read('app/src/main/assets/retra/index.html').includes(line));
});
