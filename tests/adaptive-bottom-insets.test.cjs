const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const read = p => fs.readFileSync(p, 'utf8');
const html = read('app/src/main/assets/retra/index.html');

const categories = read('app/src/main/assets/retra/categories-ui.js');
const manager = read('app/src/main/java/com/retra/emulator/WebUiInsetsManager.kt');

test('native bridge excludes IME and updates on real system bars and display cutouts', () => {
  assert.match(manager, /Type\.systemBars\(\) or WindowInsetsCompat\.Type\.displayCutout\(\)/);
  assert.doesNotMatch(manager, /Type\.ime\(\)/);
  assert.match(manager, /ViewCompat\.requestApplyInsets\(rootView\)/);
});

test('Android host is explicitly resizable and uses IME resize behavior', () => {
  const manifest = read('app/src/main/AndroidManifest.xml');
  assert.match(manifest, /android:resizeableActivity="true"/);
  assert.match(manifest, /android:windowSoftInputMode="adjustResize"/);
  assert.match(manifest, /smallestScreenSize/);
  assert.match(manifest, /screenLayout/);
});

