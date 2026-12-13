const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

const read = (path) => fs.readFileSync(path, 'utf8');
const html = read('app/src/main/assets/retra/index.html');

const activity = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
const backup = read('app/src/main/java/com/retra/emulator/BackupRepository.kt');
const prefs = read('app/src/main/java/com/retra/emulator/RetraPreferences.kt');

test('backup filename uses Retra_yyyyMMdd_HHmm.retra and Android save picker', () => {
  assert.match(backup, /"'Retra_'yyyyMMdd_HHmm'\.retra'"/);
  assert.match(activity, /ActivityResultContracts\.CreateDocument\("application\/octet-stream"\)/);
  assert.match(activity, /backupCreatePicker\.launch\(backupRepository\.suggestedFileName\(\)\)/);
});

test('portable backup excludes ROMs and BIOS and protects restore paths', () => {
  assert.match(backup, /ROM and BIOS files are not included/);
  assert.match(backup, /ALLOWED_TOP_LEVEL = setOf\([\s\S]*"Saves"[\s\S]*"Metadata"/);
  assert.doesNotMatch(backup, /persistentCategoryDir\("ROM/);
  assert.match(backup, /normalized\.split\('\/'\)\.any \{ it == "\.\." \}/);
  assert.match(backup, /MAX_UNCOMPRESSED_BYTES/);
});

test('restore applies portable settings and recreates library metadata placeholders', () => {
  assert.match(prefs, /fun restorePortableSettings\(values: Map<String, Any>\)/);
  assert.match(prefs, /isPortableSettingKey\(key\)/);
  assert.match(backup, /RomIdentityStore\.Record\(/);
  assert.match(backup, /fileAvailable = hasLocalFile/);
  assert.match(backup, /content_hash_\$romId/);
});

