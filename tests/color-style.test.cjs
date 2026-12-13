const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

const html = read('app/src/main/assets/retra/index.html');

const settings = read('app/src/main/java/com/retra/emulator/SettingsController.kt');
const prefs = read('app/src/main/java/com/retra/emulator/RetraPreferences.kt');
const shaderView = read('app/src/main/java/com/retra/emulator/ShaderGameView.kt');
const controller = read('app/src/main/java/com/retra/emulator/ColorStyleController.kt');

function sha256(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
}

test('Classic preview is preserved as a test fixture outside the app package', () => {
  const classic = path.join(root, 'tests/fixtures/color-style/classic.png');
  assert.equal(sha256(classic), '0d471fbaa3eb4c2b9bb970393ccb007e4cacef7a2edae362eca3bb244bde5bfb');
  assert.ok(!fs.existsSync(path.join(root, 'app/src/main/assets/retra/assets/color-style/classic.png')));
});

test('Color Style persists through DataStore and is applied only to gameplay renderers', () => {
  assert.match(prefs, /"game_color_style_v1"/);
  assert.match(settings, /put\("colorStyle", colorStyleController\.selectedId\(\)\)/);
  assert.match(settings, /"colorStyle" -> editor\.putString/);
  assert.match(settings, /colorStyleController\.apply\(\)/);
  assert.match(controller, /normalView\.colorFilter = ColorMatrixColorFilter/);
  assert.match(controller, /shaderView\.setColorTransform/);
  assert.doesNotMatch(controller, /webView|app-shell|theme/i);
});

test('Color Style remains compatible with optional GLSL shaders using a post-process matrix', () => {
  assert.match(shaderView, /uRetraColorMatrix/);
  assert.match(shaderView, /uRetraColorOffset/);
  assert.match(shaderView, /decorateFragmentShader/);
  assert.match(shaderView, /glUniformMatrix4fv/);
});
