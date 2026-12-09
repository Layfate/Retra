const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8').replace(/\r\n/g, '\n');
const vsync = read('app/src/main/java/com/retra/emulator/VsyncFramePacer.kt');
const session = read('app/src/main/java/com/retra/emulator/EmulationSessionManager.kt');
const presenter = read('app/src/main/java/com/retra/emulator/GameplayFramePresenter.kt');
const audio = read('app/src/main/java/com/retra/emulator/AudioController.kt');

test('DS at 1x is locked to display VSync only on matching panels', () => {
  assert.match(vsync, /const val MAX_MISMATCH = 0\.004/);
  assert.match(vsync, /val n = \(sourceFrameNs \/ period\)\.roundToInt\(\)\.coerceAtLeast\(1\)/);
  // VSync comes from its own HandlerThread Choreographer, not the busy UI thread.
  assert.match(vsync, /HandlerThread\("Retra-Vsync", Process\.THREAD_PRIORITY_DISPLAY\)/);
  assert.match(session, /val vsyncClock = if \(currentPlatform == PLATFORM_DS\) VsyncClock\(\)\.also \{ it\.start\(\) \} else null/);
  assert.match(session, /val lockNow = vsyncPacer != null && EmulationSpeedPolicy\.isNormal\(speed\) && vsyncPacer\.refreshLock\(\)/);
  assert.match(session, /vsyncClock\?\.stop\(\)/);
  // A speed change (into Speed Mode) drops the lock before the turbo path runs.
  assert.match(session, /vsyncPacer\?\.reset\(\)\n\s*\/\/ Speed Mode is never display-locked[^\n]*\n\s*vsyncLocked = false\n\s*dsState\.perf\.lockedHz = 0\.0/);
  // Falls back to the DS clock when unlocked or stalled.
  assert.match(session, /\} else \{\n\s*frameNotBeforeNs = 0L\n\s*behindSchedule = framePacer\.waitForNext\(/);
});

test('each display-locked frame is shown on its own VSync and its audio rate matches', () => {
  assert.match(session, /gameplayFramePresenter\.requestPresent\(framePublishResult\.generation, frameNotBeforeNs\)/);
  assert.match(presenter, /if \(generation != presentedGeneration && frameTimeNanos >= pendingNotBeforeNs\.get\(\)\)/);
  assert.match(presenter, /fun requestPresent\(generation: Long\) = requestPresent\(generation, 0L\)/);
  assert.match(session, /clockRatio = if \(vsyncLocked\) vsyncPacer\?\.clockRatio \?: 1\.0 else 1\.0/);
  assert.match(audio, /\} \* rateFactor \* clockRatio/);
});

test('display-locked DS frames reach the GL thread directly and touches are unbuffered', () => {
  const touch = read('app/src/main/java/com/retra/emulator/GameplayTouchController.kt');
  const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
  const ds = read('app/src/main/java/com/retra/emulator/DsController.kt');
  assert.match(session, /val presentedDirect = frameNotBeforeNs != 0L && vsyncPacer != null &&\n\s*vsyncPacer\.awaitPresentSlot\(\) && shaderController\.requestPresentLatest\(\)/);
  assert.match(session, /if \(!presentedDirect && hasGameplayFramePresenter\(\)\)/);
  assert.match(vsync, /frameStartVsync \+ interval - 1/);
  assert.match(touch, /if \(event\.actionMasked == MotionEvent\.ACTION_DOWN\) requestUnbufferedDispatch\(event\)/);
  assert.equal((touch.match(/\.requestLowLatencyTouch\(event\)/g) || []).length, 2);
  assert.equal((layout.match(/v\.requestLowLatencyTouch\(event\)/g) || []).length, 2);
  assert.match(ds, /if \(!isDsSession\(\)\) return@setOnTouchListener false\n\s*view\.requestLowLatencyTouch\(event\)/);
});
