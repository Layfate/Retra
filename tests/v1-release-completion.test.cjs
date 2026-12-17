const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

test('Retra exposes version 1.5.2 consistently with an upgrade-safe versionCode', () => {
  const gradle = read('app/build.gradle.kts');
  const html = read('app/src/main/assets/retra/index.html');
  assert.match(gradle, /versionCode = 469/);
  assert.match(gradle, /versionName = "1.5.2"/);
  assert.match(html, /Retra v1.5.2/);
});

test('Privacy Policy is a real offline in-app page instead of a toast-only action', () => {
  const html = read('app/src/main/assets/retra/index.html');
  assert.match(html, /data-open-page="privacyPolicyPage"/);
  assert.match(html, /id="privacyPolicyPage"/);
  assert.match(html, /Local game data\./);
  assert.match(html, /Google Drive\./);
  assert.match(html, /No advertising or analytics SDK\./);
});





test('native build is pinned for 16 KB page-size compatibility', () => {
  const gradle = read('app/build.gradle.kts');
  const cmake = read('app/src/main/cpp/CMakeLists.txt');
  assert.match(gradle, /ndkVersion = "28\.0\.13004108"/);
  assert.match(cmake, /max-page-size=16384/);
});
