// Retra's Nintendo DS backend on melonDS. See ds_core.h.

#include "ds_core.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cmath>
#include <chrono>
#include <deque>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <memory>
#include <new>
#include <optional>
#include <string>
#include <vector>

#ifdef RETRA_DS_ENABLED
#include <android/log.h>

#include "Args.h"
#include "GPU3D_OpenGL.h"
#include "GPU3D_Soft.h"
#include "NDS.h"
#include "NDSCart.h"
#include "SPI_Firmware.h"
#include "Savestate.h"
#include "frontend/mic_blow.h"
#include "ds_gl/ds_hd.h"
#endif

namespace retra_ds {

static std::string gLocalDirectory = "/data/local/tmp";

void setLocalDirectory(const std::string& path) {
    if (!path.empty()) gLocalDirectory = path;
}

const std::string& localDirectory() { return gLocalDirectory; }

bool isDsRomPath(const char* path) {
    if (!path) return false;
    const char* dot = std::strrchr(path, '.');
    if (!dot) return false;
    std::string ext(dot + 1);
    for (char& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return ext == "nds" || ext == "dsi" || ext == "srl";
}

#ifndef RETRA_DS_ENABLED

// 32-bit builds: melonDS has no JIT there, so DS is not offered.
bool available() { return false; }
bool active() { return false; }
bool load(const char*, const char*, unsigned) { return false; }
void shutdown() {}
bool reset() { return false; }
void runFrame(uint32_t, bool) {}
void runFrames(int, uint32_t) {}
void beginFastForwardSlice() {}
void endFastForwardSlice() {}
void leaveFastForward() {}
unsigned frameWidth() { return 256; }
unsigned frameHeight() { return 384; }
void copyFrame(int32_t*) {}
bool touch(float, float, bool) { return false; }
void releaseTouch() {}
size_t readAudio(int16_t*, size_t, double, unsigned) { return 0; }
void discardAudio() {}
bool saveState(const char*) { return false; }
bool loadState(const char*) { return false; }
int rewindAvailableSeconds() { return 0; }
bool rewindBySeconds(int) { return false; }
void clearRewind() {}
void clearCheats() {}
bool addCheat(const std::string&, const std::string&, bool) { return false; }
bool setOption(const std::string&, const std::string&) { return false; }
int renderScale() { return 1; }
void onNdsSaveWritten(const uint8_t*, uint32_t, uint32_t, uint32_t) {}
void onCoreStopped() {}
int readMicInput(int16_t*, int) { return 0; }

#else

using namespace melonDS;

namespace {

constexpr int SCREEN_W = 256;
constexpr int SCREEN_H = 192;
constexpr int SCREEN_PIXELS = SCREEN_W * SCREEN_H;
// Flush battery saves once the game has stopped writing for this many frames.
constexpr int SAVE_FLUSH_IDLE_FRAMES = 30;
// HD frames go through JNI, a Bitmap and a texture upload every frame; keep
// them at most the size of a 4x stacked frame (1024 x 1536).
constexpr long MAX_HD_FRAME_PIXELS = 1024L * 1536L;
constexpr int MAX_RENDER_SCALE = 4;
// HD scale for 3D while fast-forwarding. Every emulated frame draws its 3D
// (games read it back), so at 3x/4x Speed Mode pays for 9-16x the pixels of a
// DS frame on each of up to 16 frames per displayed one. 2x keeps it sharp and
// leaves the GPU and memory bandwidth for speed.
constexpr int FAST_FORWARD_GL_SCALE = 2;

struct Rect {
    int x = 0, y = 0, w = 0, h = 0;
    bool contains(float px, float py) const {
        return px >= x && py >= y && px < x + w && py < y + h;
    }
};

struct Composition {
    unsigned width = SCREEN_W;
    unsigned height = SCREEN_H * 2;
    Rect top;     // where the DS top screen is drawn (w == 0: hidden)
    Rect bottom;  // where the DS bottom (touch) screen is drawn
    int scale = 1; // HD render scale the frame was laid out for
};

struct Session {
    std::unique_ptr<NDS> nds;
    std::string savePath;
    std::vector<uint8_t> saveData;
    bool saveDirty = false;
    int framesSinceSaveWrite = 0;

    int layout = LAYOUT_STACKED;
    bool swapScreens = false;
    int gap = 0;  // DS pixels between screens (stacked / side by side)
    Composition composition;

    // HD: melonDS's OpenGL renderer at `scale` x the DS resolution. When
    // false the software renderer runs and scale is 1.
    bool gl = false;
    int scale = 1;
    // Scale melonDS draws 3D at: `scale`, or FAST_FORWARD_GL_SCALE while
    // fast-forwarding. The composed frame always stays at `scale`.
    int glScale = 1;
    bool fastForward = false;
    std::vector<uint32_t> hdFrame;  // last composed HD frame (ARGB)
    bool hdFrameValid = false;
    // HD readback starts direct (the frame shown is the one just emulated).
    // When frames keep running over budget it switches to pipelined for the
    // session: the GPU copies frame N while the CPU emulates N+1, and the
    // emulation thread never waits for the GPU. Fast-forward slices always
    // pipeline. framesSincePresent > 0 means the frame ends a turbo slice.
    bool pipelined = false;
    int framesSincePresent = 0;
    int presentedFrames = 0;
    int budgetWindow = 0;
    int slowFrames = 0;

    bool touching = false;  // emulation thread: the DS screen is held
    bool micBlowing = false;
    size_t micPosition = 0;
    bool lidClosed = false;
    bool stopped = false;

    // Audio: each frame's SPU output is moved here as soon as the frame ends.
    // melonDS's own output FIFO holds only ~2048 stereo samples (43 ms at
    // 48 kHz); a fast-forward slice of 3+ DS frames would overwrite the oldest
    // audio before Retra reads it, which was the crackle/choppy sound in Speed
    // Mode. Interleaved stereo; audioRead is the first unread short.
    std::vector<int16_t> audio;
    size_t audioRead = 0;
    // Fast-forward decimator position, in frames from audio[audioRead].
    double audioPosition = 0.0;
    // Rate the SPU mixes at; must equal the Android output clock.
    unsigned outputRate = 0;
};

std::unique_ptr<Session> gSession;

// Options survive between games so the user's layout applies to the next ROM.
int gLayout = LAYOUT_STACKED;
bool gSwap = false;
int gGap = 0;
bool gThreaded3D = true;
bool gJit = true;
bool gFastMemory = false;
int gInterpolation = 0;
int gRenderScale = 2;  // requested: 1 = software renderer, 2-4 = HD (OpenGL ES)

// ---- Touch: handed from the UI thread to the emulation thread lock-free ----
// The touch-screen rectangle in frame pixels (copied by applyComposition) and
// the latest touch: TOUCH_DOWN | x << 12 | y in DS pixels. gTouchPress latches
// the first contact so a tap shorter than one frame still reaches the game.
constexpr uint32_t TOUCH_DOWN = 0x80000000u;
std::atomic<bool> gTouchEnabled{false};
std::atomic<int> gTouchRectX{0}, gTouchRectY{0}, gTouchRectW{0}, gTouchRectH{0};
std::atomic<uint32_t> gTouchState{0};
std::atomic<uint32_t> gTouchPress{0};
std::atomic<bool> gTouchDragging{false};

// ---- Rewind: RAM ring of whole-machine states ----
// A DS state is several MiB (4 MiB main RAM, VRAM, 3D state), so states are
// captured once a second rather than twice like GB/GBA, into one reused
// scratch buffer and then exact-size recycled buffers (no 32 MiB allocation
// per capture).
constexpr int64_t REWIND_INTERVAL_MS = 1000;
constexpr int64_t REWIND_MAX_AGE_MS = 16'500;
constexpr int64_t REWIND_MAX_FRAME_GAP_MS = 100;
constexpr size_t REWIND_MAX_BYTES = 112u * 1024u * 1024u;
constexpr size_t REWIND_SCRATCH_START = 12u * 1024u * 1024u;
constexpr size_t REWIND_SCRATCH_MAX = 64u * 1024u * 1024u;
struct RewindSnapshot {
    int64_t timelineMs = 0;
    std::vector<uint8_t> state;
};
std::deque<RewindSnapshot> gRewind;
std::vector<std::vector<uint8_t>> gRewindSpare;
std::vector<uint8_t> gRewindScratch;
size_t gRewindBytes = 0;
int64_t gRewindTimelineMs = 0;
int64_t gRewindLastCaptureMs = -1;
std::chrono::steady_clock::time_point gRewindLastWall{};

Composition composeAtNative(int layout, bool swap, int gap);

Rect scaled(const Rect& r, int scale) { return Rect{r.x * scale, r.y * scale, r.w * scale, r.h * scale}; }

// The layout at `scale` x the DS resolution (every rectangle and the gap scale).
Composition composeFor(int layout, bool swap, int gap, int scale = 1) {
    Composition c = composeAtNative(layout, swap, gap);
    if (scale <= 1) return c;
    c.width *= scale;
    c.height *= scale;
    c.top = scaled(c.top, scale);
    c.bottom = scaled(c.bottom, scale);
    c.scale = scale;
    return c;
}

// Largest scale <= requested whose frame stays within MAX_HD_FRAME_PIXELS.
int fittingScale(int requested, int layout, bool swap, int gap) {
    const Composition native = composeAtNative(layout, swap, gap);
    int scale = std::max(1, std::min(requested, MAX_RENDER_SCALE));
    while (scale > 2 && static_cast<long>(native.width) * scale * native.height * scale > MAX_HD_FRAME_PIXELS) {
        --scale;
    }
    return scale;
}

Composition composeAtNative(int layout, bool swap, int gap) {
    Composition c;
    gap = std::max(0, std::min(gap, 96));
    switch (layout) {
        case LAYOUT_SIDE_BY_SIDE: {
            c.width = SCREEN_W * 2 + gap;
            c.height = SCREEN_H;
            Rect first{0, 0, SCREEN_W, SCREEN_H};
            Rect second{SCREEN_W + gap, 0, SCREEN_W, SCREEN_H};
            c.top = swap ? second : first;
            c.bottom = swap ? first : second;
            break;
        }
        case LAYOUT_SINGLE: {
            c.width = SCREEN_W;
            c.height = SCREEN_H;
            Rect full{0, 0, SCREEN_W, SCREEN_H};
            // Single shows the top screen; Swap shows the touch screen instead.
            if (swap) c.bottom = full; else c.top = full;
            break;
        }
        case LAYOUT_HYBRID: {
            // Focused screen at 2x on the left, the other at 1x vertically
            // centered on the right (DraStic's large + small arrangement).
            c.width = SCREEN_W * 3;
            c.height = SCREEN_H * 2;
            Rect large{0, 0, SCREEN_W * 2, SCREEN_H * 2};
            Rect small{SCREEN_W * 2, SCREEN_H / 2, SCREEN_W, SCREEN_H};
            c.top = swap ? small : large;
            c.bottom = swap ? large : small;
            break;
        }
        case LAYOUT_STACKED:
        default: {
            c.width = SCREEN_W;
            c.height = SCREEN_H * 2 + gap;
            Rect first{0, 0, SCREEN_W, SCREEN_H};
            Rect second{0, SCREEN_H + gap, SCREEN_W, SCREEN_H};
            c.top = swap ? second : first;
            c.bottom = swap ? first : second;
            break;
        }
    }
    return c;
}

void applyComposition(Session& s) {
    s.layout = gLayout;
    s.swapScreens = gSwap;
    s.gap = gGap;
    s.composition = composeFor(gLayout, gSwap, gGap, s.gl ? s.scale : 1);
    if (s.gl) {
        s.hdFrame.assign(static_cast<size_t>(s.composition.width) * s.composition.height, 0xFF000000u);
        s.hdFrameValid = false;
        retra_ds_hd::Scope gl;
        if (gl.ok()) retra_ds_hd::dropQueued();
    }
    const Rect& touchRect = s.composition.bottom;
    gTouchRectX.store(touchRect.x, std::memory_order_relaxed);
    gTouchRectY.store(touchRect.y, std::memory_order_relaxed);
    gTouchRectW.store(touchRect.w, std::memory_order_relaxed);
    gTouchRectH.store(touchRect.h, std::memory_order_relaxed);
    gTouchEnabled.store(true, std::memory_order_release);
}

// Emulation thread, before each frame: press, move or release the DS touch
// screen to match the latest touch from the UI thread.
void applyPendingTouch(Session& s) {
    const uint32_t state = gTouchState.load(std::memory_order_acquire);
    const uint32_t press = gTouchPress.exchange(0, std::memory_order_acq_rel);
    const uint32_t use = (state & TOUCH_DOWN) ? state : press;
    if (use & TOUCH_DOWN) {
        s.nds->TouchScreen(static_cast<u16>((use >> 12) & 0xFFFu), static_cast<u16>(use & 0xFFFu));
        s.touching = true;
    } else if (s.touching) {
        s.nds->ReleaseScreen();
        s.touching = false;
    }
}

void recycleRewindBuffer(std::vector<uint8_t>&& buffer) {
    if (buffer.empty() || gRewindSpare.size() >= 2) return;
    gRewindSpare.emplace_back(std::move(buffer));
}

void dropOldestRewind() {
    gRewindBytes -= gRewind.front().state.size();
    recycleRewindBuffer(std::move(gRewind.front().state));
    gRewind.pop_front();
}

// Emulation thread, after each frame.
void captureRewind(Session& s) {
    // Gameplay-only timeline: a pause, menu or background gap counts as at
    // most REWIND_MAX_FRAME_GAP_MS, like the GB/GBA ring in native-lib.
    const auto now = std::chrono::steady_clock::now();
    if (gRewindLastWall.time_since_epoch().count() != 0) {
        const int64_t deltaMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - gRewindLastWall).count();
        if (deltaMs > 0) gRewindTimelineMs += std::min<int64_t>(deltaMs, REWIND_MAX_FRAME_GAP_MS);
    }
    gRewindLastWall = now;
    if (gRewindLastCaptureMs >= 0 && gRewindTimelineMs - gRewindLastCaptureMs < REWIND_INTERVAL_MS) return;
    gRewindLastCaptureMs = gRewindTimelineMs;

    while (!gRewind.empty() && gRewindTimelineMs - gRewind.front().timelineMs > REWIND_MAX_AGE_MS) {
        dropOldestRewind();
    }

    if (gRewindScratch.empty()) gRewindScratch.resize(REWIND_SCRATCH_START);
    u32 length = 0;
    {
        Savestate state(gRewindScratch.data(), static_cast<u32>(gRewindScratch.size()), true);
        if (state.Error) return;
        s.nds->DoSavestate(&state);
        if (state.Error) {
            // Too small for this game's state: grow, and capture next time.
            if (gRewindScratch.size() < REWIND_SCRATCH_MAX) gRewindScratch.resize(gRewindScratch.size() * 2);
            return;
        }
        length = state.Length();
    }
    if (length == 0 || length > REWIND_MAX_BYTES / 4) return;

    std::vector<uint8_t> bytes;
    for (auto it = gRewindSpare.begin(); it != gRewindSpare.end(); ++it) {
        if (it->capacity() >= length) {
            bytes = std::move(*it);
            gRewindSpare.erase(it);
            break;
        }
    }
    bytes.resize(length);
    std::memcpy(bytes.data(), gRewindScratch.data(), length);
    gRewindBytes += bytes.size();
    gRewind.push_back({gRewindTimelineMs, std::move(bytes)});
    while (gRewind.size() > 1 && gRewindBytes > REWIND_MAX_BYTES) dropOldestRewind();
}

// Builds the HD frame for the frame just emulated (GL scope held).
void presentHd(Session& s, bool turbo, std::chrono::steady_clock::time_point started) {
    NDS& nds = *s.nds;
    const Composition& c = s.composition;
    glActiveTexture(GL_TEXTURE0);
    nds.GPU.GetRenderer3D().BindOutputTexture(nds.GPU.FrontBuffer);
    const retra_ds_hd::Rect top{c.top.x, c.top.y, c.top.w, c.top.h};
    const retra_ds_hd::Rect bottom{c.bottom.x, c.bottom.y, c.bottom.w, c.bottom.h};
    const int width = static_cast<int>(c.width);
    const int height = static_cast<int>(c.height);
    if (!retra_ds_hd::compose(width, height, s.scale, top, bottom)) return;
    s.hdFrame.resize(static_cast<size_t>(width) * height);
    const bool pipelined = s.pipelined || turbo;
    bool got = pipelined && retra_ds_hd::readPrevious(s.hdFrame.data(), width, height);
    if (!got) got = retra_ds_hd::readLatest(s.hdFrame.data(), width, height);
    if (got) s.hdFrameValid = true;

    // Budget check at normal speed while still direct. The first seconds
    // (shader compilation, loading) do not count.
    if (turbo || s.pipelined || ++s.presentedFrames < 180) return;
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - started).count();
    if (ms > 13.5) ++s.slowFrames;
    if (++s.budgetWindow < 120) return;
    if (s.slowFrames >= 12) {
        s.pipelined = true;
        __android_log_print(ANDROID_LOG_INFO, "RetraDS",
                            "HD frames over budget (%d of 120 slow): pipelined readback on", s.slowFrames);
    }
    s.budgetWindow = 0;
    s.slowFrames = 0;
}

// ---- Audio ----
// At most this much unread audio is kept (when nobody reads, e.g. a paused
// audio writer); older audio is dropped first.
constexpr size_t AUDIO_MAX_FRAMES = 48000;

size_t audioFrames(const Session& s) { return (s.audio.size() - s.audioRead) / 2; }

void dropAudioFrames(Session& s, size_t frames) {
    s.audioRead = std::min(s.audio.size(), s.audioRead + frames * 2);
    if (s.audioRead == s.audio.size()) {
        s.audio.clear();
        s.audioRead = 0;
    } else if (s.audioRead >= 16384) {
        s.audio.erase(s.audio.begin(), s.audio.begin() + static_cast<std::ptrdiff_t>(s.audioRead));
        s.audioRead = 0;
    }
}

void clearAudio(Session& s) {
    s.nds->SPU.DrainOutput();
    s.audio.clear();
    s.audioRead = 0;
    s.audioPosition = 0.0;
}

// Emulation thread, right after each emulated frame.
void collectAudio(Session& s) {
    SPU& spu = s.nds->SPU;
    const int available = spu.GetOutputSize();
    if (available <= 0) return;
    const size_t old = s.audio.size();
    s.audio.resize(old + static_cast<size_t>(available) * 2);
    const int got = spu.ReadOutput(s.audio.data() + old, available);
    s.audio.resize(old + static_cast<size_t>(std::max(0, got)) * 2);
    const size_t frames = audioFrames(s);
    if (frames > AUDIO_MAX_FRAMES) {
        const size_t drop = frames - AUDIO_MAX_FRAMES;
        dropAudioFrames(s, drop);
        s.audioPosition = std::max(0.0, s.audioPosition - static_cast<double>(drop));
    }
}

// Fast-forward audio: a band-limited (Blackman-windowed sinc) decimator.
// Fast-forward plays `speed` seconds of game audio per second, so the game's
// sound has to be compressed `speed` times. The old 1/N box average let the
// high part of the spectrum fold back as grit, and rounded the group size so
// non-integer speeds wobbled. This keeps SFX and music clean at any speed:
// the cutoff sits just under the output Nyquist frequency and the kernel is
// always 2 x 8 output samples wide, so it filters as well at 16x as at 2x.
constexpr int DECIMATOR_ZERO_CROSSINGS = 8;
constexpr int DECIMATOR_PHASES = 256;
constexpr double DECIMATOR_PI = 3.14159265358979323846;

struct Decimator {
    double builtFor = 0.0;  // speed the kernel was designed for
    int half = 0;           // taps on each side of the centre
    int taps = 0;
    std::vector<float> kernel;  // DECIMATOR_PHASES x taps, each phase sums to 1
};
Decimator gDecimator;

void buildDecimator(double speed) {
    Decimator& d = gDecimator;
    d.builtFor = speed;
    d.half = static_cast<int>(std::ceil(DECIMATOR_ZERO_CROSSINGS * speed));
    d.taps = d.half * 2;
    d.kernel.assign(static_cast<size_t>(DECIMATOR_PHASES) * d.taps, 0.0f);
    const double cutoff = 0.92 / speed;  // of the game audio's Nyquist frequency
    const double span = static_cast<double>(d.half);
    for (int phase = 0; phase < DECIMATOR_PHASES; ++phase) {
        const double fraction = static_cast<double>(phase) / DECIMATOR_PHASES;
        float* row = &d.kernel[static_cast<size_t>(phase) * d.taps];
        double sum = 0.0;
        for (int tap = 0; tap < d.taps; ++tap) {
            const double x = static_cast<double>(tap - d.half + 1) - fraction;
            const double t = x / span;  // -1..1 across the window
            if (t <= -1.0 || t >= 1.0) continue;
            const double window = 0.42 + 0.5 * std::cos(DECIMATOR_PI * t) + 0.08 * std::cos(2.0 * DECIMATOR_PI * t);
            const double arg = DECIMATOR_PI * cutoff * x;
            const double sinc = std::abs(arg) < 1e-12 ? 1.0 : std::sin(arg) / arg;
            row[tap] = static_cast<float>(sinc * window);
            sum += row[tap];
        }
        if (std::abs(sum) > 1e-12) {
            for (int tap = 0; tap < d.taps; ++tap) row[tap] = static_cast<float>(row[tap] / sum);
        }
    }
}

int16_t clampPcm(float value) {
    if (value >= 32767.0f) return 32767;
    if (value <= -32768.0f) return -32768;
    return static_cast<int16_t>(std::lrintf(value));
}

size_t decimateAudio(Session& s, int16_t* output, size_t maxFrames, double speed) {
    // Redesign only for a real change: the speed Retra measures moves a little
    // every window, and a kernel a few percent off is inaudible.
    if (gDecimator.builtFor <= 0.0 || std::abs(speed - gDecimator.builtFor) > gDecimator.builtFor * 0.05) {
        buildDecimator(speed);
    }
    const Decimator& d = gDecimator;
    const size_t frames = audioFrames(s);
    const int16_t* in = s.audio.data() + s.audioRead;
    size_t produced = 0;
    while (produced < maxFrames) {
        const double position = s.audioPosition;
        const long centre = static_cast<long>(position);
        if (centre + d.half >= static_cast<long>(frames)) break;
        int phase = static_cast<int>((position - static_cast<double>(centre)) * DECIMATOR_PHASES);
        phase = std::max(0, std::min(phase, DECIMATOR_PHASES - 1));
        const float* weights = &d.kernel[static_cast<size_t>(phase) * d.taps];
        const long first = centre - d.half + 1;
        float left = 0.0f, right = 0.0f;
        for (int tap = 0; tap < d.taps; ++tap) {
            const long index = first + tap;
            if (index < 0) continue;  // only right after a reset
            left += weights[tap] * static_cast<float>(in[index * 2]);
            right += weights[tap] * static_cast<float>(in[index * 2 + 1]);
        }
        output[produced * 2] = clampPcm(left);
        output[produced * 2 + 1] = clampPcm(right);
        ++produced;
        s.audioPosition += speed;
    }
    // Keep the left half of the kernel as history; drop everything older.
    const long keepFrom = static_cast<long>(s.audioPosition) - d.half;
    if (keepFrom > 0) {
        const size_t drop = std::min(static_cast<size_t>(keepFrom), frames);
        dropAudioFrames(s, drop);
        s.audioPosition -= static_cast<double>(drop);
    }
    return produced;
}

bool readFile(const std::string& path, std::vector<uint8_t>& out) {
    out.clear();
    FILE* file = std::fopen(path.c_str(), "rb");
    if (!file) return false;
    if (std::fseek(file, 0, SEEK_END) != 0) { std::fclose(file); return false; }
    const long size = std::ftell(file);
    if (size < 0) { std::fclose(file); return false; }
    std::rewind(file);
    out.resize(static_cast<size_t>(size));
    const size_t read = size > 0 ? std::fread(out.data(), 1, out.size(), file) : 0;
    std::fclose(file);
    return read == out.size();
}

bool writeFileAtomic(const std::string& path, const uint8_t* data, size_t size) {
    if (path.empty()) return false;
    const std::string temp = path + ".retra-tmp";
    FILE* file = std::fopen(temp.c_str(), "wb");
    if (!file) return false;
    const size_t written = size ? std::fwrite(data, 1, size, file) : 0;
    const bool flushed = std::fflush(file) == 0;
    const bool closed = std::fclose(file) == 0;
    if (written != size || !flushed || !closed) {
        std::remove(temp.c_str());
        return false;
    }
    if (std::rename(temp.c_str(), path.c_str()) != 0) {
        std::remove(temp.c_str());
        return false;
    }
    return true;
}

void flushSave(Session& s) {
    if (!s.saveDirty || s.saveData.empty()) return;
    if (writeFileAtomic(s.savePath, s.saveData.data(), s.saveData.size())) {
        s.saveDirty = false;
    } else {
        __android_log_print(ANDROID_LOG_WARN, "RetraDS", "Could not write DS save %s", s.savePath.c_str());
    }
}

void setClockToNow(NDS& nds) {
    const std::time_t now = std::time(nullptr);
    std::tm local{};
    localtime_r(&now, &local);
    nds.RTC.SetDateTime(local.tm_year + 1900, local.tm_mon + 1, local.tm_mday,
                        local.tm_hour, local.tm_min, local.tm_sec);
}

void configureRenderer(NDS& nds) {
    Renderer3D& current = nds.GPU.GetRenderer3D();
    if (current.Accelerated) return; // threaded 3D is a software-renderer option
    static_cast<SoftRenderer&>(current).SetThreaded(gThreaded3D, nds.GPU);
}

// Puts the renderer for gRenderScale on the session: melonDS's OpenGL
// renderer at 2-4x (when this device can run it), otherwise the software one.
// Needs no current GL context; takes one when it uses OpenGL.
void selectRenderer(Session& s) {
    NDS& nds = *s.nds;
    const int scale = fittingScale(gRenderScale, gLayout, gSwap, gGap);
    if (scale > 1 && retra_ds_hd::ensureContext()) {
        retra_ds_hd::Scope gl;
        if (gl.ok()) {
            if (s.gl) {
                static_cast<GLRenderer&>(nds.GPU.GetRenderer3D()).SetRenderSettings(false, scale);
                s.scale = scale;
                s.glScale = scale;
                s.fastForward = false;
                return;
            }
            if (std::unique_ptr<GLRenderer> renderer = GLRenderer::New()) {
                renderer->SetRenderSettings(false, scale);
                nds.GPU.SetRenderer3D(std::move(renderer));
                s.gl = true;
                s.scale = scale;
                s.glScale = scale;
                s.fastForward = false;
                __android_log_print(ANDROID_LOG_INFO, "RetraDS", "HD renderer on at %dx", scale);
                return;
            }
            __android_log_print(ANDROID_LOG_WARN, "RetraDS", "HD renderer failed to start; using software 3D");
        }
    }
    if (s.gl) {
        // Leaving HD: the OpenGL renderer frees its GL objects in its destructor.
        retra_ds_hd::Scope gl;
        nds.GPU.SetRenderer3D(std::make_unique<SoftRenderer>());
    }
    s.gl = false;
    s.scale = 1;
    s.glScale = 1;
    s.fastForward = false;
    configureRenderer(nds);
}

uint32_t toMelonKeyMask(uint32_t retraKeys) {
    // melonDS input is active-low: a set bit means the button is released.
    return (~retraKeys) & KEY_MASK_ALL;
}

inline uint32_t toArgb(uint32_t melon) {
    // melonDS framebuffers are 0x00RRGGBB.
    return 0xFF000000u | (melon & 0x00FFFFFFu);
}

void blit(const uint32_t* source, const Rect& rect, uint32_t* dest, unsigned destWidth) {
    if (!source || rect.w <= 0 || rect.h <= 0) return;
    const int scale = rect.w / SCREEN_W;
    if (scale <= 1) {
        for (int y = 0; y < SCREEN_H; ++y) {
            const uint32_t* row = source + y * SCREEN_W;
            uint32_t* out = dest + static_cast<size_t>(rect.y + y) * destWidth + rect.x;
            for (int x = 0; x < SCREEN_W; ++x) out[x] = toArgb(row[x]);
        }
        return;
    }
    // Integer nearest-neighbour upscale keeps pixel art sharp.
    for (int y = 0; y < SCREEN_H; ++y) {
        const uint32_t* row = source + y * SCREEN_W;
        for (int sy = 0; sy < scale; ++sy) {
            uint32_t* out = dest + static_cast<size_t>(rect.y + y * scale + sy) * destWidth + rect.x;
            for (int x = 0; x < SCREEN_W; ++x) {
                const uint32_t pixel = toArgb(row[x]);
                for (int sx = 0; sx < scale; ++sx) *out++ = pixel;
            }
        }
    }
}

} // namespace

bool available() { return true; }
bool active() { return gSession && gSession->nds; }

bool load(const char* romPath, const char* savePath, unsigned audioRate) {
    shutdown();
    if (!romPath) return false;

    // Read straight into the buffer melonDS takes ownership of: DS ROMs can be
    // hundreds of MiB, so never hold a second copy.
    std::unique_ptr<u8[]> romData;
    u32 romLength = 0;
    {
        FILE* file = std::fopen(romPath, "rb");
        if (!file) return false;
        std::fseek(file, 0, SEEK_END);
        const long size = std::ftell(file);
        std::rewind(file);
        if (size < 0x200 || size > 0x20000000L) { std::fclose(file); return false; }
        romLength = static_cast<u32>(size);
        romData = std::unique_ptr<u8[]>(new (std::nothrow) u8[romLength]);
        const bool ok = romData && std::fread(romData.get(), 1, romLength, file) == romLength;
        std::fclose(file);
        if (!ok) return false;
    }

    auto session = std::make_unique<Session>();
    session->savePath = savePath ? savePath : "";

    NDSCart::NDSCartArgs cartArgs{};
    if (!session->savePath.empty()) {
        std::vector<uint8_t> save;
        if (readFile(session->savePath, save) && !save.empty()) {
            cartArgs.SRAM = std::make_unique<u8[]>(save.size());
            std::memcpy(cartArgs.SRAM.get(), save.data(), save.size());
            cartArgs.SRAMLength = static_cast<u32>(save.size());
            session->saveData = std::move(save);
        }
    }

    auto cart = NDSCart::ParseROM(std::move(romData), romLength, session.get(), std::move(cartArgs));
    if (!cart) {
        __android_log_print(ANDROID_LOG_ERROR, "RetraDS", "melonDS could not parse %s", romPath);
        return false;
    }

    NDSArgs args{};
    // Built-in FreeBIOS + generated firmware: no dumps needed. Direct boot
    // is forced below because FreeBIOS cannot run the firmware menu.
    args.Firmware = Firmware(0);
    if (gJit) {
        JITArgs jit{};
        jit.FastMemory = gFastMemory;
        args.JIT = jit;
    } else {
        args.JIT = std::nullopt;
    }
    // Full 16-bit output. The original DS truncates its mix to 10 bits, which
    // adds hiss and grit to quiet sounds and fades; the game's mix and
    // timing are unchanged.
    args.BitDepth = AudioBitDepth::_16Bit;
    args.Interpolation = static_cast<AudioInterpolation>(std::max(0, std::min(gInterpolation, 4)));
    args.OutputSampleRate = static_cast<double>(audioRate ? audioRate : 48000u);

    session->outputRate = audioRate ? audioRate : 48000u;
    session->nds = std::make_unique<NDS>(std::move(args), session.get());
    NDS& nds = *session->nds;
    nds.Reset();
    nds.SetNDSCart(std::move(cart));
    nds.Reset();
    setClockToNow(nds);
    selectRenderer(*session);
    nds.SetupDirectBoot("game.nds");
    nds.Start();

    // A cart without an existing save gets its detected size from melonDS.
    if (session->saveData.empty()) {
        const u32 length = nds.GetNDSSaveLength();
        if (length > 0) {
            if (const u8* memory = nds.GetNDSSave()) {
                session->saveData.assign(memory, memory + length);
            }
        }
    }

    clearRewind();
    releaseTouch();
    gTouchPress.store(0, std::memory_order_relaxed);
    applyComposition(*session);
    gSession = std::move(session);
    return true;
}

void shutdown() {
    if (!gSession) return;
    gTouchEnabled.store(false, std::memory_order_release);
    releaseTouch();
    clearRewind();
    flushSave(*gSession);
    {
        // The OpenGL renderer releases its GL objects when the NDS goes away.
        retra_ds_hd::Scope gl;
        if (gl.ok()) retra_ds_hd::dropQueued();
        if (gSession->nds) gSession->nds->Stop();
        gSession->nds.reset();
    }
    gSession.reset();
}

bool reset() {
    if (!active()) return false;
    Session& s = *gSession;
    flushSave(s);
    retra_ds_hd::Scope gl;
    s.nds->Reset();
    setClockToNow(*s.nds);
    s.nds->SetupDirectBoot("game.nds");
    s.nds->Start();
    s.stopped = false;
    s.touching = false;
    clearAudio(s);
    s.hdFrameValid = false;
    if (gl.ok()) retra_ds_hd::dropQueued();
    clearRewind();
    return true;
}

void runFrame(uint32_t keys, bool present) {
    if (!active()) return;
    Session& s = *gSession;
    NDS& nds = *s.nds;
    if (s.stopped) return;
    const auto started = std::chrono::steady_clock::now();
    std::optional<retra_ds_hd::Scope> gl;
    if (s.gl) gl.emplace();
    applyPendingTouch(s);
    nds.SetKeyMask(toMelonKeyMask(keys));
    if (nds.IsLidClosed() != s.lidClosed) nds.SetLidClosed(s.lidClosed);
    nds.RunFrame();
    collectAudio(s);
    if (s.saveDirty && ++s.framesSinceSaveWrite >= SAVE_FLUSH_IDLE_FRAMES) {
        flushSave(s);
    }
    captureRewind(s);
    if (!present) {
        // Hidden fast-forward frame: the software frame stays in melonDS's
        // buffers and HD skips the compose + readback entirely.
        ++s.framesSincePresent;
        return;
    }
    const bool turbo = s.framesSincePresent > 0;
    s.framesSincePresent = 0;
    if (gl && gl->ok()) presentHd(s, turbo, started);
}

void runFrames(int frames, uint32_t keys) {
    const int count = std::max(1, std::min(frames, 16));
    for (int i = 0; i < count; ++i) runFrame(keys, i == count - 1);
}

namespace {
std::optional<retra_ds_hd::Scope> gSliceGl;

// GL scope held. Only touches the renderer when the 3D scale really changes.
void applyGlScale(Session& s) {
    const int target = s.fastForward ? std::min(s.scale, FAST_FORWARD_GL_SCALE) : s.scale;
    if (target == s.glScale) return;
    static_cast<GLRenderer&>(s.nds->GPU.GetRenderer3D()).SetRenderSettings(false, target);
    s.glScale = target;
}
} // namespace

void beginFastForwardSlice() {
    if (!active() || !gSession->gl) return;
    Session& s = *gSession;
    gSliceGl.emplace();
    if (!gSliceGl->ok()) return;
    s.fastForward = true;
    applyGlScale(s);
}

void endFastForwardSlice() {
    gSliceGl.reset();
}

void leaveFastForward() {
    if (!active() || !gSession->gl || !gSession->fastForward) return;
    Session& s = *gSession;
    retra_ds_hd::Scope gl;
    if (!gl.ok()) return;
    s.fastForward = false;
    applyGlScale(s);
}

unsigned frameWidth() { return active() ? gSession->composition.width : composeFor(gLayout, gSwap, gGap).width; }
unsigned frameHeight() { return active() ? gSession->composition.height : composeFor(gLayout, gSwap, gGap).height; }
int renderScale() { return active() && gSession->gl ? gSession->scale : 1; }

void copyFrame(int32_t* destination) {
    if (!active() || !destination) return;
    Session& s = *gSession;
    NDS& nds = *s.nds;
    const Composition& c = s.composition;
    auto* out = reinterpret_cast<uint32_t*>(destination);
    const size_t pixels = static_cast<size_t>(c.width) * c.height;
    if (s.gl) {
        if (s.hdFrameValid && s.hdFrame.size() >= pixels) std::memcpy(out, s.hdFrame.data(), pixels * 4);
        else std::fill(out, out + pixels, 0xFF000000u);
        return;
    }
    std::fill(out, out + pixels, 0xFF000000u);
    const int front = nds.GPU.FrontBuffer;
    const uint32_t* top = nds.GPU.Framebuffer[front][0].get();
    const uint32_t* bottom = nds.GPU.Framebuffer[front][1].get();
    blit(top, c.top, out, c.width);
    blit(bottom, c.bottom, out, c.width);
}

bool touch(float frameX, float frameY, bool down) {
    if (!gTouchEnabled.load(std::memory_order_acquire)) return false;
    if (!down) {
        releaseTouch();
        return false;
    }
    const Rect r{gTouchRectX.load(std::memory_order_relaxed), gTouchRectY.load(std::memory_order_relaxed),
                 gTouchRectW.load(std::memory_order_relaxed), gTouchRectH.load(std::memory_order_relaxed)};
    if (r.w <= 0 || r.h <= 0) return false;
    // A drag that started on the touch screen keeps tracking at the edge.
    if (!r.contains(frameX, frameY) && !gTouchDragging.load(std::memory_order_relaxed)) return false;
    float x = (frameX - r.x) * SCREEN_W / static_cast<float>(r.w);
    float y = (frameY - r.y) * SCREEN_H / static_cast<float>(r.h);
    x = std::max(0.0f, std::min(x, static_cast<float>(SCREEN_W - 1)));
    y = std::max(0.0f, std::min(y, static_cast<float>(SCREEN_H - 1)));
    const uint32_t packed = TOUCH_DOWN | (static_cast<uint32_t>(x) << 12) | static_cast<uint32_t>(y);
    const uint32_t previous = gTouchState.exchange(packed, std::memory_order_acq_rel);
    if (!(previous & TOUCH_DOWN)) gTouchPress.store(packed, std::memory_order_release);
    gTouchDragging.store(true, std::memory_order_relaxed);
    return true;
}

void releaseTouch() {
    // The emulation thread releases the DS screen at the start of its next
    // frame (applyPendingTouch); a press latched this frame still lands first.
    gTouchState.store(0, std::memory_order_release);
    gTouchDragging.store(false, std::memory_order_relaxed);
}

size_t readAudio(int16_t* output, size_t maxFrames, double speed, unsigned outputRate) {
    if (!active() || !output || maxFrames == 0) return 0;
    Session& s = *gSession;
    speed = std::max(1.0, std::min(speed, 16.0));

    // The game is loaded before Android reports its real output clock (often
    // 48 kHz, while the default is 44.1 kHz). A DS mixing at 44.1 kHz into a
    // 48 kHz stream runs ~8% short of audio: it drained the buffer every second
    // or so and playback stopped and restarted (and the pitch was high).
    // Follow the output clock whenever it differs.
    if (outputRate >= 8000 && outputRate != s.outputRate) {
        s.nds->SPU.SetOutputSampleRate(static_cast<double>(outputRate));
        s.outputRate = outputRate;
        s.audio.clear();
        s.audioRead = 0;
        s.audioPosition = 0.0;
        __android_log_print(ANDROID_LOG_INFO, "RetraDS", "Audio output rate %u Hz", outputRate);
        return 0;
    }

    if (speed <= 1.0001) {
        // 1x: melonDS's band-limited output, untouched (bit-exact). Leaving
        // fast-forward drops the decimator's history so nothing repeats.
        if (s.audioPosition > 0.0) {
            dropAudioFrames(s, static_cast<size_t>(s.audioPosition));
            s.audioPosition = 0.0;
        }
        const size_t frames = std::min(maxFrames, audioFrames(s));
        if (frames == 0) return 0;
        std::memcpy(output, s.audio.data() + s.audioRead, frames * 2 * sizeof(int16_t));
        dropAudioFrames(s, frames);
        return frames;
    }
    return decimateAudio(s, output, maxFrames, speed);
}

void discardAudio() {
    if (!active()) return;
    clearAudio(*gSession);
}

bool saveState(const char* path) {
    if (!active() || !path) return false;
    Savestate state;
    if (state.Error) return false;
    retra_ds_hd::Scope gl;
    gSession->nds->DoSavestate(&state);
    if (state.Error) return false;
    return writeFileAtomic(path, static_cast<const uint8_t*>(state.Buffer()), state.Length());
}

bool loadState(const char* path) {
    if (!active() || !path) return false;
    std::vector<uint8_t> bytes;
    if (!readFile(path, bytes) || bytes.empty()) return false;
    NDS& nds = *gSession->nds;
    retra_ds_hd::Scope gl;

    auto backup = std::make_unique<Savestate>(Savestate::DEFAULT_SIZE);
    if (backup->Error || !nds.DoSavestate(backup.get()) || backup->Error) return false;

    Savestate state(bytes.data(), static_cast<u32>(bytes.size()), false);
    if (!nds.DoSavestate(&state) || state.Error) {
        backup->Rewind(false);
        nds.DoSavestate(backup.get());
        return false;
    }
    gSession->touching = false;
    nds.ReleaseScreen();
    clearAudio(*gSession);
    gSession->hdFrameValid = false;
    if (gl.ok()) retra_ds_hd::dropQueued();
    clearRewind();
    return true;
}

int rewindAvailableSeconds() {
    if (!active() || gRewind.empty()) return 0;
    const int64_t ageMs = gRewindTimelineMs - gRewind.front().timelineMs;
    return static_cast<int>(std::max<int64_t>(0, std::min<int64_t>(15, ageMs / 1000)));
}

bool rewindBySeconds(int seconds) {
    if (!active()) return false;
    if (seconds != 5 && seconds != 10 && seconds != 15) return false;
    const int64_t target = gRewindTimelineMs - static_cast<int64_t>(seconds) * 1000;
    const RewindSnapshot* selected = nullptr;
    for (auto it = gRewind.rbegin(); it != gRewind.rend(); ++it) {
        if (it->timelineMs <= target) {
            selected = &*it;
            break;
        }
    }
    if (!selected || selected->state.empty()) return false;

    Session& s = *gSession;
    NDS& nds = *s.nds;
    retra_ds_hd::Scope gl;
    // The snapshot came from this session, so it always matches the machine.
    Savestate state(const_cast<uint8_t*>(selected->state.data()), static_cast<u32>(selected->state.size()), false);
    if (state.Error || !nds.DoSavestate(&state) || state.Error) return false;
    s.touching = false;
    nds.ReleaseScreen();
    clearAudio(s);
    s.hdFrameValid = false;
    if (gl.ok()) retra_ds_hd::dropQueued();
    // Later snapshots belong to the abandoned timeline.
    clearRewind();
    return true;
}

void clearRewind() {
    while (!gRewind.empty()) dropOldestRewind();
    gRewindBytes = 0;
    gRewindTimelineMs = 0;
    gRewindLastCaptureMs = -1;
    gRewindLastWall = {};
}

void clearCheats() {
    if (!active()) return;
    gSession->nds->AREngine.Cheats.clear();
}

bool addCheat(const std::string& name, const std::string& code, bool enabled) {
    if (!active()) return false;
    // Action Replay DS: pairs of 32-bit hex words ("XXXXXXXX YYYYYYYY"),
    // usually one pair per line. Accepted as pasted from cheat sites: the
    // pair may be written without a space ("94000130FCFF0000"), and lines
    // with no hex code at all ("Press L+R", "[Max money]", "# note") are
    // labels and skipped. A line that mixes a code with other text is still
    // rejected, so a typo never silently drops half of a code.
    std::vector<u32> words;
    size_t lineStart = 0;
    while (lineStart <= code.size()) {
        size_t lineEnd = code.find('\n', lineStart);
        if (lineEnd == std::string::npos) lineEnd = code.size();
        const std::string line = code.substr(lineStart, lineEnd - lineStart);
        lineStart = lineEnd + 1;

        std::string digits;
        bool other = false;
        int hexRun = 0, longestHexRun = 0;
        for (char c : line) {
            const unsigned char u = static_cast<unsigned char>(c);
            if (std::isxdigit(u)) {
                digits += c;
                longestHexRun = std::max(longestHexRun, ++hexRun);
            } else {
                hexRun = 0;
                if (c != ' ' && c != '\t' && c != '\r' && c != ':' && c != '-') other = true;
            }
        }
        if (digits.empty()) continue;
        if (other) {
            if (longestHexRun >= 8) return false;  // a code with stray text
            continue;                              // a label
        }
        if (digits.size() % 8 != 0) return false;
        for (size_t i = 0; i < digits.size(); i += 8) {
            words.push_back(static_cast<u32>(std::stoul(digits.substr(i, 8), nullptr, 16)));
        }
        if (lineEnd == code.size()) break;
    }
    if (words.empty() || (words.size() % 2) != 0) return false;

    ARCode cheat{};
    cheat.Parent = nullptr;
    cheat.Name = name;
    cheat.Enabled = enabled;
    cheat.Code = std::move(words);
    gSession->nds->AREngine.Cheats.push_back(std::move(cheat));
    return true;
}

static bool parseFlag(const std::string& value) {
    return value == "1" || value == "true" || value == "on" || value == "yes";
}

static int parseInt(const std::string& value, int fallback) {
    try { return std::stoi(value); } catch (...) { return fallback; }
}

bool setOption(const std::string& key, const std::string& value) {
    const unsigned oldWidth = frameWidth();
    const unsigned oldHeight = frameHeight();

    if (key == "retra.ds.layout") {
        gLayout = std::max(0, std::min(parseInt(value, LAYOUT_STACKED), static_cast<int>(LAYOUT_HYBRID)));
    } else if (key == "retra.ds.swap") {
        gSwap = parseFlag(value);
    } else if (key == "retra.ds.gap") {
        gGap = std::max(0, std::min(parseInt(value, 0), 96));
    } else if (key == "retra.ds.resolution") {
        gRenderScale = std::max(1, std::min(parseInt(value, 2), MAX_RENDER_SCALE));
        if (active()) {
            selectRenderer(*gSession);
            applyComposition(*gSession);
            if (gSession->touching) releaseTouch();
        }
        return frameWidth() != oldWidth || frameHeight() != oldHeight;
    } else if (key == "retra.ds.threaded3d") {
        gThreaded3D = parseFlag(value);
        if (active()) configureRenderer(*gSession->nds);
    } else if (key == "retra.ds.jit") {
        gJit = parseFlag(value);  // applies to the next game
    } else if (key == "retra.ds.fastmem") {
        gFastMemory = parseFlag(value);  // applies to the next game
    } else if (key == "retra.ds.interpolation") {
        gInterpolation = std::max(0, std::min(parseInt(value, 0), 4));
        if (active()) gSession->nds->SPU.SetInterpolation(static_cast<AudioInterpolation>(gInterpolation));
    } else if (key == "retra.ds.lid") {
        if (active()) gSession->lidClosed = parseFlag(value);
        return false;
    } else if (key == "retra.ds.mic") {
        if (active()) {
            gSession->micBlowing = parseFlag(value);
            if (!gSession->micBlowing) gSession->micPosition = 0;
        }
        return false;
    } else {
        return false;
    }

    if (active()) {
        // A layout change can change which HD scale fits (MAX_HD_FRAME_PIXELS).
        if (gSession->gl && fittingScale(gRenderScale, gLayout, gSwap, gGap) != gSession->scale) {
            selectRenderer(*gSession);
        }
        applyComposition(*gSession);
        if (gSession->touching) releaseTouch();
    }
    return frameWidth() != oldWidth || frameHeight() != oldHeight;
}

void onNdsSaveWritten(const uint8_t* data, uint32_t length, uint32_t offset, uint32_t count) {
    if (!gSession || !data || length == 0) return;
    Session& s = *gSession;
    if (s.saveData.size() != length) {
        s.saveData.assign(data, data + length);
    } else if (offset < length) {
        const uint32_t n = std::min(count, length - offset);
        std::memcpy(s.saveData.data() + offset, data + offset, n);
    }
    s.saveDirty = true;
    s.framesSinceSaveWrite = 0;
}

void onCoreStopped() {
    if (gSession) gSession->stopped = true;
}

int readMicInput(int16_t* data, int maxLength) {
    if (!gSession || !data || maxLength <= 0) return 0;
    Session& s = *gSession;
    if (!s.micBlowing) {
        std::fill(data, data + maxLength, static_cast<int16_t>(0));
        return maxLength;
    }
    // Loop melonDS's recorded "blow into the mic" sample while held.
    constexpr size_t sampleCount = sizeof(mic_blow) / sizeof(mic_blow[0]);
    for (int i = 0; i < maxLength; ++i) {
        data[i] = mic_blow[s.micPosition];
        s.micPosition = (s.micPosition + 1) % sampleCount;
    }
    return maxLength;
}

#endif // RETRA_DS_ENABLED

} // namespace retra_ds
