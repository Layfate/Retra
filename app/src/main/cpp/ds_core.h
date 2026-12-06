// Retra's Nintendo DS backend (melonDS). native-lib.cpp routes its JNI entry
// points here while a DS game is loaded, so the Kotlin frame loop, audio pump,
// save-state and cheat code drive DS games the same way they drive mGBA.
//
// Every function except the Platform callbacks must be called with
// native-lib's coreMutex held.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace retra_ds {

// Screen layouts (DraStic-style). The native side composes both DS screens
// into one frame for the chosen layout, so shaders and presentation work
// unchanged; touch input is mapped back from frame coordinates.
enum Layout : int {
    LAYOUT_STACKED = 0,      // top above bottom
    LAYOUT_SIDE_BY_SIDE = 1, // top left of bottom
    LAYOUT_SINGLE = 2,       // only the focused screen
    LAYOUT_HYBRID = 3,       // focused screen large, other small beside it
};

// Retra key bits 0-9 match the GBA (A B Select Start Right Left Up Down R L).
// DS adds X and Y.
constexpr int KEY_X = 10;
constexpr int KEY_Y = 11;
constexpr uint32_t KEY_MASK_ALL = 0xFFFu;

// True when this build contains melonDS (arm64-v8a / x86_64).
bool available();
// True when the path has a DS ROM extension (.nds, .dsi, .srl).
bool isDsRomPath(const char* path);
// True while a DS game is loaded; native-lib then routes calls here.
bool active();

void setLocalDirectory(const std::string& path);
const std::string& localDirectory();

bool load(const char* romPath, const char* savePath, unsigned audioRate);
void shutdown();
bool reset();

// Runs one emulated frame with the given held keys (Retra bit layout).
// `present` false skips building the video frame (hidden fast-forward frames):
// only the last frame of a slice is composed and read back.
void runFrame(uint32_t keys, bool present);
// Runs `frames` emulated frames and presents the last one.
void runFrames(int frames, uint32_t keys);
// Bracket a fast-forward slice (any number of runFrame calls on this thread).
// HD 3x/4x draws 3D at 2x while fast-forwarding (the frame keeps its size), and
// the slice makes the GL context current once instead of once per frame.
void beginFastForwardSlice();
void endFastForwardSlice();
// Before a 1x frame: back to the chosen HD scale after fast-forward.
void leaveFastForward();
unsigned frameWidth();
unsigned frameHeight();
// Writes the composed frame as Android ARGB_8888.
void copyFrame(int32_t* destination);

// Touch at composed-frame coordinates. Returns true when it hit the touch screen.
// Lock-free: may be called from the UI thread WITHOUT coreMutex. The touch is
// handed to the emulation thread and applied at the start of the next frame,
// so a finger on the screen never waits for a frame (or a GPU readback).
bool touch(float frameX, float frameY, bool down);
// Lock-free like touch().
void releaseTouch();

size_t readAudio(int16_t* output, size_t maxFrames, double speed, unsigned outputRate);
void discardAudio();

bool saveState(const char* path);
bool loadState(const char* path);

// Rewind: a RAM ring of states captured once a second while the game runs.
int rewindAvailableSeconds();
bool rewindBySeconds(int seconds);
void clearRewind();

void clearCheats();
bool addCheat(const std::string& name, const std::string& code, bool enabled);

// Scale the running game renders at: 1 = native (software renderer),
// 2-4 = HD on melonDS's OpenGL renderer. retra.ds.resolution requests one; a
// device without OpenGL ES 3 (or a frame too large to stream) gets less.
int renderScale();

// Runtime options ("retra.ds.*"). Returns true when the frame size changed.
bool setOption(const std::string& key, const std::string& value);

// Platform callbacks (called on the emulation thread from inside melonDS).
void onNdsSaveWritten(const uint8_t* data, uint32_t length, uint32_t offset, uint32_t count);
void onCoreStopped();
int readMicInput(int16_t* data, int maxLength);

} // namespace retra_ds
