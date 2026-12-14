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

test('DS is locked to display VSync only on matching panels', () => {
  assert.match(vsync, /const val MAX_MISMATCH = 0\.004/);
  assert.match(vsync, /val n = \(sourceFrameNs \/ period\)\.roundToInt\(\)\.coerceAtLeast\(1\)/);
  // VSync comes from its own HandlerThread Choreographer, not the busy UI thread.
  assert.match(vsync, /HandlerThread\("Retra-Vsync", Process\.THREAD_PRIORITY_DISPLAY\)/);
  assert.match(session, /val vsyncClock = if \(currentPlatform == PLATFORM_DS\) VsyncClock\(\)\.also \{ it\.start\(\) \} else null/);
  // Every speed follows the display (DsFrameSchedule), except Speed Mode
  // once the phone cannot hold it or its slots stop fitting: then the governor.
  assert.match(session, /val lockNow = vsyncPacer != null && !\(turbo && \(dsSpeed\?\.phoneLimited == true \|\| !dsSlotFit\.fits\)\) && vsyncPacer\.refreshLock\(\)/);
  assert.match(session, /vsyncClock\?\.stop\(\)/);
  // A speed change resynchronizes at once: the lock and its schedule restart.
  assert.match(session, /dsSchedule\?\.reset\(pacedSpeed\)\n\s*dsSlotFit\.reset\(\)\n\s*framePacer\.reset\(\)\n\s*vsyncPacer\?\.reset\(\)\n(\s*\/\/[^\n]*\n)*\s*vsyncLocked = false/);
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


