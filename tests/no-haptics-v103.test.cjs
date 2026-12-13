const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8');

test('controller haptics are a felt pulse from the vibrator, not a mutable UI tick', () => {
  const manifest = read('app/src/main/AndroidManifest.xml');
  const feedback = read('app/src/main/java/com/retra/emulator/ControllerFeedbackManager.kt');
  // The view haptic constants were the faintest effects Android has and many phones skipped
  // them, so presses were not felt. One short light pulse plays on the vibrator instead.
  assert.match(manifest, /android\.permission\.VIBRATE/);
  // Its strength is the player's: amplitude (and, on motors without amplitude control, length).
  assert.match(feedback, /VibrationEffect\.createOneShot\(tickDurationMs\(strength, amplitudeControl\), amplitude\)/);
  assert.match(feedback, /HAPTIC_STRENGTH_DEFAULT = 30/);
  // Game/media usage, so the system touch-feedback setting and a silent ringer do not mute it.
  assert.match(feedback, /VibrationAttributes\.USAGE_MEDIA/);
  assert.match(feedback, /AudioAttributes\.USAGE_GAME/);
  // The view haptic remains only as the fallback when no vibrator service exists.
  assert.match(feedback, /HapticFeedbackConstants\.(?:CLOCK_TICK|SEGMENT_FREQUENT_TICK)/);
  assert.doesNotMatch(feedback, /createWaveform/, 'never a long or repeating vibration');
});






