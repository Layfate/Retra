// DS frame-time spikes: the once-a-second rewind snapshot and the 3D thread.
// tools/ds-host-bench measures both before and after (see its bench.cpp).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const fnBody = (src, signature) => {
  const start = src.indexOf(signature);
  assert.ok(start >= 0, signature);
  return src.slice(start, src.indexOf('\n    }\n', start));
};

const core = read('app/src/main/cpp/nds/retra_nds.cpp');
const melon = read('app/src/main/cpp/nds/nds_melonds.cpp');
const backend = read('app/src/main/cpp/nds/nds_backend.h');
const dsperate = read('app/src/main/cpp/nds/nds_dsperate.cpp');
const platform = read('app/src/main/cpp/nds/nds_melonds_platform.cpp');
const cmake = read('app/src/main/cpp/CMakeLists.txt');
const prepare = read('tools/prepare_melonds.py');
const patch = read('third_party/patches/melonds-retra-compact-rewind.patch');

test('rewind snapshots leave out the main RAM a DS cannot address', () => {
  assert.match(patch, /\+    bool CompactSavestate = false;/);
  assert.match(patch, /\+    file->VarArray\(MainRAM, CompactSavestate \? MainRAMMask \+ 1 : MainRAMMaxSize\);/);
  assert.match(prepare, /"melonds-pokedaisy-metal\.patch",\n\s*"melonds-retra-compact-rewind\.patch",\n\)/);
  assert.match(cmake, /string\(FIND "\$\{RETRA_MELONDS_NDS_H\}" "CompactSavestate"/);
  // Save files keep melonDS's own format: only rewind and load backups are compact.
  assert.match(fnBody(melon, 'bool saveState(std::vector<uint8_t>& out) override'), /serialize\(scratch_, length, false, false\)/);
  assert.match(fnBody(melon, 'bool saveRewind('), /serialize\(buffer, length, true, true\)/);
  assert.match(melon, /bool loadState\(const uint8_t\* data, size_t size\) override \{ return restore\(data, size, false, 1\); \}/);
});

test('a snapshot is written once, straight into a recycled rewind buffer', () => {
  assert.match(backend, /virtual bool saveRewind\(std::vector<uint8_t>& buffer, size_t& length\)/);
  assert.match(backend, /virtual bool loadRewind\(const uint8_t\* data, size_t size\)/);
  const capture = core.slice(core.indexOf('void captureRewind('), core.indexOf('\n}\n', core.indexOf('void captureRewind(')));
  assert.match(capture, /s\.core->saveRewind\(bytes, length\)/);
  assert.doesNotMatch(capture, /saveState\(/);
  assert.doesNotMatch(fnBody(melon, 'bool saveRewind('), /assign\(/);
  assert.match(core, /if \(!loadKeepingSave\(s, selected->state\.data\(\), selected->length, true\)\) return false;/);
  // DSperate writes into the recycled buffer's memory too.
  assert.match(fnBody(dsperate, 'bool saveRewind('), /w\.data\(\)\.swap\(buffer\);/);
  // The full 16 seconds fit: 17 compact snapshots of about 7.5 MiB.
  assert.match(core, /constexpr size_t REWIND_MAX_BYTES = 128u \* 1024u \* 1024u;/);
});

test('taking a state with the CPU boost on keeps the JIT and the running clock', () => {
  const take = fnBody(melon, 'bool takeState(');
  assert.doesNotMatch(take, /setArm9Shift|ResetBlockCache|UpdateRegionTimings/);
  assert.match(take, /n\.ARM9Timestamp = timestamp;/);
  assert.match(take, /n\.ARM9Target = target;/);
  // Snapshots keep the clock they ran at, named in their last byte.
  assert.match(fnBody(melon, 'bool saveRewind('), /buffer\[length\+\+\] = static_cast<uint8_t>\(nds_->ARM9ClockShift\);/);
  assert.match(fnBody(melon, 'bool loadRewind('), /restore\(data, size - 1, true, data\[size - 1\]\)/);
});

test('the melonDS 3D thread runs at the emulation thread priority and joins its hint session', () => {
  assert.match(platform, /constexpr int WORKER_NICE = -4;/);
  assert.match(platform, /setpriority\(PRIO_PROCESS, static_cast<id_t>\(tid\), WORKER_NICE\);/);
  assert.match(read('app/src/main/cpp/native-lib.cpp'), /Java_com_retra_emulator_DsNative_dsWorkerThreadIds/);
  assert.match(read('app/src/main/java/com/retra/emulator/DsController.kt'), /external fun dsWorkerThreadIds\(\): IntArray/);
  const hints = read('app/src/main/java/com/retra/emulator/EmulationPerformanceHints.kt');
  assert.match(hints, /fun start\(initialTargetNs: Long, workerTids: IntArray = IntArray\(0\)\)/);
  assert.match(hints, /manager\.createHintSession\(self, safeTarget\)/);
  assert.match(read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt'), /DsNative\.dsWorkerThreadIds\(\)/);
});
