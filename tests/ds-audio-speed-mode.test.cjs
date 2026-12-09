const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const core = read('app/src/main/cpp/ds_core.cpp');
const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
const audio = read('app/src/main/java/com/retra/emulator/AudioController.kt');

test('DS audio is collected after every frame so turbo slices cannot overflow melonDS FIFO', () => {
  assert.match(core, /nds\.RunFrame\(\);\n\s*collectAudio\(s\);/);
  assert.match(core, /spu\.ReadOutput\(s\.audio\.data\(\) \+ old, available\)/);
  // readAudio reads Retra's buffer, never melonDS's small FIFO directly.
  const readAudio = /size_t readAudio\([\s\S]*?\n}\n/.exec(core)[0];
  assert.doesNotMatch(readAudio, /spu\.ReadOutput/);
});

test('DS speed audio uses band-limited conversion, not a box average or linear interpolation', () => {
  const dsp = read('app/src/main/cpp/ds_audio_dsp.h');
  assert.match(dsp, /static constexpr int ZERO_CROSSINGS = 8;/);
  assert.match(dsp, /half_ = static_cast<int>\(std::ceil\(ZERO_CROSSINGS \* factor\)\)/);
  assert.match(dsp, /const double cutoff = 0\.92 \/ factor;/);
  // The kernel depends on max(1, ratio): slow motion is anti-imaged, fast-forward anti-aliased.
  assert.match(dsp, /const double factor = std::max\(1\.0, ratio\);/);
  assert.match(core, /#include "ds_audio_dsp\.h"/);
  assert.match(core, /s\.resampler\.process\(in, frames, speed, output, maxFrames, &drop\)/);
  assert.doesNotMatch(core, /audioScratch|audioPhase|decimateAudio|audioPosition/);
});

test('DS output is full 16-bit and audio state resets with the machine', () => {
  assert.match(core, /args\.BitDepth = AudioBitDepth::_16Bit;/);
  // The real implementations follow the 32-bit stubs.
  const melon = core.slice(core.indexOf('using namespace melonDS;'));
  for (const fn of ['bool reset() {', 'bool loadState(', 'bool rewindBySeconds(', 'void discardAudio() {']) {
    const start = melon.indexOf(fn);
    assert.ok(start >= 0, fn);
    const body = melon.slice(start, melon.indexOf('\n}\n', start));
    assert.match(body, /clearAudio\(/, fn);
  }
});

test('DS Speed Mode runs at the speed the phone can hold and paces audio by it', () => {
  assert.match(session, /val dsSpeed = if \(currentPlatform == PLATFORM_DS\) DsSpeedController\(frameTimeNs\) else null/);
  assert.match(session, /pacedSpeed = if \(turbo && dsSpeed != null\) dsSpeed\.begin\(speed\) else speed/);
  assert.match(session, /dsSpeed\.onSlice\(speed, framesThisSlice, totalWorkNs\)[\s\S]*turboSlicePlanner\.reset\(pacedSpeed, frameTimeNs, turboPresentationHz\)/);
  assert.match(session, /turboAudioSpeed = if \(turbo\) dsSpeed\?\.audioSpeed else null/);
  assert.match(session, /dsSpeed\?\.onNormalFrame\(totalWorkNs\)/);
  assert.match(audio, /turboAudioSpeed\?\.coerceIn\(1\.0, normalizedSpeed\) \?: normalizedSpeed/);
  assert.match(audio, /transformMode == MODE_TURBO && !pacedTurboAudio/);
});

test('DS audio follows the real Android output clock (first game after launch was 8% short)', () => {
  const readAudio = /size_t readAudio\(int16_t\* output, size_t maxFrames, double speed, unsigned outputRate\) \{[\s\S]*?\n}\n/.exec(core)[0];
  assert.match(readAudio, /if \(outputRate >= 8000 && outputRate != s\.outputRate\)/);
  assert.match(readAudio, /s\.nds->SPU\.SetOutputSampleRate\(static_cast<double>\(outputRate\)\)/);
});

test('DS at 1x catches up on late frames hidden instead of dropping time', () => {
  const pacer = read('app/src/main/java/com/retra/emulator/EmulationFramePacer.kt');
  assert.match(pacer, /fun waitForNext\(frameDurationNanos: Long, precisionWindowNanos: Long\): Boolean/);
  assert.match(pacer, /if \(remaining <= -frameDurationNanos\) return true/);
  assert.match(session, /if \(currentPlatform == PLATFORM_DS\) framePacer\.catchUpFrames = DS_CATCH_UP_FRAMES/);
  assert.match(session, /val hiddenCatchUpFrame = !turbo && behindSchedule && hiddenInARow < DS_MAX_HIDDEN_IN_A_ROW/);
  assert.match(session, /\} else if \(hiddenCatchUpFrame\) \{\n\s*runFrameNoVideo\(\)/);
  assert.match(session, /behindSchedule = framePacer\.waitForNext\(/);
});

test('DS starts with a larger audio buffer; GB/GBA keep the low-latency one', () => {
  assert.match(session, /audioController\.jitterTolerant = isDsRom\n\s*audioController\.configure\(romLoaded\)/);
  assert.match(audio, /DS_BASE_PREBUFFER_MS = 64/);
  assert.match(audio, /DS_BASE_TRACK_BUFFER_MS = 120/);
  const link = read('app/src/main/java/com/retra/emulator/MultiplayerController.kt');
  const configures = link.match(/audioController\.configure\(romLoaded\)/g).length;
  assert.equal(link.match(/audioController\.jitterTolerant = false/g).length, configures);
});

test('DS Speed Mode draws HD 3D at 2x and takes the GL context once per slice', () => {
  const nativeLib = read('app/src/main/cpp/native-lib.cpp');
  assert.match(core, /constexpr int FAST_FORWARD_GL_SCALE = 2;/);
  assert.match(core, /const int target = s\.fastForward \? std::min\(s\.scale, FAST_FORWARD_GL_SCALE\) : s\.scale;/);
  // The composed frame keeps the chosen size: only melonDS's 3D scale changes.
  assert.match(core, /s\.composition = composeFor\(gLayout, gSwap, gGap, s\.gl \? s\.scale : 1\)/);
  assert.match(nativeLib, /retra_ds::beginFastForwardSlice\(\);\n\s*for \(int i = 0; i < frames; \+\+i\) \{[\s\S]*?\n\s*\}\n\s*retra_ds::endFastForwardSlice\(\);/);
  assert.equal(nativeLib.match(/retra_ds::leaveFastForward\(\);/g).length, 2);
});

test('the in-game menu shows the speed a DS game really reaches', () => {
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');
  assert.match(ds, /this phone reaches \$\{String\.format\(java\.util\.Locale\.US, "%\.1f", reached\)\}×/);
  assert.match(gameplay, /else speedModeSummary\(\)/);
  assert.match(session, /if \(dsSpeed != null\) dsState\.reachedSpeed = dsSpeed\.reachedSpeed/);
});
