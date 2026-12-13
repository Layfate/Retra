const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');

const manager = read('app/src/main/java/com/retra/emulator/ControllerFeedbackManager.kt');

const layout = read('app/src/main/java/com/retra/emulator/GameplayLayoutController.kt');
const settings = read('app/src/main/java/com/retra/emulator/SettingsController.kt');
const prefs = read('app/src/main/java/com/retra/emulator/RetraPreferences.kt');
const html = read('app/src/main/assets/retra/index.html');

const models = read('app/src/main/java/com/retra/emulator/RetraModels.kt');

 



test('shared ROM/import models no longer depend on nested MainActivity types', () => {
  for (const name of ['NativeLibraryItem', 'PendingPatchLaunch', 'PendingLocate']) {
    assert.match(models, new RegExp(`data class ${name}`));
  }
  const romUi = read('app/src/main/java/com/retra/emulator/RomUiController.kt');
  assert.doesNotMatch(romUi, /MainActivity\.(NativeLibraryItem|PendingPatchLaunch|PendingLocate)/);
});


