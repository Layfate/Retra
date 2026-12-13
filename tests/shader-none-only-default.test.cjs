const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');

const repo = fs.readFileSync(path.join(root, 'app/src/main/java/com/retra/emulator/ShaderRepository.kt'), 'utf8');

test('unknown or stale shader selections migrate safely to Off', () => {
  assert.match(repo, /Unknown\/stale selections are intentionally reset/);
  assert.match(repo, /prefs\.edit\(\)\.putString\(SELECTED_PREF, "none"\)\.apply\(\)/);
});
