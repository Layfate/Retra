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
const native = read('app/src/main/cpp/native-lib.cpp');

test('controller touch path suppresses duplicate Android-side key transitions', () => {
  assert.match(inputState, /var activeGameplayKeyMask: Int = 0/);
  assert.match(multiplayer, /if \(wasPressed == pressed\) return/);
  assert.match(multiplayer, /gameplayInputState\.activeGameplayKeyMask = if \(pressed\)/);
  assert.match(gameplay, /val heldMask = gameplayInputState\.activeGameplayKeyMask/);
  assert.match(gameplay, /if \(heldMask and \(1 shl key\) == 0\) continue/);
});

test('sub-frame native taps are latched so mGBA sees at least one emulated-frame press', () => {
  assert.match(native, /static std::atomic<uint32_t> keyPressLatch\{0\}/);
  assert.match(native, /pressLatch->fetch_or\(bit, std::memory_order_relaxed\)/);
  assert.match(native, /const uint32_t tappedKeys = keyPressLatch\.exchange\(0, std::memory_order_relaxed\)/);
  assert.match(native, /core->setKeys\(core, heldKeys \| tappedKeys\)/);
  assert.match(native, /player->keyPressLatch\.fetch_or\(risingEdges, std::memory_order_relaxed\)/);
  assert.match(native, /player->core->setKeys\(player->core, heldKeys \| tappedKeys\)/);
});

