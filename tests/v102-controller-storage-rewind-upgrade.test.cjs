const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');





test('gameplay menu exposes bounded Rewind, Edit layout, and strict per-ROM save import', () => {
  const gameplay = read('app/src/main/java/com/retra/emulator/GameplayEnhancementController.kt');
  const native = read('app/src/main/cpp/native-lib.cpp');
  const transfer = read('app/src/main/java/com/retra/emulator/SaveTransferRepository.kt');
  assert.match(gameplay, /"Rewind"/);
  assert.match(gameplay, /listOf\(5, 10, 15\)/);
  assert.match(gameplay, /"Edit layout"/);
  assert.match(gameplay, /"Import save"/);
  assert.match(native, /RETRA_REWIND_MAX_BYTES = 32u \* 1024u \* 1024u/);
  assert.match(native, /RETRA_REWIND_MAX_AGE_MS = 16'500/);
  assert.match(native, /lastRewindFrameWallClock/);
  assert.match(native, /Java_com_retra_emulator_MainActivity_rewindSeconds/);
  assert.match(transfer, /importExt !in setOf\("sav", "srm"\)/);
  assert.match(transfer, /This \.\$importExt does not match/);
  assert.match(transfer, /existing\.length\(\) != importedSize/);
});







test('Restore from Google Drive uses the real Drive API and never the document-tree picker', () => {
  const main = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
  const settings = read('app/src/main/java/com/retra/emulator/SettingsController.kt');
  assert.match(main, /fun restoreFromGoogleDrive\(\)[\s\S]*cloudSync\.restoreFromDrive\(showResult = true\)/);
  assert.doesNotMatch(main, /cloudFolderPicker/);
  assert.doesNotMatch(settings, /requestCloudRecoveryFolder|requestCloudSyncFolder/);
  assert.match(main, /StartIntentSenderForResult/);
});

test('explicit Google Drive restore is remote-first and backup upload is immutable', () => {
  const drive = read('app/src/main/java/com/retra/emulator/GoogleDriveApiRepository.kt');
  const cloud = read('app/src/main/java/com/retra/emulator/CloudSyncCoordinator.kt');
  const backup = read('app/src/main/java/com/retra/emulator/BackupRepository.kt');
  assert.match(drive, /findBackupFolder\(accessToken\) \?: return emptyList\(\)/);
  assert.match(drive, /BACKUP_FOLDER_NAME = "Retra Backups"/);
  assert.match(drive, /parents", JSONArray\(\)\.put\("root"\)/);
  // Resumable, chunked upload: large save-state backups survive flaky connections.
  assert.match(drive, /createdId = resumableUpload\(accessToken, metadata, source, onProgress\)/);
  assert.match(drive, /uploadType=resumable/);
  assert.doesNotMatch(drive, /X-HTTP-Method-Override|existingId/);
  assert.match(cloud, /val cloudBackups = driveApi\.listBackups\(token\)[\s\S]*hasMeaningfulUserData/);
  assert.match(backup, /fun validate\(file: File\): Result/);
  assert.match(cloud, /backupRepository\.validate\(target\)[\s\S]*backupRepository\.restore\(target\)/);
});


