// Retra's Nintendo DS session. See retra_nds.h.
//
// The pipeline, rebuilt on PokeDaisy's DS frontend (GPL-3.0-or-later, Lidor
// Itzhari, https://pokedaisy.com):
//
//  - Execution: one core (melonDS with its ARM64 JIT and fast memory, or
//    DSperate) behind nds_backend.h. Frames nobody sees (fast-forward,
//    catch-up) run their game logic in full but skip drawing.
//  - Video: at 1x both screens are copied into the frame Kotlin shows. In HD
//    melonDS draws on the GPU and nds_gl.cpp composes the frame straight into
//    the game view's SurfaceTexture: no readback, no copy through Java.
//  - Audio: each frame's samples go into a lock-free ring. The audio thread
//    reads it without the core lock (a long frame never stalls the audio
//    callback) and owns the speed / rate conversion (nds_audio_dsp.h).
//  - Saves: a battery save is written on its own thread once the game has
//    stopped writing for half a second, replacing the file in one step
//    (nds_save.h). Save states and rewind keep the player's newest battery
//    save, so loading an older state never rolls an in-game save back.

#include "retra_nds.h"

#include "nds_backend.h"
#include "nds_gl.h"
#include "nds_save.h"
#include "nds_audio_dsp.h"
#include "nds_melonds_host.h"

#include <android/log.h>
#include <android/native_window.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <vector>

#define LOG_TAG "RetraDS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace retra_nds {

namespace {

// ---------------------------------------------------------------- options
// Options survive between games so the user's settings apply to the next ROM.

enum CoreChoice { CHOICE_AUTO = 0, CHOICE_MELONDS = 1, CHOICE_DSPERATE = 2 };

int gCoreChoice = CHOICE_AUTO;
int gLayout = LAYOUT_STACKED;
bool gSwap = false;
int gGap = 0;
bool gThreaded3D = true;
bool gJit = true;
bool gFastMemory = true;
bool gCpuBoost = false;
int gInterpolation = 0;
int gRenderScale = 2;  // requested: 1 = software, 2-4 = HD on the GPU
std::atomic<bool> gKeepPitch{false};

constexpr long MAX_HD_FRAME_PIXELS = 1024L * 1536L;
constexpr int MAX_RENDER_SCALE = 4;
// Battery saves: written once the game has not written for this many frames
// (it writes a sector at a time), retried this often when a write failed.
constexpr int SAVE_QUIET_FRAMES = 30;
constexpr int SAVE_RETRY_FRAMES = 120;
// Before a game closes mid-save, it runs at most this many more frames (not
// shown, not heard) to finish writing.
constexpr int SAVE_FINISH_FRAMES = 120;

// ---------------------------------------------------------------- layout

struct Composition {
    int width = SCREEN_W;
    int height = SCREEN_H * 2;
    gl::Rect top;     // w == 0: hidden
    gl::Rect bottom;
    int scale = 1;
};

bool contains(const gl::Rect& r, float px, float py)
{
    return px >= r.x && py >= r.y && px < r.x + r.w && py < r.y + r.h;
}

Composition composeAtNative(int layout, bool swap, int gap)
{
    Composition c;
    gap = std::clamp(gap, 0, 96);
    switch (layout) {
        case LAYOUT_SIDE_BY_SIDE: {
            c.width = SCREEN_W * 2 + gap;
            c.height = SCREEN_H;
            const gl::Rect first{0, 0, SCREEN_W, SCREEN_H};
            const gl::Rect second{SCREEN_W + gap, 0, SCREEN_W, SCREEN_H};
            c.top = swap ? second : first;
            c.bottom = swap ? first : second;
            break;
        }
        case LAYOUT_SINGLE: {
            c.width = SCREEN_W;
            c.height = SCREEN_H;
            const gl::Rect full{0, 0, SCREEN_W, SCREEN_H};
            // Single shows the top screen; Swap shows the touch screen instead.
            if (swap) c.bottom = full; else c.top = full;
            break;
        }
        case LAYOUT_HYBRID: {
            // Focused screen at 2x on the left, the other at 1x vertically
            // centered on the right (DraStic's large + small arrangement).
            c.width = SCREEN_W * 3;
            c.height = SCREEN_H * 2;
            const gl::Rect large{0, 0, SCREEN_W * 2, SCREEN_H * 2};
            const gl::Rect small{SCREEN_W * 2, SCREEN_H / 2, SCREEN_W, SCREEN_H};
            c.top = swap ? small : large;
            c.bottom = swap ? large : small;
            break;
        }
        case LAYOUT_STACKED:
        default: {
            c.width = SCREEN_W;
            c.height = SCREEN_H * 2 + gap;
            const gl::Rect first{0, 0, SCREEN_W, SCREEN_H};
            const gl::Rect second{0, SCREEN_H + gap, SCREEN_W, SCREEN_H};
            c.top = swap ? second : first;
            c.bottom = swap ? first : second;
            break;
        }
    }
    return c;
}

gl::Rect scaled(const gl::Rect& r, int scale) { return gl::Rect{r.x * scale, r.y * scale, r.w * scale, r.h * scale}; }

Composition composeFor(int layout, bool swap, int gap, int scale)
{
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
int fittingScale(int requested, int layout, bool swap, int gap)
{
    const Composition native = composeAtNative(layout, swap, gap);
    int scale = std::clamp(requested, 1, MAX_RENDER_SCALE);
    while (scale > 2 && static_cast<long>(native.width) * scale * native.height * scale > MAX_HD_FRAME_PIXELS) --scale;
    return scale;
}

gl::Layout toLayout(const Composition& c) { return gl::Layout{c.width, c.height, c.top, c.bottom}; }

// Draws a 1x screen into the frame, integer nearest-neighbour when its
// rectangle is larger (the hybrid layout's large screen).
void blit(const uint32_t* source, const gl::Rect& rect, uint32_t* dest, int destWidth)
{
    if (!source || rect.w <= 0 || rect.h <= 0) return;
    const int scale = std::max(1, rect.w / SCREEN_W);
    for (int y = 0; y < SCREEN_H; ++y) {
        const uint32_t* row = source + y * SCREEN_W;
        for (int sy = 0; sy < scale; ++sy) {
            uint32_t* out = dest + static_cast<size_t>(rect.y + y * scale + sy) * destWidth + rect.x;
            if (scale == 1) {
                std::memcpy(out, row, SCREEN_W * sizeof(uint32_t));
                continue;
            }
            for (int x = 0; x < SCREEN_W; ++x) {
                const uint32_t pixel = row[x];
                for (int sx = 0; sx < scale; ++sx) *out++ = pixel;
            }
        }
    }
}

// ---------------------------------------------------------------- touch
// Handed from the UI thread to the emulation thread lock-free: the touch
// screen's rectangle in frame pixels and the latest touch, TOUCH_DOWN | x << 12
// | y in DS pixels. gTouchPress latches the first contact so a tap shorter
// than one frame still reaches the game.

constexpr uint32_t TOUCH_DOWN = 0x80000000u;
std::atomic<bool> gTouchEnabled{false};
std::atomic<int> gTouchRectX{0}, gTouchRectY{0}, gTouchRectW{0}, gTouchRectH{0};
std::atomic<uint32_t> gTouchState{0};
std::atomic<uint32_t> gTouchPress{0};
std::atomic<bool> gTouchDragging{false};

// ---------------------------------------------------------------- audio
// Single producer (the thread running frames, under coreMutex), single
// consumer (the audio thread, no core lock). Interleaved stereo frames.

constexpr size_t RING_FRAMES = 1u << 16;   // ~1.4 s at 48 kHz
int16_t gRing[RING_FRAMES * 2];
std::atomic<size_t> gRingWrite{0};
std::atomic<size_t> gRingRead{0};
// The ring was full (nobody read for a while): the reader drops what is
// queued and restarts from the newest audio.
std::atomic<bool> gRingOverflow{false};
// Bumped to make the reader drop everything it holds (state loads, resets).
std::atomic<uint32_t> gAudioFlush{0};
// Output rate the core mixes for, and the one the reader asks for.
std::atomic<unsigned> gAppliedRate{0};
std::atomic<unsigned> gWantedRate{0};
std::atomic<bool> gAudioActive{false};

void ringPush(const int16_t* samples, size_t frames)
{
    const size_t w = gRingWrite.load(std::memory_order_relaxed);
    const size_t r = gRingRead.load(std::memory_order_acquire);
    if (frames > RING_FRAMES - (w - r)) {
        gRingOverflow.store(true, std::memory_order_release);
        return;
    }
    for (size_t i = 0; i < frames; ++i) {
        const size_t at = ((w + i) & (RING_FRAMES - 1)) * 2;
        gRing[at] = samples[i * 2];
        gRing[at + 1] = samples[i * 2 + 1];
    }
    gRingWrite.store(w + frames, std::memory_order_release);
}

// Reader state: only the audio thread touches it (under gReaderLock, which
// only another reader would contend for).
constexpr int ENGINE_NONE = 0;
constexpr int ENGINE_RESAMPLE = 1;
constexpr int ENGINE_STRETCH = 2;

struct Reader {
    std::vector<int16_t> stage;     // pulled from the ring, not yet consumed
    size_t stageRead = 0;           // first unread short
    retra_dsp::SincResampler resampler;
    retra_dsp::TimeStretch stretch;
    int engine = ENGINE_NONE;
    uint32_t flushSeen = 0;
};
std::mutex gReaderLock;
Reader gReader;

size_t stagedFrames(const Reader& a) { return (a.stage.size() - a.stageRead) / 2; }

void dropStaged(Reader& a, size_t frames)
{
    a.stageRead = std::min(a.stage.size(), a.stageRead + frames * 2);
    if (a.stageRead == a.stage.size()) {
        a.stage.clear();
        a.stageRead = 0;
    } else if (a.stageRead >= 16384) {
        a.stage.erase(a.stage.begin(), a.stage.begin() + static_cast<std::ptrdiff_t>(a.stageRead));
        a.stageRead = 0;
    }
}

void resetReader(Reader& a)
{
    gRingRead.store(gRingWrite.load(std::memory_order_acquire), std::memory_order_release);
    a.stage.clear();
    a.stageRead = 0;
    a.resampler.reset();
    a.stretch.reset();
    a.engine = ENGINE_NONE;
}

void pullRing(Reader& a)
{
    const size_t r = gRingRead.load(std::memory_order_relaxed);
    const size_t w = gRingWrite.load(std::memory_order_acquire);
    const size_t frames = w - r;
    if (!frames) return;
    const size_t old = a.stage.size();
    a.stage.resize(old + frames * 2);
    for (size_t i = 0; i < frames; ++i) {
        const size_t at = ((r + i) & (RING_FRAMES - 1)) * 2;
        a.stage[old + i * 2] = gRing[at];
        a.stage[old + i * 2 + 1] = gRing[at + 1];
    }
    gRingRead.store(w, std::memory_order_release);
}

// Hands the stream to another converter at the point the old one reached, so
// switching between "resample" and "keep pitch" neither repeats nor skips.
void switchEngine(Reader& a, int engine, unsigned rate)
{
    size_t consumed = 0;
    if (a.engine == ENGINE_RESAMPLE) consumed = a.resampler.consumedFrames();
    else if (a.engine == ENGINE_STRETCH) consumed = a.stretch.consumedFrames();
    dropStaged(a, std::min(consumed, stagedFrames(a)));
    a.resampler.reset();
    a.stretch.configure(rate ? rate : 48000u);
    a.stretch.reset();
    a.engine = engine;
}

// ---------------------------------------------------------------- saves

class SaveWriter {
public:
    ~SaveWriter()
    {
        {
            std::lock_guard<std::mutex> l(m_);
            quit_ = true;
        }
        cv_.notify_all();
        if (thread_.joinable()) thread_.join();
    }

    void submit(const std::string& path, std::vector<uint8_t>&& data)
    {
        {
            std::lock_guard<std::mutex> l(m_);
            if (!thread_.joinable()) thread_ = std::thread([this] { loop(); });
            path_ = path;
            data_ = std::move(data);
            pending_ = true;
        }
        cv_.notify_all();
    }

    // Waits for every submitted save to be on disk.
    void flush()
    {
        std::unique_lock<std::mutex> l(m_);
        idle_.wait(l, [this] { return !pending_ && !busy_; });
    }

    bool failed() const { return failed_.load(std::memory_order_acquire); }
    void clearFailed() { failed_.store(false, std::memory_order_release); }

private:
    void loop()
    {
        std::unique_lock<std::mutex> l(m_);
        for (;;) {
            cv_.wait(l, [this] { return pending_ || quit_; });
            if (!pending_ && quit_) return;
            std::string path = std::move(path_);
            std::vector<uint8_t> data = std::move(data_);
            pending_ = false;
            busy_ = true;
            l.unlock();
            const bool ok = replaceFile(path, data.data(), data.size());
            if (!ok) LOGW("Could not write the DS save %s", path.c_str());
            failed_.store(!ok, std::memory_order_release);
            l.lock();
            busy_ = false;
            idle_.notify_all();
        }
    }

    std::mutex m_;
    std::condition_variable cv_;
    std::condition_variable idle_;
    std::thread thread_;
    std::string path_;
    std::vector<uint8_t> data_;
    bool pending_ = false;
    bool busy_ = false;
    bool quit_ = false;
    std::atomic<bool> failed_{false};
};

SaveWriter gSaveWriter;

bool readFile(const std::string& path, std::vector<uint8_t>& out)
{
    out.clear();
    FILE* file = std::fopen(path.c_str(), "rb");
    if (!file) return false;
    std::fseek(file, 0, SEEK_END);
    const long size = std::ftell(file);
    std::fseek(file, 0, SEEK_SET);
    if (size < 0 || size > (256L << 20)) {
        std::fclose(file);
        return false;
    }
    out.resize(static_cast<size_t>(size));
    const size_t read = size > 0 ? std::fread(out.data(), 1, out.size(), file) : 0;
    std::fclose(file);
    return read == out.size();
}

// ---------------------------------------------------------------- states
// A Retra DS state: this header, then the core's own state. The header says
// which core and which cart made it, so a state from another game or the
// other core is refused before it touches the machine. Older Retra versions
// wrote melonDS's raw state ("MELN..."): melonDS still loads those, and puts
// the machine back as it was when one does not fit.

constexpr uint32_t STATE_MAGIC = 0x53444E52u;  // "RNDS"
constexpr uint16_t STATE_VERSION = 1;
constexpr uint32_t MELONDS_RAW_MAGIC = 0x4E4C454Du;  // "MELN"

struct StateHeader {
    uint32_t magic;
    uint16_t version;
    uint16_t core;
    uint32_t gameCode;
    uint32_t headerCrc;
    uint32_t payloadSize;
    uint32_t reserved;
};
static_assert(sizeof(StateHeader) == 24, "state header layout");

// ---------------------------------------------------------------- rewind
// RAM ring of whole-machine states, one a second of gameplay, into recycled
// buffers. A snapshot is taken on the emulation thread between two frames, so
// its cost is part of that frame: the cores write it straight into a recycled
// buffer, and melonDS leaves out the main RAM a DS cannot address (about 5 MiB
// instead of 17.5 MiB, which also lets the budget below hold all 16 seconds).

constexpr int64_t REWIND_INTERVAL_MS = 1000;
constexpr int64_t REWIND_MAX_AGE_MS = 16'500;
constexpr int64_t REWIND_MAX_FRAME_GAP_MS = 100;
// 17 compact melonDS snapshots (about 7.5 MiB each) for the full 16 seconds.
// Less than the ring took before, with its 17.5 MiB states, the extra copy
// buffer and two spares.
constexpr size_t REWIND_MAX_BYTES = 128u * 1024u * 1024u;

struct RewindSnapshot {
    int64_t timelineMs = 0;
    std::vector<uint8_t> state;   // the buffer; its size counts against REWIND_MAX_BYTES
    size_t length = 0;            // bytes of it the snapshot uses
};
std::deque<RewindSnapshot> gRewind;
std::vector<std::vector<uint8_t>> gRewindSpare;
size_t gRewindBytes = 0;
int64_t gRewindTimelineMs = 0;
int64_t gRewindLastCaptureMs = -1;
std::chrono::steady_clock::time_point gRewindLastWall{};

void recycleRewindBuffer(std::vector<uint8_t>&& buffer)
{
    if (buffer.capacity() == 0 || gRewindSpare.size() >= 2) return;
    gRewindSpare.emplace_back(std::move(buffer));
}

void dropOldestRewind()
{
    gRewindBytes -= gRewind.front().state.size();
    recycleRewindBuffer(std::move(gRewind.front().state));
    gRewind.pop_front();
}

// ---------------------------------------------------------------- session

struct Session {
    std::unique_ptr<Backend> core;
    std::string romPath;
    std::string savePath;
    Composition composition;
    bool touching = false;
    uint16_t touchX = 0, touchY = 0;
    bool lidClosed = false;
    bool micBlowing = false;
    // The battery save the game last wrote is queued for the writer.
    int framesSinceSaveAttempt = 0;
    std::vector<Cheat> cheats;
    std::vector<int16_t> audio;   // one frame's samples on their way to the ring
};

std::unique_ptr<Session> gSession;
std::atomic<bool> gActive{false};
std::atomic<int> gRunningCore{-1};
std::atomic<bool> gLastOnSurface{false};
std::atomic<bool> gDropCoreAudio{false};
std::optional<gl::Scope> gSliceGl;

thread_local bool profileFrames = false;
thread_local FrameTiming frameTiming;
std::atomic<int64_t> gLastRewindCaptureNs{0};

class StageTimer {
public:
    explicit StageTimer(TimingStage* stage) : stage_(stage)
    {
        if (stage_) start_ = std::chrono::steady_clock::now();
    }

    ~StageTimer()
    {
        if (!stage_) return;
        const int64_t ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start_).count();
        stage_->totalNs += ns;
        stage_->worstNs = std::max(stage_->worstNs, ns);
        ++stage_->samples;
    }

private:
    TimingStage* stage_;
    std::chrono::steady_clock::time_point start_;
};

void applyComposition(Session& s)
{
    const int scale = s.core->usesGl() ? s.core->renderScale() : 1;
    s.composition = composeFor(gLayout, gSwap, gGap, scale);
    const gl::Rect& touchRect = s.composition.bottom;
    gTouchRectX.store(touchRect.x, std::memory_order_relaxed);
    gTouchRectY.store(touchRect.y, std::memory_order_relaxed);
    gTouchRectW.store(touchRect.w, std::memory_order_relaxed);
    gTouchRectH.store(touchRect.h, std::memory_order_relaxed);
    gTouchEnabled.store(true, std::memory_order_release);
}

void selectRenderScale(Session& s)
{
    if (s.core->id() != CORE_MELONDS) return;
    s.core->setRenderScale(fittingScale(gRenderScale, gLayout, gSwap, gGap));
}

// Emulation thread, before each frame: the latest touch from the UI thread.
void takeTouch(Session& s)
{
    const uint32_t state = gTouchState.load(std::memory_order_acquire);
    const uint32_t press = gTouchPress.exchange(0, std::memory_order_acq_rel);
    const uint32_t use = (state & TOUCH_DOWN) ? state : press;
    s.touching = (use & TOUCH_DOWN) != 0;
    if (s.touching) {
        s.touchX = static_cast<uint16_t>((use >> 12) & 0xFFFu);
        s.touchY = static_cast<uint16_t>(use & 0xFFFu);
    }
}

void collectAudio(Session& s)
{
    if (s.audio.empty()) s.audio.resize(8192 * 2);
    for (;;) {
        const int frames = s.core->takeAudio(s.audio.data(), static_cast<int>(s.audio.size() / 2));
        if (frames <= 0) break;
        ringPush(s.audio.data(), static_cast<size_t>(frames));
        if (frames < static_cast<int>(s.audio.size() / 2)) break;
    }
}

void applyAudioRequests(Session& s)
{
    if (gDropCoreAudio.exchange(false, std::memory_order_acq_rel)) s.core->dropAudio();
    const unsigned wanted = gWantedRate.load(std::memory_order_acquire);
    if (wanted >= 8000 && wanted != gAppliedRate.load(std::memory_order_relaxed)) {
        s.core->setOutputRate(wanted);
        gAppliedRate.store(wanted, std::memory_order_release);
        gAudioFlush.fetch_add(1, std::memory_order_acq_rel);
        LOGI("Audio output rate %u Hz", wanted);
    }
}

void queueSave(Session& s)
{
    std::vector<uint8_t> data = s.core->saveData();
    s.core->markSaveClean();
    s.framesSinceSaveAttempt = 0;
    gSaveWriter.clearFailed();
    if (s.savePath.empty() || data.empty()) return;
    gSaveWriter.submit(s.savePath, std::move(data));
}

void checkSave(Session& s)
{
    if (s.framesSinceSaveAttempt < (1 << 20)) ++s.framesSinceSaveAttempt;
    if (s.core->saveDirty()) {
        if (s.core->framesSinceSaveWrite() >= SAVE_QUIET_FRAMES) queueSave(s);
    } else if (gSaveWriter.failed() && s.framesSinceSaveAttempt >= SAVE_RETRY_FRAMES) {
        queueSave(s);
    }
}

void captureRewind(Session& s)
{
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

    while (!gRewind.empty() && gRewindTimelineMs - gRewind.front().timelineMs > REWIND_MAX_AGE_MS) dropOldestRewind();

    std::vector<uint8_t> bytes;
    if (!gRewindSpare.empty()) {
        bytes = std::move(gRewindSpare.back());
        gRewindSpare.pop_back();
    }
    // steady_clock is CLOCK_MONOTONIC on Android, the clock of System.nanoTime.
    gLastRewindCaptureNs.store(std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count(), std::memory_order_relaxed);
    StageTimer timer(profileFrames ? &frameTiming.rewind : nullptr);
    size_t length = 0;
    if (!s.core->saveRewind(bytes, length) || length == 0 || bytes.size() > REWIND_MAX_BYTES / 4) {
        recycleRewindBuffer(std::move(bytes));
        return;
    }
    gRewindBytes += bytes.size();
    gRewind.push_back({gRewindTimelineMs, std::move(bytes), length});
    while (gRewind.size() > 1 && gRewindBytes > REWIND_MAX_BYTES) dropOldestRewind();
}

void afterStateChange(Session& s)
{
    s.touching = false;
    gTouchPress.store(0, std::memory_order_relaxed);
    gDropCoreAudio.store(false, std::memory_order_relaxed);
    s.core->dropAudio();
    gAudioFlush.fetch_add(1, std::memory_order_acq_rel);
}

// Loads a core state (or a rewind snapshot) while keeping the battery save
// the player has now.
bool loadKeepingSave(Session& s, const uint8_t* data, size_t size, bool rewind = false)
{
    std::vector<uint8_t> save = s.core->saveData();
    const bool dirty = s.core->saveDirty();
    if (!(rewind ? s.core->loadRewind(data, size) : s.core->loadState(data, size))) return false;
    if (!save.empty()) s.core->restoreSave(save);
    if (dirty) queueSave(s);
    else s.core->markSaveClean();
    afterStateChange(s);
    return true;
}

bool parseFlag(const std::string& value) { return value == "1" || value == "true" || value == "on" || value == "yes"; }

int parseInt(const std::string& value, int fallback)
{
    try {
        return std::stoi(value);
    } catch (...) {
        return fallback;
    }
}

std::unique_ptr<Backend> makeCore(int core) { return core == CORE_DSPERATE ? makeDSperate() : makeMelonDS(); }

int preferredCore()
{
    if (gCoreChoice == CHOICE_DSPERATE && dsperateBuilt()) return CORE_DSPERATE;
    if (gCoreChoice == CHOICE_MELONDS && melonDSBuilt()) return CORE_MELONDS;
    // Automatic: DSperate, whose speed is the most accurate; melonDS where
    // this build has no DSperate.
    return dsperateBuilt() ? CORE_DSPERATE : CORE_MELONDS;
}

} // namespace

// ================================================================ API

bool available() { return melonDSBuilt() || dsperateBuilt(); }
int builtCores() { return (melonDSBuilt() ? 1 : 0) | (dsperateBuilt() ? 2 : 0); }

bool isDsRomPath(const char* path)
{
    if (!path) return false;
    const char* dot = std::strrchr(path, '.');
    if (!dot) return false;
    std::string ext(dot + 1);
    for (char& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return ext == "nds" || ext == "dsi" || ext == "srl";
}

bool active() { return gActive.load(std::memory_order_acquire); }
int runningCore() { return gRunningCore.load(std::memory_order_acquire); }

void setLocalDirectory(const std::string& path) { setMelonLocalDirectory(path); }

bool load(const char* romPath, const char* savePath, unsigned audioRate)
{
    shutdown();
    if (!romPath || !available()) return false;

    auto session = std::make_unique<Session>();
    session->romPath = romPath;
    session->savePath = savePath ? savePath : "";
    std::vector<uint8_t> save;
    if (!session->savePath.empty()) readFile(session->savePath, save);

    LoadOptions options;
    options.sampleRate = audioRate ? audioRate : 48000u;
    options.jit = gJit;
    options.fastMemory = gFastMemory;
    options.threaded3D = gThreaded3D;
    options.interpolation = gInterpolation;
    options.cpuBoost = gCpuBoost;

    // The chosen core first; the other one when it cannot run this cart.
    const int first = preferredCore();
    for (int attempt = 0; attempt < 2 && !session->core; ++attempt) {
        const int id = attempt == 0 ? first : (first == CORE_MELONDS ? CORE_DSPERATE : CORE_MELONDS);
        if (id == CORE_MELONDS ? !melonDSBuilt() : !dsperateBuilt()) continue;
        std::unique_ptr<Backend> core = makeCore(id);
        if (!core) continue;
        std::vector<uint8_t> copy = save;
        if (core->load(session->romPath, std::move(copy), options)) {
            session->core = std::move(core);
            if (attempt) LOGW("The %s core could not run this game; using %s", id == CORE_MELONDS ? "DSperate" : "melonDS",
                              id == CORE_MELONDS ? "melonDS" : "DSperate");
        }
    }
    if (!session->core) return false;

    Session& s = *session;
    selectRenderScale(s);
    applyComposition(s);
    clearRewind();
    releaseTouch();
    gTouchPress.store(0, std::memory_order_relaxed);
    gDropCoreAudio.store(false, std::memory_order_relaxed);
    gAppliedRate.store(options.sampleRate, std::memory_order_release);
    gWantedRate.store(options.sampleRate, std::memory_order_release);
    gAudioFlush.fetch_add(1, std::memory_order_acq_rel);
    gRingOverflow.store(false, std::memory_order_relaxed);
    gLastOnSurface.store(false, std::memory_order_relaxed);
    gRunningCore.store(s.core->id(), std::memory_order_release);
    gSession = std::move(session);
    gAudioActive.store(true, std::memory_order_release);
    gActive.store(true, std::memory_order_release);
    return true;
}

void shutdown()
{
    if (!gSession) return;
    Session& s = *gSession;
    gActive.store(false, std::memory_order_release);
    gAudioActive.store(false, std::memory_order_release);
    gTouchEnabled.store(false, std::memory_order_release);
    gSliceGl.reset();
    releaseTouch();
    clearRewind();
    {
        std::optional<gl::Scope> scope;
        if (s.core->usesGl()) scope.emplace();
        // A game closed while writing its save gets a moment to finish, so the
        // file never holds half of a save.
        if (s.core->saveDirty()) {
            FrameInput in;
            in.keys = 0;
            in.draw = false;
            in.drawNext = false;
            for (int i = 0; i < SAVE_FINISH_FRAMES && s.core->framesSinceSaveWrite() < SAVE_QUIET_FRAMES; ++i) {
                s.core->runFrame(in);
                s.core->dropAudio();
            }
            queueSave(s);
        }
    }
    gSaveWriter.flush();
    gSession->core.reset();   // melonDS ends its GL renderer itself
    gSession.reset();
    gRunningCore.store(-1, std::memory_order_release);
    gAudioFlush.fetch_add(1, std::memory_order_acq_rel);
}

bool reset()
{
    if (!active()) return false;
    Session& s = *gSession;
    if (s.core->saveDirty()) queueSave(s);
    gSaveWriter.flush();
    s.core->reset();
    s.core->setCheats(s.cheats);
    afterStateChange(s);
    clearRewind();
    return true;
}

void beginSlice()
{
    if (active() && gSession->core->usesGl() && !gSliceGl) gSliceGl.emplace();
}

void endSlice() { gSliceGl.reset(); }

void startFrameTiming()
{
    frameTiming = {};
    profileFrames = true;
}

int64_t lastRewindCaptureNs() { return gLastRewindCaptureNs.load(std::memory_order_relaxed); }

FrameTiming drainFrameTiming()
{
    const FrameTiming result = frameTiming;
    frameTiming = {};
    return result;
}

FrameResult runFrame(uint32_t keys, bool draw, bool drawNext, int32_t* pixels)
{
    if (!active()) return FRAME_NONE;
    Session& s = *gSession;
    Backend& core = *s.core;
    std::optional<gl::Scope> scope;
    if (core.usesGl() && !gSliceGl) scope.emplace();

    applyAudioRequests(s);
    takeTouch(s);
    FrameInput in;
    in.keys = keys & KEY_MASK_ALL;
    in.touching = s.touching;
    in.touchX = s.touchX;
    in.touchY = s.touchY;
    in.lidClosed = s.lidClosed;
    in.micBlow = s.micBlowing;
    in.draw = draw;
    in.drawNext = drawNext;
    {
        StageTimer timer(profileFrames ? &frameTiming.core : nullptr);
        core.runFrame(in);
    }
    collectAudio(s);
    checkSave(s);
    captureRewind(s);

    if (!draw || !core.frameDrawn()) return FRAME_NONE;
    StageTimer timer(profileFrames ? &frameTiming.video : nullptr);
    const Composition& c = s.composition;
    if (core.usesGl()) {
        if (core.presentGpu(toLayout(c))) {
            gLastOnSurface.store(true, std::memory_order_release);
            return FRAME_SURFACE;
        }
        if (!pixels || !core.readbackGpu(toLayout(c), reinterpret_cast<uint32_t*>(pixels))) return FRAME_NONE;
        gLastOnSurface.store(false, std::memory_order_release);
        return FRAME_PIXELS;
    }
    if (!pixels) return FRAME_NONE;
    auto* out = reinterpret_cast<uint32_t*>(pixels);
    if (c.top.w == 0 || c.bottom.w == 0 || gGap > 0 || gLayout == LAYOUT_HYBRID) {
        std::fill(out, out + static_cast<size_t>(c.width) * c.height, 0xFF000000u);
    }
    blit(core.screen(0), c.top, out, c.width);
    blit(core.screen(1), c.bottom, out, c.width);
    gLastOnSurface.store(false, std::memory_order_release);
    return FRAME_PIXELS;
}

bool lastFrameOnSurface() { return gLastOnSurface.load(std::memory_order_acquire); }

bool captureFrame(int32_t* pixels)
{
    if (!active() || !pixels) return false;
    Session& s = *gSession;
    const Composition& c = s.composition;
    auto* out = reinterpret_cast<uint32_t*>(pixels);
    if (s.core->usesGl()) {
        gl::Scope scope;
        return scope.ok() && s.core->readbackGpu(toLayout(c), out);
    }
    std::fill(out, out + static_cast<size_t>(c.width) * c.height, 0xFF000000u);
    blit(s.core->screen(0), c.top, out, c.width);
    blit(s.core->screen(1), c.bottom, out, c.width);
    return true;
}

unsigned frameWidth()
{
    return static_cast<unsigned>(active() ? gSession->composition.width : composeAtNative(gLayout, gSwap, gGap).width);
}

unsigned frameHeight()
{
    return static_cast<unsigned>(active() ? gSession->composition.height : composeAtNative(gLayout, gSwap, gGap).height);
}

int renderScale() { return active() && gSession->core->usesGl() ? gSession->core->renderScale() : 1; }

bool touch(float frameX, float frameY, bool down)
{
    if (!gTouchEnabled.load(std::memory_order_acquire)) return false;
    if (!down) {
        releaseTouch();
        return false;
    }
    const gl::Rect r{gTouchRectX.load(std::memory_order_relaxed), gTouchRectY.load(std::memory_order_relaxed),
                     gTouchRectW.load(std::memory_order_relaxed), gTouchRectH.load(std::memory_order_relaxed)};
    if (r.w <= 0 || r.h <= 0) return false;
    // A drag that started on the touch screen keeps tracking at the edge.
    if (!contains(r, frameX, frameY) && !gTouchDragging.load(std::memory_order_relaxed)) return false;
    float x = (frameX - r.x) * SCREEN_W / static_cast<float>(r.w);
    float y = (frameY - r.y) * SCREEN_H / static_cast<float>(r.h);
    x = std::clamp(x, 0.0f, static_cast<float>(SCREEN_W - 1));
    y = std::clamp(y, 0.0f, static_cast<float>(SCREEN_H - 1));
    const uint32_t packed = TOUCH_DOWN | (static_cast<uint32_t>(x) << 12) | static_cast<uint32_t>(y);
    const uint32_t previous = gTouchState.exchange(packed, std::memory_order_acq_rel);
    if (!(previous & TOUCH_DOWN)) gTouchPress.store(packed, std::memory_order_release);
    gTouchDragging.store(true, std::memory_order_relaxed);
    return true;
}

void releaseTouch()
{
    // The emulation thread releases the DS screen at the start of its next
    // frame; a press latched this frame still lands first.
    gTouchState.store(0, std::memory_order_release);
    gTouchDragging.store(false, std::memory_order_relaxed);
}

size_t readAudio(int16_t* output, size_t maxFrames, double speed, unsigned outputRate)
{
    if (!output || maxFrames == 0 || !gAudioActive.load(std::memory_order_acquire)) return 0;
    std::lock_guard<std::mutex> lock(gReaderLock);
    Reader& a = gReader;

    const uint32_t flush = gAudioFlush.load(std::memory_order_acquire);
    if (flush != a.flushSeen || gRingOverflow.exchange(false, std::memory_order_acq_rel)) {
        a.flushSeen = flush;
        resetReader(a);
    }

    // The game is loaded before Android reports its real output clock (often
    // 48 kHz where 44.1 kHz was assumed). Mixing at the wrong rate runs the
    // buffer dry every second or so: ask the emulation thread to follow the
    // output clock, and play nothing until it has.
    if (outputRate >= 8000 && outputRate != gAppliedRate.load(std::memory_order_acquire)) {
        gWantedRate.store(outputRate, std::memory_order_release);
        resetReader(a);
        return 0;
    }

    pullRing(a);
    // When nobody has read for a while (a paused audio writer), keep the
    // newest second and restart the converters from it.
    const size_t limit = static_cast<size_t>(outputRate ? outputRate : 48000u);
    if (stagedFrames(a) > limit) {
        dropStaged(a, stagedFrames(a) - limit);
        a.resampler.reset();
        a.stretch.reset();
        a.engine = ENGINE_NONE;
    }

    // `speed` is game audio consumed per second of playback: the Speed Mode
    // multiplier (or slow motion) times Retra's dynamic rate control, which
    // keeps the Android buffer level steady (within +-0.5%).
    speed = std::clamp(speed, retra_dsp::SincResampler::MIN_RATIO, 16.0 * 1.01);
    // Keep pitch only where it changes anything: rate control alone (1x) is
    // always resampled, which is inaudible at +-0.5%.
    const int engine = gKeepPitch.load(std::memory_order_relaxed) && std::abs(speed - 1.0) > 0.04
        ? ENGINE_STRETCH : ENGINE_RESAMPLE;
    if (engine != a.engine) switchEngine(a, engine, outputRate);

    const int16_t* in = a.stage.data() + a.stageRead;
    const size_t frames = stagedFrames(a);
    size_t drop = 0;
    const size_t produced = engine == ENGINE_STRETCH
        ? a.stretch.process(in, frames, speed, output, maxFrames, &drop)
        : a.resampler.process(in, frames, speed, output, maxFrames, &drop);
    dropStaged(a, drop);
    return produced;
}

void discardAudio()
{
    gDropCoreAudio.store(true, std::memory_order_release);
    gAudioFlush.fetch_add(1, std::memory_order_acq_rel);
}

bool saveState(const char* path)
{
    if (!active() || !path) return false;
    Session& s = *gSession;
    std::vector<uint8_t> payload;
    if (!s.core->saveState(payload) || payload.empty()) return false;
    StateHeader h{};
    h.magic = STATE_MAGIC;
    h.version = STATE_VERSION;
    h.core = static_cast<uint16_t>(s.core->id());
    h.gameCode = s.core->gameCode();
    h.headerCrc = s.core->headerCrc();
    h.payloadSize = static_cast<uint32_t>(payload.size());
    std::vector<uint8_t> file(sizeof(h) + payload.size());
    std::memcpy(file.data(), &h, sizeof(h));
    std::memcpy(file.data() + sizeof(h), payload.data(), payload.size());
    return replaceFile(path, file.data(), file.size());
}

bool loadState(const char* path)
{
    if (!active() || !path) return false;
    Session& s = *gSession;
    std::vector<uint8_t> bytes;
    if (!readFile(path, bytes) || bytes.size() < 16) return false;
    uint32_t magic = 0;
    std::memcpy(&magic, bytes.data(), 4);

    bool loaded = false;
    if (magic == STATE_MAGIC && bytes.size() > sizeof(StateHeader)) {
        StateHeader h{};
        std::memcpy(&h, bytes.data(), sizeof(h));
        if (h.version != STATE_VERSION || h.payloadSize != bytes.size() - sizeof(h)) {
            LOGW("DS state: unknown version or damaged file");
            return false;
        }
        if (h.core != s.core->id()) {
            LOGW("DS state: made by the %s core; this game runs on %s", h.core == CORE_MELONDS ? "melonDS" : "DSperate",
                 s.core->id() == CORE_MELONDS ? "melonDS" : "DSperate");
            return false;
        }
        if (h.gameCode != s.core->gameCode() || h.headerCrc != s.core->headerCrc()) {
            LOGW("DS state: made by another game");
            return false;
        }
        loaded = loadKeepingSave(s, bytes.data() + sizeof(h), h.payloadSize);
    } else if (magic == MELONDS_RAW_MAGIC && s.core->id() == CORE_MELONDS) {
        // An older Retra state (raw melonDS). melonDS checks its own version
        // and puts the machine back when it does not load.
        loaded = loadKeepingSave(s, bytes.data(), bytes.size());
    } else {
        LOGW("DS state: not a state this core can load");
        return false;
    }
    if (loaded) clearRewind();
    return loaded;
}

int rewindAvailableSeconds()
{
    if (!active() || gRewind.empty()) return 0;
    const int64_t ageMs = gRewindTimelineMs - gRewind.front().timelineMs;
    return static_cast<int>(std::clamp<int64_t>(ageMs / 1000, 0, 15));
}

bool rewindBySeconds(int seconds)
{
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
    if (!selected || selected->length == 0) return false;
    Session& s = *gSession;
    std::optional<gl::Scope> scope;
    if (s.core->usesGl() && !gSliceGl) scope.emplace();
    if (!loadKeepingSave(s, selected->state.data(), selected->length, true)) return false;
    // Later snapshots belong to the abandoned timeline.
    clearRewind();
    return true;
}

void clearRewind()
{
    while (!gRewind.empty()) dropOldestRewind();
    gRewindBytes = 0;
    gRewindTimelineMs = 0;
    gRewindLastCaptureMs = -1;
    gRewindLastWall = {};
}

void clearCheats()
{
    if (!active()) return;
    gSession->cheats.clear();
    gSession->core->setCheats(gSession->cheats);
}

bool addCheat(const std::string& name, const std::string& code, bool enabled)
{
    if (!active()) return false;
    // Action Replay DS: pairs of 32-bit hex words ("XXXXXXXX YYYYYYYY"),
    // usually one pair per line. Accepted as pasted from cheat sites: the
    // pair may be written without a space ("94000130FCFF0000"), and lines
    // with no hex code at all ("Press L+R", "[Max money]", "# note") are
    // labels and skipped. A line that mixes a code with other text is still
    // rejected, so a typo never silently drops half of a code.
    std::vector<uint32_t> words;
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
            words.push_back(static_cast<uint32_t>(std::stoul(digits.substr(i, 8), nullptr, 16)));
        }
        if (lineEnd == code.size()) break;
    }
    if (words.empty() || (words.size() % 2) != 0) return false;

    Cheat cheat;
    cheat.name = name;
    cheat.enabled = enabled;
    cheat.words = std::move(words);
    gSession->cheats.push_back(std::move(cheat));
    gSession->core->setCheats(gSession->cheats);
    return true;
}

bool setOption(const std::string& key, const std::string& value)
{
    const unsigned oldWidth = frameWidth();
    const unsigned oldHeight = frameHeight();
    bool relayout = false;

    if (key == "retra.ds.layout") {
        gLayout = std::clamp(parseInt(value, LAYOUT_STACKED), 0, static_cast<int>(LAYOUT_HYBRID));
        relayout = true;
    } else if (key == "retra.ds.swap") {
        gSwap = parseFlag(value);
        relayout = true;
    } else if (key == "retra.ds.gap") {
        gGap = std::clamp(parseInt(value, 0), 0, 96);
        relayout = true;
    } else if (key == "retra.ds.resolution") {
        gRenderScale = std::clamp(parseInt(value, 2), 1, MAX_RENDER_SCALE);
        relayout = true;
    } else if (key == "retra.ds.core") {
        // Applies to the next game.
        gCoreChoice = value == "melonds" ? CHOICE_MELONDS : value == "dsperate" ? CHOICE_DSPERATE : CHOICE_AUTO;
        return false;
    } else if (key == "retra.ds.threaded3d") {
        gThreaded3D = parseFlag(value);
        if (active()) gSession->core->setThreaded3D(gThreaded3D);
        return false;
    } else if (key == "retra.ds.jit") {
        gJit = parseFlag(value);  // next game
        return false;
    } else if (key == "retra.ds.fastmem") {
        gFastMemory = parseFlag(value);  // next game
        return false;
    } else if (key == "retra.ds.cpuboost") {
        gCpuBoost = parseFlag(value);
        if (active()) gSession->core->setCpuBoost(gCpuBoost);
        return false;
    } else if (key == "retra.ds.interpolation") {
        gInterpolation = std::clamp(parseInt(value, 0), 0, 4);
        if (active()) gSession->core->setInterpolation(gInterpolation);
        return false;
    } else if (key == "retra.ds.keeppitch") {
        gKeepPitch.store(parseFlag(value), std::memory_order_relaxed);
        return false;
    } else if (key == "retra.ds.lid") {
        if (active()) gSession->lidClosed = parseFlag(value);
        return false;
    } else if (key == "retra.ds.mic") {
        if (active()) gSession->micBlowing = parseFlag(value);
        return false;
    } else if (key == "retra.ds.localDir") {
        setLocalDirectory(value);
        return false;
    }

    if (relayout && active()) {
        Session& s = *gSession;
        gSliceGl.reset();
        selectRenderScale(s);
        applyComposition(s);
        releaseTouch();
    }
    return frameWidth() != oldWidth || frameHeight() != oldHeight;
}

void setSurface(ANativeWindow* window) { gl::setWindow(window); }
void setSurfaceEnabled(bool enabled) { gl::setWindowEnabled(enabled); }

} // namespace retra_nds
