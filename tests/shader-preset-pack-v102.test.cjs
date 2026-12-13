const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

const repo = read('app/src/main/java/com/retra/emulator/ShaderRepository.kt');
const view = read('app/src/main/java/com/retra/emulator/ShaderGameView.kt');
const html = read('app/src/main/assets/retra/index.html');

test('shader renderer caches GL locations and avoids redundant filter state churn', () => {
  assert.match(view, /private fun cacheProgramLocations\(\)/);
  assert.match(view, /positionLocation = GLES20\.glGetAttribLocation/);
  assert.match(view, /textureLocation = GLES20\.glGetUniformLocation/);
  assert.match(view, /if \(filter != appliedTextureFilter\)/);
  assert.match(view, /appliedTextureFilter = filter/);
  assert.match(view, /PRECISION_LINE/);
  assert.match(view, /precision mediump float;/);
  assert.doesNotMatch(view, /GLES20\.glUniform1i\(GLES20\.glGetUniformLocation\(program, "uTexture"\), 0\)/);
});

