const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { readWebJs, readWebCss } = require('./helpers/assets.cjs');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

const repo = read('app/src/main/java/com/retra/emulator/ArtworkRepository.kt');
const activity = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
const romAssets = read('app/src/main/java/com/retra/emulator/RomAssetRepository.kt');
const script = readWebJs(root);
const css = readWebCss(root);
const html = read('app/src/main/assets/retra/index.html');
const gradle = read('app/build.gradle.kts');

test('automatic artwork uses one low-priority native worker and pauses for gameplay', () => {
  assert.match(repo, /newSingleThreadExecutor/);
  assert.match(repo, /Thread\.MIN_PRIORITY/);
  assert.match(repo, /isGameplayActive\(\)/);
  assert.match(repo, /deferred \+= id/);
  assert.match(activity, /artworkRepository\.resumeDeferred\(\)/);
});

test('artwork downloads are bounded, optimized and cached per romId', () => {
  assert.match(repo, /MAX_DOWNLOAD_BYTES = 6L \* 1024L \* 1024L/);
  assert.match(repo, /COVER_MAX_WIDTH = 640/);
  assert.match(repo, /BACKGROUND_WIDTH = 960/);
  assert.match(repo, /Bitmap\.CompressFormat\.WEBP/);
  assert.match(repo, /persistent_data\/Metadata/);
  assert.match(repo, /artwork\.json/);
  assert.match(repo, /RETRY_INTERVAL_MS = 7L \* 24L/);
});





test('current Retra v1.5.0 release metadata is applied', () => {
  assert.match(gradle, /versionCode = 467/);
  assert.match(gradle, /versionName = "1.5.0"/);
});
