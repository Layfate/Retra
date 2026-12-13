const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const read = p => fs.readFileSync(path.join(root, p), 'utf8');

test('Retra has no controller vibration or vibration controls', () => {
  const manifest = read('app/src/main/AndroidManifest.xml');
  assert.doesNotMatch(manifest, /android\.permission\.VIBRATE/);
  const source = 'app/src/main/java/com/retra/emulator';
  assert.ok(!fs.existsSync(path.join(root, source, 'ControllerFeedbackManager.kt')));
  for (const file of ['MainActivity.kt', 'SettingsController.kt', 'GameplayPadController.kt', 'TouchPadView.kt', 'CheatController.kt']) {
    assert.doesNotMatch(read(`${source}/${file}`), /controllerFeedback|padDpadChanged|performHapticFeedback/);
  }
  assert.doesNotMatch(read('app/src/main/assets/retra/settings.js'), /controllerHaptics|controllerHapticStrength/);
});






