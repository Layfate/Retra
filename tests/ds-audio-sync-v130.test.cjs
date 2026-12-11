const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const core = read('app/src/main/cpp/nds/retra_nds.cpp');
const dsp = read('app/src/main/cpp/nds/nds_audio_dsp.h');
const audio = read('app/src/main/java/com/retra/emulator/AudioController.kt');
const rate = read('app/src/main/java/com/retra/emulator/AudioRateControl.kt');
const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
const perf = read('app/src/main/java/com/retra/emulator/DsPerformance.kt');
const pacer = read('app/src/main/java/com/retra/emulator/EmulationFramePacer.kt');

test('DS audio has dynamic rate control bounded to 0.5%', () => {
  assert.match(rate, /const val MAX_DEVIATION = 0\.005/);
  assert.match(rate, /factor = 1\.0 \+ maxDeviation \* error/);
  // DS only: GB/GBA never read through the rate-controlled path.
  assert.match(audio, /val rateFactor = if \(jitterTolerant\) \{[\s\S]*?rateControl\.update\(bufferedFrames\(\)\)/);
  assert.match(audio, /val nativeTurboResampling = normalizedSpeed > 1\.0 \|\| jitterTolerant/);
  assert.match(audio, /readSamplesAtSpeed\(nativeScratch, nativeSpeed\)/);
  // The level includes audio waiting inside AudioTrack, re-baselined after each flush.
  assert.match(rate, /pendingFrames = framesWritten - played/);
  assert.match(audio, /trackLevel\.pendingFrames/);
  assert.match(audio, /val nativeSpeed = when \{[\s\S]*?normalizedSpeed[\s\S]*?\} \* rateFactor/);
  assert.equal((audio.match(/try \{ (?:audioTrack\?|track)\.flush\(\) \} catch \(_: Exception\) \{\}\n\s*trackLevel\.rebaseline\(/g) || []).length, 3);
});

test('DS native read accepts slow motion, 1x with rate control and fast-forward', () => {
  const readAudio = /size_t readAudio\(int16_t\* output, size_t maxFrames, double speed, unsigned outputRate\)\s*\{[\s\S]*?\n}\n/.exec(core)[0];
  assert.match(readAudio, /std::clamp\(speed, retra_dsp::SincResampler::MIN_RATIO/);
  assert.doesNotMatch(readAudio, /speed <= 1\.0001/); // no bypass: 1x goes through rate control
  assert.match(dsp, /static constexpr double MIN_RATIO = 0\.1;/);
  // Phase-interpolated kernel (PHASES + 1 rows).
  assert.match(dsp, /kernel_\.assign\(static_cast<size_t>\(PHASES \+ 1\) \* taps_, 0\.0f\)/);
});

test('Keep pitch time-stretches DS Speed Mode and slow motion (WSOLA)', () => {
  assert.match(dsp, /class TimeStretch/);
  assert.match(core, /gKeepPitch\.load\(std::memory_order_relaxed\) && std::abs\(speed - 1\.0\) > 0\.04\n\s*\? ENGINE_STRETCH : ENGINE_RESAMPLE/);
  assert.match(core, /key == "retra\.ds\.keeppitch"/);
  assert.match(ds, /set\("retra\.ds\.keeppitch", if \(prefs\.getBoolean\(DsPrefs\.KEEP_PITCH, false\)\) "1" else "0"\)/);
  const ui = read('app/src/main/assets/retra/ds-settings-ui.js');
  assert.match(ui, /dsSpeedSound: \{/);
  assert.match(read('app/src/main/assets/retra/index.html'), /data-ds-choice="dsSpeedSound"/);
});

test('after an underrun DS restarts with half the prebuffer', () => {
  assert.match(audio, /if \(resumeAfterUnderrun && jitterTolerant\) \{\n\s*targetMs = \(targetMs \/ 2\)\.coerceAtLeast\(MIN_RESUME_PREBUFFER_MS\)/);
  assert.match(audio, /private fun noteUnderrun\(track: AudioTrack\) \{\n\s*underrunEvents\+\+\n\s*resumeAfterUnderrun = true/);
});

test('a DS state load or rewind resyncs the frame clock and audio', () => {
  assert.match(ds, /internal fun MainActivity\.requestDsResyncIfNeeded\(changed: Boolean\)/);
  assert.match(read('app/src/main/java/com/retra/emulator/GameplayController.kt'), /requestDsResyncIfNeeded\(ok\)/);
  assert.match(read('app/src/main/java/com/retra/emulator/GameplayEnhancementController.kt'), /requestDsResyncIfNeeded\(true\)/);
  assert.match(session, /if \(dsState\.resyncRequested\) \{[\s\S]*?framePacer\.reset\(\)[\s\S]*?audioController\.resync\(\)/);
});

test('DS performance overlay measures without allocating on the emulation thread', () => {
  assert.match(session, /dsPerf\?\.onSlice\(\n\s*framesThisSlice, totalWorkNs, hiddenCatchUpFrame,\n\s*framePacer\.reanchorCount \+ \(vsyncPacer\?\.reanchorCount \?: 0L\)/);
  assert.match(pacer, /reanchorCount\+\+/);
  const monitor = /internal class DsPerfMonitor[\s\S]*?\n}\n/.exec(perf)[0];
  assert.doesNotMatch(monitor, /String|format|buildString|listOf|arrayOf/);
  assert.match(perf, /private const val PERF_TAG = "RetraPerf"/);
  assert.match(ds, /"dsPerfOverlay" -> editor\.putBoolean\(PERF_OVERLAY, value\.toBoolean\(\)\)/);
  assert.match(session, /startDsPerfOverlay\(\)\n\s*emulatorRunning = true/);
  assert.match(session, /stopDsPerfOverlay\(\)/);
});

test('the DS DSP has host tests', () => {
  const host = read('tools/ds-audio-dsp-test/dsp_test.cpp');
  assert.match(host, /#include "nds_audio_dsp\.h"/);
  assert.match(host, /oldSlowLinear|oldBoxAverage/);
  assert.ok(fs.existsSync(path.join(root, 'app/src/test/java/com/retra/emulator/AudioRateControlTest.kt')));
});
