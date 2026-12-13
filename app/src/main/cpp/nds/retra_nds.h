// Retra's Nintendo DS session. native-lib.cpp routes its JNI entry points here
// while a DS game is loaded, so the Kotlin frame loop, audio pump, save
// states, rewind and cheats drive DS games the way they drive mGBA.
//
// The session runs one of two cores (nds_backend.h): melonDS, or DSperate for
// weaker and 32-bit devices. HD frames are composed on the GPU straight into
// the game view's SurfaceTexture (nds_gl.h); audio goes through a short queue
// the audio thread reads without the core lock.
//
// Unless marked otherwise, call with native-lib's coreMutex held.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

struct ANativeWindow;

namespace retra_nds {

// Screen layouts (DraStic-style). Both DS screens are composed into one frame
// for the chosen layout; touch input is mapped back from frame coordinates.
enum Layout : int {
    LAYOUT_STACKED = 0,      // top above bottom
    LAYOUT_SIDE_BY_SIDE = 1, // top left of bottom
    LAYOUT_SINGLE = 2,       // only the focused screen
    LAYOUT_HYBRID = 3,       // focused screen large, other small beside it
};

// Retra key bits 0-9 match the GBA (A B Select Start Right Left Up Down R L).
constexpr int KEY_X = 10;
constexpr int KEY_Y = 11;
constexpr uint32_t KEY_MASK_ALL = 0xFFFu;

enum FrameResult : int {
    FRAME_NONE = 0,     // nothing to show (a hidden frame)
    FRAME_PIXELS = 1,   // the frame was written to the caller's pixels
    FRAME_SURFACE = 2,  // the frame went straight to the game view's surface
};

// True when this build contains a DS core (melonDS: arm64-v8a / x86_64;
// DSperate: also armeabi-v7a).
bool available();
// Which cores this build has: bit 0 melonDS, bit 1 DSperate.
int builtCores();
bool isDsRomPath(const char* path);
// True while a DS game is loaded. Lock-free.
bool active();
// The core running now (0 melonDS, 1 DSperate), -1 with no game.
int runningCore();

void setLocalDirectory(const std::string& path);

bool load(const char* romPath, const char* savePath, unsigned audioRate);
void shutdown();
bool reset();

// A fast-forward slice (or any run of frames on one thread) takes the GL
// context once instead of once per frame.
void beginSlice();
void endSlice();
// Runs one emulated frame with the given held keys. [draw]: this frame is
// shown; [drawNext]: the next one will be. A frame that is not shown is still
// emulated in full but not drawn. When shown, the frame goes to the surface,
// or into [pixels] (frameWidth() x frameHeight() ARGB_8888) without one.
FrameResult runFrame(uint32_t keys, bool draw, bool drawNext, int32_t* pixels);

struct TimingStage {
    int64_t totalNs = 0;
    int64_t worstNs = 0;
    int64_t samples = 0;
};

struct FrameTiming {
    TimingStage core;
    TimingStage video;
    TimingStage rewind;
};

// Opt-in timing, owned by the calling emulation thread.
void startFrameTiming();
FrameTiming drainFrameTiming();
// Start of the last rewind capture, CLOCK_MONOTONIC ns (System.nanoTime), 0 = none. Lock-free.
int64_t lastRewindCaptureNs();
// Whether the last shown frame went to the surface. Lock-free.
bool lastFrameOnSurface();
// The current frame as ARGB_8888 (snapshots: state thumbnails, shader switch).
bool captureFrame(int32_t* pixels);

unsigned frameWidth();
unsigned frameHeight();

// Touch at composed-frame coordinates. Returns true when it hit the touch
// screen. Lock-free: may be called WITHOUT coreMutex; the touch is applied at
// the start of the next frame.
bool touch(float frameX, float frameY, bool down);
void releaseTouch();

// Audio thread, WITHOUT coreMutex: up to maxFrames of interleaved stereo at
// [speed] (game audio consumed per second of playback) and [outputRate].
size_t readAudio(int16_t* output, size_t maxFrames, double speed, unsigned outputRate);
// Drops queued audio (any thread).
void discardAudio();

bool saveState(const char* path);
bool loadState(const char* path);

int rewindAvailableSeconds();
bool rewindBySeconds(int seconds);
void clearRewind();

void clearCheats();
bool addCheat(const std::string& name, const std::string& code, bool enabled);

// 1 = native (software 3D), 2-4 = HD on the GPU.
int renderScale();

// Runtime options ("retra.ds.*"). Returns true when the frame size changed.
bool setOption(const std::string& key, const std::string& value);

// The game view's SurfaceTexture window (or null), and whether the view is
// on screen. Any thread, no lock.
void setSurface(ANativeWindow* window);
void setSurfaceEnabled(bool enabled);

} // namespace retra_nds
