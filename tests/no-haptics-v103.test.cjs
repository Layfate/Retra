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

test('on-screen controls never play a click sound; only the game is heard', () => {
  const feedback = read('app/src/main/java/com/retra/emulator/ControllerFeedbackManager.kt');
  const activity = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
  const touch = read('app/src/main/java/com/retra/emulator/GameplayTouchController.kt');
  const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
  assert.ok(!fs.existsSync(path.join(root, 'app/src/main/res/raw/controller_click.wav')));
  assert.doesNotMatch(feedback, /SoundPool|controller_click|FX_KEY_CLICK|playSoundEffect|fun click\(/);
  // A/B/X/Y, shoulders, menu and extra buttons give no feedback at all.
  assert.doesNotMatch(touch + layout, /controllerFeedback\.perform\(/);
  // Created when controls are bound so the first D-pad tick is ready; released with the activity.
  assert.match(touch, /controllerFeedback\.prepare\(\)/);
  assert.match(activity, /if \(controllerFeedbackDelegate\.isInitialized\(\)\) controllerFeedback\.release\(\)/);
});

test('D-pad vibration stays configurable and the button-sound switch is gone', () => {
  const html = read('app/src/main/assets/retra/index.html');
  const settings = read('app/src/main/java/com/retra/emulator/SettingsController.kt');
  const js = read('app/src/main/assets/retra/settings-ui.js');
  assert.doesNotMatch(html + js + settings, /controllerSound/);
  assert.match(html, /id="controllerHapticsToggle"/);
  assert.match(settings, /controllerHaptics/);
  assert.match(html, /<h2>Sound &amp; haptics<\/h2>/);
});

test('only the D-pad vibrates, with an adjustable strength', () => {
  const feedback = read('app/src/main/java/com/retra/emulator/ControllerFeedbackManager.kt');
  const settings = read('app/src/main/java/com/retra/emulator/SettingsController.kt');
  const html = read('app/src/main/assets/retra/index.html');
  const js = read('app/src/main/assets/retra/settings-ui.js');
  const prefs = read('app/src/main/java/com/retra/emulator/RetraPreferences.kt');
  // Buttons neither click nor vibrate; the D-pad ticks.
  assert.doesNotMatch(feedback, /fun perform\(/);
  assert.match(feedback, /fun performDpad\(/);
  // Strength slider: saved, portable, previewed with a sample tick while dragging.
  assert.match(html, /id="controllerHapticStrengthRange"[^>]*max="100" min="10"/);
  assert.match(js, /createNativeRangeDispatcher\('controllerHapticStrength', 48\)/);
  assert.match(js, /controllerHapticStrengthRow\?\.classList\.toggle\('disabled-row', !enabled\)/);
  assert.match(settings, /put\(\s*"controllerHapticStrength"/);
  assert.match(settings, /"controllerHapticStrength" -> prefs\.edit\(\)\.putInt\(CONTROLLER_HAPTIC_STRENGTH_PREF, value\)/);
  assert.match(settings, /controllerFeedback\.previewHaptic\(binding\.webView, value\)/);
  assert.match(prefs, /"controller_haptic_strength_v1"/);
});
