const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const core = read('app/src/main/cpp/nds/retra_nds.cpp');
const melon = read('app/src/main/cpp/nds/nds_melonds.cpp');
const fnBody = (src, signature) => {
  const start = src.indexOf(signature);
  assert.ok(start >= 0, signature);
  return src.slice(start, src.indexOf('\n}\n', start));
};
const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
const audio = read('app/src/main/java/com/retra/emulator/AudioController.kt');

test('DS audio is collected after every frame so turbo slices cannot overflow melonDS FIFO', () => {
  assert.match(core, /core\.runFrame\(in\);\n\s*\}\n\s*collectAudio\(s\);/);
  assert.match(melon, /nds\.RunFrame\(\);[\s\S]*?collectAudio\(\);/);
  assert.match(melon, /spu\.ReadOutput\(audio_\.data\(\) \+ old, available\)/);
  // Each frame's audio goes into a lock-free ring; readAudio reads the ring,
  // never a core, so the audio thread never waits behind a frame.
  assert.match(core, /ringPush\(s\.audio\.data\(\), static_cast<size_t>\(frames\)\)/);
  const readAudio = fnBody(core, 'size_t readAudio(');
  assert.doesNotMatch(readAudio, /ReadOutput|takeAudio|gSession/);
  assert.match(readAudio, /pullRing\(a\);/);
});

test('DS speed audio uses band-limited conversion, not a box average or linear interpolation', () => {
  const dsp = read('app/src/main/cpp/nds/nds_audio_dsp.h');
  assert.match(dsp, /static constexpr int ZERO_CROSSINGS = 8;/);
  assert.match(dsp, /half_ = static_cast<int>\(std::ceil\(ZERO_CROSSINGS \* factor\)\)/);
  assert.match(dsp, /const double cutoff = 0\.92 \/ factor;/);
  // The kernel depends on max(1, ratio): slow motion is anti-imaged, fast-forward anti-aliased.
  assert.match(dsp, /const double factor = std::max\(1\.0, ratio\);/);
  assert.match(core, /#include "nds_audio_dsp\.h"/);
  assert.match(core, /a\.resampler\.process\(in, frames, speed, output, maxFrames, &drop\)/);
  assert.doesNotMatch(core, /audioScratch|audioPhase|decimateAudio|audioPosition/);
});

test('DS output is full 16-bit and audio state resets with the machine', () => {
  assert.match(melon, /args\.BitDepth = AudioBitDepth::_16Bit;/);
  // Anything that replaces the machine drops the core's audio and makes the
  // reader start over (afterStateChange); discardAudio asks for the same.
  const after = fnBody(core, 'void afterStateChange(');
  assert.match(after, /s\.core->dropAudio\(\);/);
  assert.match(after, /gAudioFlush\.fetch_add\(1/);
  for (const fn of ['bool reset()', 'bool loadKeepingSave(']) {
    assert.match(fnBody(core, fn), /afterStateChange\(s\);/, fn);
  }
  assert.match(fnBody(core, 'bool rewindBySeconds('), /loadKeepingSave\(s, /);
  assert.match(fnBody(core, 'bool loadState('), /loadKeepingSave\(s, /);
  assert.match(fnBody(core, 'void discardAudio()'), /gAudioFlush\.fetch_add\(1/);
});

test('DS Speed Mode runs at the speed the phone can hold and paces audio by it', () => {
  assert.match(session, /val dsSpeed = if \(currentPlatform == PLATFORM_DS\) DsSpeedController\(frameTimeNs\) else null/);
  assert.match(session, /pacedSpeed = if \(turbo && dsSpeed != null\) dsSpeed\.begin\(speed\) else speed/);
  assert.match(session, /dsSpeed\.onSlice\(speed, framesThisSlice, totalWorkNs\)[\s\S]*turboSlicePlanner\.reset\(pacedSpeed, frameTimeNs, turboSliceHz\(speed\)\)/);
  assert.match(session, /turboAudioSpeed = if \(turbo\) dsSpeed\?\.audioSpeed else null/);
  assert.match(session, /dsSpeed\?\.onNormalFrame\(totalWorkNs\)/);
  assert.match(audio, /turboAudioSpeed\?\.coerceIn\(1\.0, normalizedSpeed\) \?: normalizedSpeed/);
  assert.match(audio, /transformMode == MODE_TURBO && !pacedTurboAudio/);
});

test('DS audio follows the real Android output clock (first game after launch was 8% short)', () => {
  const readAudio = fnBody(core, 'size_t readAudio(int16_t* output, size_t maxFrames, double speed, unsigned outputRate)');
  assert.match(readAudio, /if \(outputRate >= 8000 && outputRate != gAppliedRate\.load\(/);
  assert.match(readAudio, /gWantedRate\.store\(outputRate/);
  // The emulation thread applies it before its next frame.
  assert.match(fnBody(core, 'void applyAudioRequests('), /s\.core->setOutputRate\(wanted\);/);
  assert.match(melon, /nds_->SPU\.SetOutputSampleRate\(static_cast<double>\(rate\)\)/);
});

test('DS at 1x catches up on late frames hidden instead of dropping time', () => {
  const pacer = read('app/src/main/java/com/retra/emulator/EmulationFramePacer.kt');
  assert.match(pacer, /fun waitForNext\(frameDurationNanos: Long, precisionWindowNanos: Long\): Boolean/);
  assert.match(pacer, /if \(remaining <= -frameDurationNanos\) return true/);
  assert.match(session, /if \(currentPlatform == PLATFORM_DS\) framePacer\.catchUpFrames = DS_CATCH_UP_FRAMES/);
  assert.match(session, /val hiddenCatchUpFrame = !turbo && !idleSlot && behindSchedule && hiddenInARow < DS_MAX_HIDDEN_IN_A_ROW/);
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

test('DS Speed Mode skips drawing hidden frames and takes the GL context once per slice', () => {
  const nativeLib = read('app/src/main/cpp/native-lib.cpp');
  assert.match(nativeLib, /retra_nds::beginSlice\(\);\n\s*int result = retra_nds::FRAME_NONE;\n\s*for \(int i = 0; i < frames; \+\+i\) \{[\s\S]*?\n\s*\}\n\s*retra_nds::endSlice\(\);/);
  // Only the last frame is drawn; the one before it starts the last one's 3D.
  assert.match(nativeLib, /const bool shown = capture && i == frames - 1;/);
  assert.match(nativeLib, /retra_nds::runFrame\(heldKeys \| tappedKeys, shown, i >= frames - 2,/);
  // Hidden frames run their game logic in full but skip 2D and 3D drawing (PokeDaisy's melonDS patch).
  assert.match(melon, /nds\.GPU\.SkipDraw = !draw;/);
  assert.match(melon, /nds\.GPU\.SkipDrawNext = !drawNext;/);
  assert.match(melon, /const bool draw = in\.draw && !nds\.GPU\.SkippingFrame;/);
  // The composed frame keeps the chosen size at the render scale.
  assert.match(core, /s\.composition = composeFor\(gLayout, gSwap, gGap, scale\);/);
});

test('the in-game menu shows the speed a DS game really reaches', () => {
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');
  assert.match(ds, /val digits = if \(reached < 1\.0\) "%\.2f" else "%\.1f"/);
  assert.match(ds, /this phone reaches \$\{String\.format\(java\.util\.Locale\.US, digits, reached\)\}×/);
  assert.match(gameplay, /else speedModeSummary\(\)/);
  assert.match(session, /dsSpeedMeter\?\.let \{\s*it\.onFrames\(framesThisSlice\)\s*dsState\.reachedSpeed = it\.speed/);
});
