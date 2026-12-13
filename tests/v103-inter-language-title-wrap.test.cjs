const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');
const html = read('app/src/main/assets/retra/index.html');




const i18n = read('app/src/main/assets/retra/i18n.js');
const nativeLanguage = read('app/src/main/java/com/retra/emulator/UiLanguage.kt');
const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');







test('Vietnamese and Indonesian translations are persisted and cover core Retra UI', () => {
  assert.match(i18n, /const STORAGE_KEY = 'retraUiLanguage'/);
  assert.match(i18n, /nativeSet\('language', currentLanguage\)/);
  assert.match(i18n, /'Library':'Thư viện'/);
  assert.match(i18n, /'Settings':'Cài đặt'/);
  assert.match(i18n, /'Language':'Ngôn ngữ'/);
  assert.match(i18n, /'Library':'Pustaka'/);
  assert.match(i18n, /'Settings':'Pengaturan'/);
  assert.match(i18n, /'Language':'Bahasa'/);
  assert.match(i18n, /MutationObserver/);
  assert.match(i18n, /userContentSelector/);
});

test('native gameplay menu follows the selected Web UI language preference', () => {
  assert.match(nativeLanguage, /prefs\.getString\("ui_language", "en"\)/);
  assert.match(nativeLanguage, /"Rewind" to "Tua ngược"/);
  assert.match(nativeLanguage, /"Edit layout" to "Chỉnh bố cục"/);
  assert.match(nativeLanguage, /"Import save" to "Impor simpanan"/);
  assert.match(gameplay, /text = uiText\(title\)/);
  assert.match(gameplay, /text = uiText\(subtitle\)/);
});
