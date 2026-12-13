const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = rel => fs.readFileSync(path.join(root, rel), 'utf8');



const activity = read('app/src/main/java/com/retra/emulator/MainActivity.kt');
const inputState = read('app/src/main/java/com/retra/emulator/GameplayInputState.kt');
const gameplay = read('app/src/main/java/com/retra/emulator/GameplayController.kt');
const multiplayer = read('app/src/main/java/com/retra/emulator/MultiplayerController.kt');

test('independent controller sources cannot release a key still held by another source', () => {
  assert.match(inputState, /val keyHoldCounts: IntArray = IntArray\(12\)/);
  assert.match(inputState, /var generation: Long = 0L/);
  assert.match(multiplayer, /internal fun MainActivity\.setGameplayKeyHeld\(key: Int, pressed: Boolean\)/);
  assert.match(multiplayer, /val previousCount = gameplayInputState\.keyHoldCounts\[key\]/);
  assert.match(multiplayer, /if \(previousCount == 0 \|\| nextCount == 0\)[\s\S]*setGameplayKey\(key, nextCount > 0\)/);
  assert.match(gameplay, /gameplayInputState\.generation\+\+/);
  assert.match(gameplay, /gameplayInputState\.keyHoldCounts\.fill\(0\)/);
});








