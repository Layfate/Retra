// Retra's Nintendo DS cores behind one interface. retra_nds.cpp owns the
// session (layout, touch, audio, rewind, cheats, state files) and drives one
// Backend at a time:
//
//   DSperate (nds_dsperate.cpp) - the default core: the most accurate speed
//                                 (ARMv7 and ARMv8 JIT, software 3D on its own
//                                 worker threads). Also what 32-bit phones run.
//   melonDS  (nds_melonds.cpp)  - the HD core: ARM64 JIT with fast memory,
//                                 threaded software 3D or the OpenGL ES 3
//                                 renderer at 2x+, frame skip for hidden frames.
//
// Both read and write the same battery save file. Save states are each core's
// own: Kotlin boots the core a state names before loading it (DsController.kt).
//
// The design follows PokeDaisy's DS cores (https://pokedaisy.com,
// GPL-3.0-or-later; see THIRD_PARTY_NOTICES.md). Every call is made with
// native-lib's coreMutex held, on whatever thread holds it.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "nds_gl.h"

namespace retra_nds {

constexpr int SCREEN_W = 256;
constexpr int SCREEN_H = 192;
constexpr int SCREEN_PIXELS = SCREEN_W * SCREEN_H;

enum CoreId : int {
    CORE_MELONDS = 0,
    CORE_DSPERATE = 1,
};

// One cheat: Action Replay DS words (pairs of 32-bit values).
struct Cheat {
    std::string name;
    bool enabled = true;
    std::vector<uint32_t> words;
};

struct LoadOptions {
    unsigned sampleRate = 48000;
    bool jit = true;
    bool fastMemory = true;
    bool threaded3D = true;
    int interpolation = 0;  // melonDS AudioInterpolation
    bool cpuBoost = false;  // ARM9 at twice the DS clock (melonDS only)
};

// What one frame needs from the session.
struct FrameInput {
    uint32_t keys = 0;        // Retra bits: 0-9 as the GBA, 10 = X, 11 = Y; 1 = held
    bool touching = false;
    uint16_t touchX = 0;      // DS pixels on the bottom screen
    uint16_t touchY = 0;
    bool lidClosed = false;
    bool micBlow = false;
    // Whether this frame / the next one will be shown. A frame nobody sees is
    // emulated in full (game logic, audio, timing) but its 2D and 3D are not
    // drawn, unless the game captures the screen (melonDS's display capture).
    bool draw = true;
    bool drawNext = true;
};

class Backend {
public:
    virtual ~Backend() = default;

    virtual CoreId id() const = 0;
    // Boots the ROM at [romPath] with the battery save (may be empty): FreeBIOS
    // and a generated firmware, so no BIOS or firmware dumps are needed.
    // Returns false when the core cannot run this cart.
    virtual bool load(const std::string& romPath, std::vector<uint8_t>&& save, const LoadOptions& options) = 0;
    // Called with the GL context current when the backend renders on the GPU.
    virtual void runFrame(const FrameInput& input) = 0;
    // The last frame drew its picture (a skipped frame keeps the previous one).
    virtual bool frameDrawn() const = 0;
    // Both screens of the last drawn frame at 1x as 0xFFRRGGBB (Android
    // ARGB_8888 ints). Software rendering only; the GPU path composes itself.
    virtual const uint32_t* screen(int index) const = 0;

    // Audio the last frame made, interleaved stereo at the output rate.
    virtual int takeAudio(int16_t* out, int maxFrames) = 0;
    virtual void setOutputRate(unsigned rate) = 0;
    virtual void dropAudio() = 0;
    virtual void setInterpolation(int) {}

    // Battery save: the bytes the game has written so far, and whether there
    // are writes the file does not have yet. markSaveClean() after writing.
    virtual bool saveDirty() const = 0;
    virtual std::vector<uint8_t> saveData() const = 0;
    virtual void markSaveClean() = 0;
    // Frames since the game last wrote its save (writes come a sector at a time).
    virtual int framesSinceSaveWrite() const = 0;
    // Replaces the save memory without touching the file (state loads keep the
    // save the player has, so a state never rolls an in-game save back).
    virtual void restoreSave(const std::vector<uint8_t>& save) = 0;

    virtual bool saveState(std::vector<uint8_t>& out) = 0;
    virtual bool loadState(const uint8_t* data, size_t size) = 0;

    // Rewind snapshots, taken once a second on the emulation thread, so their
    // cost lands in a frame: written into [buffer] (recycled from older
    // snapshots, grown only when too small), [length] bytes of it used. Only
    // loadRewind() reads one back. melonDS leaves out the main RAM a DS cannot
    // address, a snapshot a third the size of a save state file.
    virtual bool saveRewind(std::vector<uint8_t>& buffer, size_t& length)
    {
        if (!saveState(buffer)) return false;
        length = buffer.size();
        return length > 0;
    }
    virtual bool loadRewind(const uint8_t* data, size_t size) { return loadState(data, size); }

    virtual void setCheats(const std::vector<Cheat>& cheats) = 0;
    virtual void reset() = 0;
    virtual void setThreaded3D(bool) {}
    virtual void setCpuBoost(bool) {}

    // GPU rendering (melonDS only). requested 1 = software.
    virtual int setRenderScale(int requested) { (void) requested; return 1; }
    virtual int renderScale() const { return 1; }
    virtual bool usesGl() const { return false; }
    // GPU rendering, GL scope held: compose the last drawn frame into the
    // game view's window, or read it back as ARGB_8888 ints.
    virtual bool presentGpu(const gl::Layout&) { return false; }
    virtual bool readbackGpu(const gl::Layout&, uint32_t*) { return false; }

    // Identifies the cart in state headers: its header's game code and CRC16.
    virtual uint32_t gameCode() const = 0;
    virtual uint32_t headerCrc() const = 0;
};

std::unique_ptr<Backend> makeMelonDS();
std::unique_ptr<Backend> makeDSperate();
bool melonDSBuilt();
bool dsperateBuilt();

} // namespace retra_nds
