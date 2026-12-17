const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8');
const repo = read('app/src/main/java/com/retra/emulator/ShaderRepository.kt');
const controller = read('app/src/main/java/com/retra/emulator/ShaderController.kt');
const settings = read('app/src/main/assets/retra/settings.js');

test('HD is the default shader for Game Boy and GBA', () => {
  assert.match(repo, /const val HD_ID = "hd"/);
  assert.match(repo, /const val DEFAULT_ID = HD_ID/);
  assert.match(repo, /prefs\.getString\(SELECTED_PREF, DEFAULT_ID\)/);
  assert.match(repo, /id = HD_ID,\s*label = "HD"/);
  assert.match(settings, /glslShader: 'hd'/);
});

test('the HD shader is a GLES2 sharp-bilinear pass with high-precision coordinates', () => {
  const source = repo.match(/private const val HD_SHADER = """([\s\S]*?)"""/)[1];
  assert.match(source, /#ifdef GL_FRAGMENT_PRECISION_HIGH/);
  // One precision line only, so the colour-matrix wrapper inserts its uniforms outside #ifdef.
  assert.equal((source.match(/^\s*precision\s+\w+\s+\w+\s*;\s*$/gm) || []).length, 1);
  assert.match(source, /uniform vec2 uTextureSize;/);
  assert.match(source, /HP vec2 cell = floor\(p\);/);
  assert.match(source, /clamp\(\(f - 0\.5\) \* scale \+ 0\.5, 0\.0, 1\.0\)/);
  assert.doesNotMatch(source, /\$/);
});

test('DS games skip the HD shader without changing the saved choice', () => {
  assert.match(controller, /val hdOnDs = selected == ShaderRepository\.HD_ID && isDsGame\(\)/);
  assert.match(controller, /if \(source == null && selected != "none"\) repository\.select\("none"\)/);
});
