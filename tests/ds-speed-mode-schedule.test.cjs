const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const policy = read('app/src/main/java/com/retra/emulator/EmulationSpeedPolicy.kt');
const schedule = read('app/src/main/java/com/retra/emulator/DsFrameSchedule.kt');
const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
const audio = read('app/src/main/java/com/retra/emulator/AudioController.kt');
const settings = read('app/src/main/assets/retra/settings.js');

test('Speed Mode offers 0.25x to 16x, including 1.5x and 3x', () => {
  assert.match(policy, /choices = doubleArrayOf\(0\.25, 0\.5, 1\.0, 1\.5, 2\.0, 3\.0, 4\.0, 8\.0, 16\.0\)/);
  assert.match(settings, /const SPEEDS = \['0\.25x', '0\.5x', '1x', '1\.5x', '2x', '3x', '4x', '8x', '16x'\];/);
  assert.match(settings, /parseFloat\(v\) < 1 \? 'Slow motion'/);
  // 0.25x is labelled 0.25x, not rounded to 0.3x.
  assert.match(policy, /else -> String\.format\(Locale\.US, "%\.2f", normalized\)/);
});

// The same integer schedule as DsFrameSchedule, to check its patterns.
function ratio(speed) {
  const steps = Math.max(1, Math.round(speed * 20));
  const gcd = (a, b) => (b ? gcd(b, a % b) : a);
  const g = gcd(steps, 20);
  return [steps / g, 20 / g];
}
function slots(speed, count) {
  const [m, d] = ratio(speed);
  let phase = Math.max(0, d - m);
  const out = [];
  for (let i = 0; i < count; i++) {
    phase += m;
    const f = Math.floor(phase / d);
    phase -= f * d;
    out.push(Math.min(f, 16));
  }
  return out;
}

test('every speed is an exact multiplier/divisor schedule of display slots', () => {
  assert.match(schedule, /val ratio = EmulationSpeedPolicy\.ratio\(speed\)/);
  assert.match(schedule, /phase = \(divisor - multiplier\)\.coerceAtLeast\(0\)/);
  assert.match(schedule, /phase \+= multiplier\n\s*val frames = phase \/ divisor\n\s*phase -= frames \* divisor/);
  assert.deepEqual(slots(0.25, 8), [1, 0, 0, 0, 1, 0, 0, 0]);
  assert.deepEqual(slots(0.5, 4), [1, 0, 1, 0]);
  assert.deepEqual(slots(1.5, 4), [1, 2, 1, 2]);
  assert.deepEqual(slots(3, 3), [3, 3, 3]);
  for (const speed of [0.25, 0.5, 1, 1.5, 2, 3, 4, 8, 16, 2.35, 4.6]) {
    const n = 6000;
    const total = slots(speed, n).reduce((a, b) => a + b, 0);
    // Never drifts: off by less than one frame after 100 s of slots.
    assert.ok(Math.abs(total - speed * n) < 1, `${speed}x ran ${total} frames in ${n} slots`);
  }
});

test('DS follows the display at every speed while the slots fit, and resyncs on a speed change', () => {
  assert.match(session, /dsSchedule != null && vsyncLocked -> dsSchedule\.nextFrames\(\)/);
  assert.match(session, /val idleSlot = framesThisSlice == 0/);
  assert.match(session, /if \(turbo && successful && vsyncLocked\) dsSlotFit\.onSlot\(totalWorkNs, 1e9 \/ vsyncPacer!!\.lockedHz\)/);
  assert.match(schedule, /const val BUDGET = 0\.75\n\s*const val WINDOW = 120\n\s*const val MAX_OVER = 12/);
  assert.match(session, /dsSpeedMeter\?\.reset\(\)\n\s*dsSchedule\?\.reset\(pacedSpeed\)\n\s*dsSlotFit\.reset\(\)/);
  // A DS Speed Mode replan restarts the schedule at the new speed.
  assert.match(session, /pacedSpeed = dsSpeed\.effectiveSpeed\n[^\n]*turboSlicePlanner\.reset[^\n]*\n\s*dsSchedule\?\.reset\(pacedSpeed\)/);
  assert.match(session, /desiredTargetNs = if \(vsyncLocked && dsSchedule != null\) frameTimeNs else sliceCadenceNs/);
});

test('the speed shown is measured, and audio follows the exact speed', () => {
  assert.match(schedule, /speed = windowFrames\.toDouble\(\) \* frameTimeNs \/ elapsed/);
  assert.match(session, /it\.onFrames\(framesThisSlice\)\n\s*dsState\.reachedSpeed = it\.speed/);
  assert.match(audio, /else -> EmulationSpeedPolicy\.sanitize\(value\)/);
  assert.match(audio, /newFactor = \(1\.0 \/ speed\)\.roundToInt\(\)\.coerceIn\(2, 4\)/);
  assert.match(audio, /newFactor = \(speed \* 4\)\.roundToInt\(\)\.coerceIn\(6, 64\)/);
});
