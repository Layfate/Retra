// The DSperate backend: Retra's lightweight DS core for weaker devices
// (third_party/dsperate, GPL-3.0-or-later, https://github.com/beebono/DSperate).
// Its ARMv8 and ARMv7 recompilers and CPU 3D on its own worker threads make it
// the core 32-bit phones run (melonDS has no JIT there). Ported from
// PokeDaisy's pk_nds_dsp.cpp (GPL-3.0-or-later, Lidor Itzhari).

#ifdef RETRA_NDS_DSPERATE
// First, before any standard header: bionic's PAGE_SIZE macro would break
// DSperate's headers, and <cstdlib> must see the aligned_alloc declaration.
#include "dsperate_android.h"
#endif

#include "nds_backend.h"

#ifdef RETRA_NDS_DSPERATE

#include "nds_audio_dsp.h"

#include "core/nds.h"
#include "core/state/state.h"
#if DSPERATE_JIT
#include "core/cpu/jit/jit.h"
#endif

#if __has_include(<frontend/mic_blow.h>)
#include <frontend/mic_blow.h>   // melonDS's recorded "blow" (builds with melonDS)
#define RETRA_HAVE_MIC_BLOW 1
#endif

#include <android/log.h>
#include <sys/system_properties.h>
#include <unistd.h>

#include <algorithm>
#include <cstdlib>
#include <cstring>

#define LOG_TAG "RetraDS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if defined(__ANDROID__) && __ANDROID_API__ < 28
// aligned_alloc is API 28; Retra runs from 26 (free() releases posix_memalign's).
extern "C" __attribute__((visibility("hidden"))) void* aligned_alloc(size_t alignment, size_t size)
{
    void* p = nullptr;
    if (alignment < sizeof(void*)) alignment = sizeof(void*);
    return posix_memalign(&p, alignment, size) == 0 ? p : nullptr;
}
#endif

namespace retra_nds {
namespace {

bool abiTranslated()
{
#if defined(__aarch64__) || defined(__arm__)
    char abi[PROP_VALUE_MAX] = "";
    return __system_property_get("ro.product.cpu.abi", abi) > 0 && std::strncmp(abi, "x86", 3) == 0;
#else
    return false;
#endif
}

class DsperateBackend final : public Backend {
public:
    ~DsperateBackend() override
    {
        detachJit();
        nds_.reset();
    }

    CoreId id() const override { return CORE_DSPERATE; }

    bool load(const std::string& romPath, std::vector<uint8_t>&& save, const LoadOptions& options) override
    {
        // Its fast memory needs 4 KB pages and a real ARM CPU.
        if (sysconf(_SC_PAGESIZE) != 4096 || abiTranslated() || !options.fastMemory) setenv("DS_FASTMEM", "0", 1);
        else unsetenv("DS_FASTMEM");
        romPath_ = romPath;
        useJit_ = options.jit;
        outputRate_ = options.sampleRate ? options.sampleRate : 48000u;
        nds_ = boot();
        if (!nds_) return false;
        if (!save.empty() && !nds_->cart->load_save(save.data(), save.size()).fitted) {
            // A save of another size would be cut or padded and then written
            // back: refuse to start rather than damage it.
            LOGE("DSperate: the save is not this game's save size (%zu bytes); not starting", save.size());
            nds_.reset();
            return false;
        }
        nds_->cart->clear_sram_dirty();
        saveWrites_ = nds_->cart->sram_writes();
        attachJit();
        LOGI("DSperate up: save %zu bytes, %u Hz, JIT %s", nds_->cart->sram().size(), outputRate_, jit_ ? "on" : "off");
        return true;
    }

    void runFrame(const FrameInput& in) override
    {
        if (!nds_) return;
        ds::NDS& n = *nds_;
        const bool skipped = n.gpu.frame_begun() && n.gpu.will_skip_frame();
        const bool draw = in.draw && !skipped;
        const bool drawNext = in.drawNext || (in.draw && !draw);
        n.gpu.set_frame_skip(!drawNext);
        n.io.set_buttons(in.keys & 0xFFFu);
        n.io.set_touch(in.touchX, in.touchY, in.touching);
        if (n.io.lid_closed() != in.lidClosed) n.io.set_lid(in.lidClosed);
        feedMic(n, in.micBlow);
        n.run_frame();
        drawn_ = draw;
        if (draw) {
            toArgb(n.gpu.framebuffer(0), top_);
            toArgb(n.gpu.framebuffer(1), bottom_);
        }
        collectAudio();
        const uint32_t writes = n.cart->sram_writes();
        if (writes != saveWrites_) {
            saveWrites_ = writes;
            framesSinceWrite_ = 0;
        } else if (framesSinceWrite_ < (1 << 20)) {
            ++framesSinceWrite_;
        }
    }

    bool frameDrawn() const override { return drawn_; }
    const uint32_t* screen(int index) const override { return index == 0 ? top_ : bottom_; }

    int takeAudio(int16_t* out, int maxFrames) override
    {
        const int frames = std::min(static_cast<int>(audio_.size() / 2), maxFrames);
        if (frames <= 0) return 0;
        std::memcpy(out, audio_.data(), static_cast<size_t>(frames) * 2 * sizeof(int16_t));
        // Whatever did not fit stays for the next call.
        audio_.erase(audio_.begin(), audio_.begin() + static_cast<std::ptrdiff_t>(frames) * 2);
        return frames;
    }

    void setOutputRate(unsigned rate) override
    {
        if (rate >= 8000) outputRate_ = rate;
        dropAudio();
    }

    void dropAudio() override
    {
        if (nds_) {
            int16_t drop[2048];
            while (nds_->spu.take(drop, 1024) > 0) {}
        }
        in_.clear();
        audio_.clear();
        resampler_.reset();
    }

    bool saveDirty() const override { return nds_ && nds_->cart->sram_dirty(); }
    std::vector<uint8_t> saveData() const override
    {
        if (!nds_) return {};
        const auto& s = nds_->cart->sram();
        return std::vector<uint8_t>(s.begin(), s.end());
    }
    void markSaveClean() override
    {
        if (nds_) nds_->cart->clear_sram_dirty();
    }
    int framesSinceSaveWrite() const override { return framesSinceWrite_; }

    void restoreSave(const std::vector<uint8_t>& save) override
    {
        if (!nds_ || save.empty()) return;
        const bool dirty = nds_->cart->sram_dirty();
        nds_->cart->load_save(save.data(), save.size());
        if (!dirty) nds_->cart->clear_sram_dirty();
        saveWrites_ = nds_->cart->sram_writes();
    }

    bool saveState(std::vector<uint8_t>& out) override
    {
        if (!nds_) return false;
        ds::state::Writer w;
        std::string err;
        if (!nds_->save_state(w, err)) {
            LOGE("DSperate: savestate failed: %s", err.c_str());
            return false;
        }
        out = std::move(w.data());
        return true;
    }

    bool saveRewind(std::vector<uint8_t>& buffer, size_t& length) override
    {
        if (!nds_) return false;
        // The writer appends into the recycled buffer's memory: a fresh vector
        // a second would page-fault several MiB in on the emulation thread.
        ds::state::Writer w;
        buffer.clear();
        w.data().swap(buffer);
        std::string err;
        const bool ok = nds_->save_state(w, err);
        buffer.swap(w.data());
        if (!ok) {
            LOGE("DSperate: savestate failed: %s", err.c_str());
            return false;
        }
        length = buffer.size();
        return length > 0;
    }

    bool loadState(const uint8_t* data, size_t size) override
    {
        if (!nds_ || !data || !size) return false;
        // A failed load leaves a machine unusable, so it loads into a fresh one
        // that replaces the running machine only when it worked.
        auto next = boot();
        if (!next) return false;
        ds::state::Reader r(data, size);
        std::string err;
        if (!next->load_state(r, err)) {
            LOGE("DSperate: loadstate failed: %s", err.c_str());
            return false;
        }
        next->io.start_rtc_clock();   // the device's time again, not the state's
        detachJit();
        nds_ = std::move(next);
        applyCheats();
        attachJit();
        dropAudio();
        saveWrites_ = nds_->cart->sram_writes();
        return true;
    }

    void setCheats(const std::vector<Cheat>& cheats) override
    {
        cheats_.clear();
        for (const Cheat& c : cheats) {
            ds::cheat::Code code;
            code.name = c.name;
            code.enabled = c.enabled;
            code.words.assign(c.words.begin(), c.words.end());
            cheats_.push_back(std::move(code));
        }
        applyCheats();
    }

    void reset() override
    {
        if (!nds_) return;
        // A fresh boot of the same cart, keeping the battery save.
        const std::vector<uint8_t> save = saveData();
        const bool dirty = saveDirty();
        auto next = boot();
        if (!next) return;
        if (!save.empty()) next->cart->load_save(save.data(), save.size());
        if (!dirty) next->cart->clear_sram_dirty();
        detachJit();
        nds_ = std::move(next);
        applyCheats();
        attachJit();
        dropAudio();
        saveWrites_ = nds_->cart->sram_writes();
    }

    uint32_t gameCode() const override { return nds_ ? nds_->cart->header().game_code_u32() : 0; }
    uint32_t headerCrc() const override { return nds_ ? nds_->cart->header().header_crc16 : 0; }

private:
    std::unique_ptr<ds::NDS> boot()
    {
        auto nds = std::make_unique<ds::NDS>();
        std::string err;
        if (!nds->load_bios("", "", "", {}, &err)) {
            LOGE("DSperate: no BIOS (%s)", err.c_str());
            return nullptr;
        }
        if (!nds->load_rom(romPath_)) {
            LOGE("DSperate: cannot load the ROM (%s)", nds->rom_error.c_str());
            return nullptr;
        }
        nds->setup_direct_boot();
        nds->io.start_rtc_clock();   // the device's clock (day / night, berries)
        return nds;
    }

    void attachJit()
    {
        jit_ = false;
#if DSPERATE_JIT
        if (useJit_ && nds_) {
            jit_ = ds::jit::attach(*nds_, true, true);
            if (!jit_) LOGE("DSperate: the recompiler did not attach; interpreting");
        }
#endif
    }

    void detachJit()
    {
#if DSPERATE_JIT
        if (jit_ && nds_) ds::jit::detach(*nds_);
#endif
        jit_ = false;
    }

    void applyCheats()
    {
        if (!nds_) return;
        nds_->cheats.codes = cheats_;
        nds_->cheats.forget_writes();
    }

    static void toArgb(const uint32_t* src, uint32_t* dst)
    {
        for (int i = 0; i < SCREEN_PIXELS; ++i) dst[i] = 0xFF000000u | (src[i] & 0x00FFFFFFu);
    }

    void feedMic(ds::NDS& n, bool blow)
    {
        if (!blow) {
            if (micActive_) n.io.set_mic(nullptr, 0);
            micActive_ = false;
            micPosition_ = 0;
            return;
        }
        constexpr size_t frame = 735;   // one frame at 44.1 kHz
        mic_.resize(frame);
#ifdef RETRA_HAVE_MIC_BLOW
        // melonDS's recorded "blow into the mic" sample, looped.
        constexpr size_t sampleCount = sizeof(mic_blow) / sizeof(mic_blow[0]);
        for (size_t i = 0; i < frame; ++i) {
            mic_[i] = mic_blow[micPosition_];
            micPosition_ = (micPosition_ + 1) % sampleCount;
        }
#else
        // 32-bit builds have no melonDS: loud noise, which is what games
        // listen for when they ask the player to blow.
        for (size_t i = 0; i < frame; ++i) {
            micNoise_ = micNoise_ * 1664525u + 1013904223u;
            mic_[i] = static_cast<int16_t>(static_cast<int32_t>(micNoise_ >> 16) - 32768) / 2;
        }
#endif
        n.io.set_mic(mic_.data(), mic_.size());
        micActive_ = true;
    }

    // The SPU mixes at about 32.7 kHz; Retra's sinc resampler takes it to the
    // output rate (DSperate's frontends use linear interpolation).
    void collectAudio()
    {
        int16_t chunk[2048];
        size_t got;
        while ((got = nds_->spu.take(chunk, 1024)) > 0) in_.insert(in_.end(), chunk, chunk + got * 2);
        const size_t frames = in_.size() / 2;
        if (!frames) return;
        const double ratio = nds_->spu.output_rate_hz() / static_cast<double>(outputRate_);
        const size_t room = static_cast<size_t>(frames / ratio) + 64;
        const size_t old = audio_.size();
        audio_.resize(old + room * 2);
        size_t drop = 0;
        const size_t produced = resampler_.process(in_.data(), frames, ratio, audio_.data() + old, room, &drop);
        audio_.resize(old + produced * 2);
        if (drop) in_.erase(in_.begin(), in_.begin() + static_cast<std::ptrdiff_t>(std::min(drop, frames) * 2));
    }

    std::unique_ptr<ds::NDS> nds_;
    std::string romPath_;
    bool useJit_ = true;
    bool jit_ = false;
    uint32_t saveWrites_ = 0;
    int framesSinceWrite_ = 1 << 20;
    uint32_t top_[SCREEN_PIXELS]{};
    uint32_t bottom_[SCREEN_PIXELS]{};
    bool drawn_ = true;
    unsigned outputRate_ = 48000;
    std::vector<int16_t> in_;
    std::vector<int16_t> audio_;
    retra_dsp::SincResampler resampler_;
    std::vector<ds::cheat::Code> cheats_;
    std::vector<int16_t> mic_;
    size_t micPosition_ = 0;
    uint32_t micNoise_ = 0x2545F491u;
    bool micActive_ = false;
};

} // namespace

std::unique_ptr<Backend> makeDSperate() { return std::make_unique<DsperateBackend>(); }
bool dsperateBuilt() { return true; }

} // namespace retra_nds

#else

namespace retra_nds {
std::unique_ptr<Backend> makeDSperate() { return nullptr; }
bool dsperateBuilt() { return false; }
} // namespace retra_nds

#endif
