// The melonDS backend (third_party/melonDS 1.1 with PokeDaisy's patches,
// third_party/patches). Ported from PokeDaisy's pk_nds.cpp (GPL-3.0-or-later,
// Lidor Itzhari, https://pokedaisy.com), without its Pokemon companion:
//
//  - the ARM64 JIT with fast memory (the DS's memory mapped where compiled code
//    reaches it directly), off only where melonDS cannot (page sizes it does
//    not support) or under an x86 translator;
//  - NDS::Current as a plain static (no emulated TLS on every slow-path read);
//  - software 3D on melonDS's render thread beside the emulation, or the
//    OpenGL ES 3 renderer (nds_gl.cpp) at 2x and up;
//  - frames nobody sees are not drawn (GPU::SkipDraw), unless the game
//    captures the screen, so fast-forward and catch-up frames cost game logic
//    only;
//  - the optional DS CPU boost (the ARM9 at twice the bus clock).

#include "nds_backend.h"
#include "nds_gl.h"
#include "nds_melonds_host.h"

#ifdef RETRA_NDS_MELONDS

#include <Args.h>
#include <AREngine.h>
#include <GPU.h>
#include <GPU3D_Soft.h>
#include <NDS.h>
#include <NDSCart.h>
#include <RTC.h>
#include <SPU.h>
#include <Savestate.h>

#include <android/log.h>
#include <sys/system_properties.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <new>

#define LOG_TAG "RetraDS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using namespace melonDS;

namespace retra_nds {
namespace {

constexpr long MAX_ROM_BYTES = 512L << 20;
constexpr size_t SCRATCH_START = 12u << 20;
constexpr size_t SCRATCH_MAX = 64u << 20;

// True when this ARM64 code runs translated on an x86 Android (an Intel
// Chromebook, an emulator's ndk_translation): the JIT's deliberate faults for
// fast memory are never seen by the translator, so fast memory stays off.
bool abiTranslated()
{
#if defined(__aarch64__)
    char abi[PROP_VALUE_MAX] = "";
    return __system_property_get("ro.product.cpu.abi", abi) > 0 && std::strncmp(abi, "x86", 3) == 0;
#else
    return false;
#endif
}

inline void toArgb(const u32* src, uint32_t* dst)
{
    // melonDS draws 0x00RRGGBB words: Android ARGB_8888 with the alpha set.
    for (int i = 0; i < SCREEN_PIXELS; ++i) dst[i] = 0xFF000000u | (src[i] & 0x00FFFFFFu);
}

class MelonBackend final : public Backend {
public:
    MelonBackend()
    {
        host_.onSave = &MelonBackend::onSave;
        host_.onStop = &MelonBackend::onStop;
        host_.user = this;
    }

    ~MelonBackend() override
    {
        if (!nds_) return;
        nds_->Stop();
        retra_nds::gl::end(nds_.get());
        nds_.reset();
    }

    CoreId id() const override { return CORE_MELONDS; }

    bool load(const std::string& romPath, std::vector<uint8_t>&& save, const LoadOptions& options) override
    {
        // The whole ROM on the heap, read once into the buffer melonDS owns.
        // Not mmap: ROMs often sit on shared storage behind FUSE, where a page
        // fault mid-frame stalls emulation and a removed card would SIGBUS.
        std::unique_ptr<u8[]> rom;
        u32 romLength = 0;
        if (FILE* f = std::fopen(romPath.c_str(), "rb")) {
            std::fseek(f, 0, SEEK_END);
            const long n = std::ftell(f);
            std::fseek(f, 0, SEEK_SET);
            if (n >= 0x200 && n <= MAX_ROM_BYTES) {
                rom = std::unique_ptr<u8[]>(new (std::nothrow) u8[static_cast<size_t>(n)]);
                if (rom && std::fread(rom.get(), 1, static_cast<size_t>(n), f) == static_cast<size_t>(n)) {
                    romLength = static_cast<u32>(n);
                }
            }
            std::fclose(f);
        }
        if (!romLength) {
            LOGE("melonDS: cannot read the ROM");
            return false;
        }

        cpuBoost_ = options.cpuBoost;
        threaded3D_ = options.threaded3D;

        NDSArgs args{};
        args.Firmware = Firmware(0);  // generated firmware: no dump needed
#ifdef JIT_ENABLED
        if (options.jit) {
            const bool translated = abiTranslated();
            if (translated) LOGI("melonDS: translated ABI, the JIT without fast memory");
            args.JIT = JITArgs{32, true, true, options.fastMemory && !translated};
        } else {
            args.JIT = std::nullopt;
        }
#else
        args.JIT = std::nullopt;
#endif
        // Full 16-bit output: the DS's own 10-bit mix adds hiss to quiet sounds.
        args.BitDepth = AudioBitDepth::_16Bit;
        args.Interpolation = static_cast<AudioInterpolation>(std::clamp(options.interpolation, 0, 4));
        args.OutputSampleRate = static_cast<double>(options.sampleRate ? options.sampleRate : 48000u);

        nds_ = std::make_unique<NDS>(std::move(args), &host_);
        nds_->Reset();

        NDSCart::NDSCartArgs cartArgs{};
        if (!save.empty()) {
            cartArgs.SRAM = std::make_unique<u8[]>(save.size());
            std::memcpy(cartArgs.SRAM.get(), save.data(), save.size());
            cartArgs.SRAMLength = static_cast<u32>(save.size());
        }
        auto cart = NDSCart::ParseROM(NDSCart::MakeROMBuffer(std::move(rom)), romLength, &host_, std::move(cartArgs));
        if (!cart) {
            LOGE("melonDS: not a DS ROM it can run");
            nds_.reset();
            return false;
        }
        nds_->SetNDSCart(std::move(cart));
        nds_->Reset();
        nds_->SetupDirectBoot("game.nds");
        static_cast<SoftRenderer&>(nds_->GPU.GetRenderer3D()).SetThreaded(threaded3D_, nds_->GPU);
        setClock();
        setArm9Shift(boostShift());
        nds_->Start();
        audio_.reserve(4096 * 2);
        LOGI("melonDS up: save %u bytes, %u Hz, JIT %s, fast memory %s", nds_->GetNDSSaveLength(),
             options.sampleRate, nds_->IsJITEnabled() ? "on" : "off",
             options.jit && options.fastMemory ? "requested" : "off");
        return true;
    }

    void runFrame(const FrameInput& in) override
    {
        if (!nds_ || stopped_) return;
        NDS& nds = *nds_;
        nds.SetKeyMask(~in.keys & 0xFFFu);  // active-low
        if (in.touching) nds.TouchScreen(in.touchX, in.touchY);
        else nds.ReleaseScreen();
        if (nds.IsLidClosed() != in.lidClosed) nds.SetLidClosed(in.lidClosed);
        host_.micBlow = in.micBlow;
        if (!in.micBlow) host_.micPosition = 0;

        // drawNext is a promise made a frame ahead (this frame's 3D was
        // started, or not, at the last frame's line 215). A frame whose 3D was
        // skipped cannot be shown, so it is skipped too and the next one,
        // drawn whole, is shown in its place.
        const bool draw = in.draw && !nds.GPU.SkippingFrame;
        const bool drawNext = in.drawNext || (in.draw && !draw);
        drawn_ = draw;
        nds.GPU.SkipDraw = !draw;
        nds.GPU.SkipDrawNext = !drawNext;

        nds.RunFrame();

        if (draw && gl::scale() <= 1) {
            const int fb = nds.GPU.FrontBuffer;
            toArgb(nds.GPU.Framebuffer[fb][0].get(), top_);
            toArgb(nds.GPU.Framebuffer[fb][1].get(), bottom_);
        }
        collectAudio();
        if (framesSinceWrite_ < (1 << 20)) ++framesSinceWrite_;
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
        if (nds_ && rate >= 8000) nds_->SPU.SetOutputSampleRate(static_cast<double>(rate));
        audio_.clear();
    }

    void dropAudio() override
    {
        if (nds_) nds_->SPU.DrainOutput();
        audio_.clear();
    }

    void setInterpolation(int type) override
    {
        if (nds_) nds_->SPU.SetInterpolation(static_cast<AudioInterpolation>(std::clamp(type, 0, 4)));
    }

    bool saveDirty() const override { return saveDirty_; }
    std::vector<uint8_t> saveData() const override
    {
        if (!nds_) return {};
        const u8* mem = nds_->GetNDSSave();
        const u32 len = nds_->GetNDSSaveLength();
        return mem && len ? std::vector<uint8_t>(mem, mem + len) : std::vector<uint8_t>{};
    }
    void markSaveClean() override { saveDirty_ = false; }
    int framesSinceSaveWrite() const override { return framesSinceWrite_; }

    void restoreSave(const std::vector<uint8_t>& save) override
    {
        if (!nds_ || save.empty()) return;
        ignoreSaveWrites_ = true;
        u8* mem = nds_->GetNDSSave();
        if (mem && save.size() == nds_->GetNDSSaveLength()) std::memcpy(mem, save.data(), save.size());
        else nds_->SetNDSSave(save.data(), static_cast<u32>(save.size()));
        ignoreSaveWrites_ = false;
    }

    bool saveState(std::vector<uint8_t>& out) override
    {
        if (!nds_) return false;
        gl::Scope scope;
        // Into one reused scratch buffer (rewind takes a state every second):
        // grown and retried when this game's state does not fit.
        if (scratch_.empty()) scratch_.resize(SCRATCH_START);
        for (;;) {
            Savestate st(scratch_.data(), static_cast<u32>(scratch_.size()), true);
            if (st.Error) return false;
            // States are always taken at the DS's own clock.
            setArm9Shift(1);
            const bool taken = nds_->DoSavestate(&st) && !st.Error;
            setArm9Shift(boostShift());
            if (taken) {
                st.Finish();
                out.assign(scratch_.data(), scratch_.data() + st.Length());
                return !st.Error && st.Length() > 0;
            }
            if (scratch_.size() >= SCRATCH_MAX) return false;
            scratch_.resize(scratch_.size() * 2);
        }
    }

    bool loadState(const uint8_t* data, size_t size) override
    {
        if (!nds_ || !data || size < 16) return false;
        gl::Scope scope;
        // A failed load leaves the machine half-written: keep a copy to put back.
        auto backup = std::make_unique<Savestate>(Savestate::DEFAULT_SIZE);
        setArm9Shift(1);
        if (backup->Error || !nds_->DoSavestate(backup.get()) || backup->Error) {
            setArm9Shift(boostShift());
            return false;
        }
        Savestate st(const_cast<uint8_t*>(data), static_cast<u32>(size), false);
        ignoreSaveWrites_ = true;
        bool loaded = !st.Error && nds_->DoSavestate(&st) && !st.Error;
        if (!loaded) {
            backup->Rewind(false);
            nds_->DoSavestate(backup.get());
        }
        ignoreSaveWrites_ = false;
        setArm9Shift(boostShift());
        if (!loaded) return false;
        stopped_ = false;
        nds_->ReleaseScreen();
        nds_->SPU.DrainOutput();
        audio_.clear();
        setClock();
        return true;
    }

    void setCheats(const std::vector<Cheat>& cheats) override
    {
        if (!nds_) return;
        std::vector<ARCode> codes;
        codes.reserve(cheats.size());
        for (const Cheat& c : cheats) {
            ARCode code{};
            code.Parent = nullptr;
            code.Name = c.name;
            code.Enabled = c.enabled;
            code.Code.assign(c.words.begin(), c.words.end());
            codes.push_back(std::move(code));
        }
        nds_->AREngine.Cheats = std::move(codes);
    }

    void reset() override
    {
        if (!nds_) return;
        gl::Scope scope;
        nds_->Reset();
        nds_->SetupDirectBoot("game.nds");
        setClock();
        setArm9Shift(boostShift());
        nds_->Start();
        nds_->SPU.DrainOutput();
        audio_.clear();
        stopped_ = false;
    }

    void setThreaded3D(bool threaded) override
    {
        threaded3D_ = threaded;
        if (!nds_) return;
        Renderer3D& current = nds_->GPU.GetRenderer3D();
        if (!current.Accelerated) static_cast<SoftRenderer&>(current).SetThreaded(threaded, nds_->GPU);
    }

    void setCpuBoost(bool on) override
    {
        if (cpuBoost_ == on) return;
        cpuBoost_ = on;
        if (nds_) setArm9Shift(boostShift());
    }

    int setRenderScale(int requested) override
    {
        if (!nds_) return 1;
        return gl::setScale(*nds_, requested, threaded3D_);
    }
    int renderScale() const override { return gl::scale(); }
    bool usesGl() const override { return gl::scale() > 1; }
    bool presentGpu(const gl::Layout& layout) override { return nds_ && gl::present(*nds_, layout); }
    bool readbackGpu(const gl::Layout& layout, uint32_t* out) override
    {
        return nds_ && gl::readback(*nds_, layout, out);
    }

    uint32_t gameCode() const override
    {
        const auto* cart = nds_ ? nds_->NDSCartSlot.GetCart() : nullptr;
        if (!cart) return 0;
        uint32_t code = 0;
        std::memcpy(&code, cart->GetHeader().GameCode, 4);
        return code;
    }

    uint32_t headerCrc() const override
    {
        const auto* cart = nds_ ? nds_->NDSCartSlot.GetCart() : nullptr;
        return cart ? cart->GetHeader().HeaderCRC16 : 0;
    }

    NDS* nds() { return nds_.get(); }

private:
    static void onSave(MelonHost* host, const uint8_t*, uint32_t, uint32_t, uint32_t)
    {
        auto* self = static_cast<MelonBackend*>(host->user);
        if (!self || self->ignoreSaveWrites_) return;
        self->saveDirty_ = true;
        self->framesSinceWrite_ = 0;
    }

    static void onStop(MelonHost* host, int)
    {
        auto* self = static_cast<MelonBackend*>(host->user);
        if (self) self->stopped_ = true;
    }

    void setClock()
    {
        const std::time_t now = std::time(nullptr);
        std::tm t{};
        localtime_r(&now, &t);
        nds_->RTC.SetDateTime(t.tm_year + 1900, t.tm_mon + 1, t.tm_mday, t.tm_hour, t.tm_min, t.tm_sec);
    }

    // DS CPU boost: the ARM9 at 2^shift times the bus clock, switched live the
    // way DSi::Set_SCFG_Clock9 does (timestamps rescaled, memory timings
    // redone, the JIT's blocks dropped).
    void setArm9Shift(u32 shift)
    {
        NDS& n = *nds_;
        if (n.ARM9ClockShift == shift) return;
        n.ARM9Timestamp >>= n.ARM9ClockShift;
        n.ARM9Target >>= n.ARM9ClockShift;
        n.ARM9ClockShift = shift;
        n.ARM9Timestamp <<= shift;
        n.ARM9Target <<= shift;
        n.ARM9.UpdateRegionTimings(0x00000, 0x100000);
#ifdef JIT_ENABLED
        n.JIT.ResetBlockCache();
#endif
    }

    u32 boostShift() const { return cpuBoost_ ? 2 : 1; }

    void collectAudio()
    {
        SPU& spu = nds_->SPU;
        const int available = spu.GetOutputSize();
        if (available <= 0) return;
        const size_t old = audio_.size();
        audio_.resize(old + static_cast<size_t>(available) * 2);
        const int got = spu.ReadOutput(audio_.data() + old, available);
        audio_.resize(old + static_cast<size_t>(std::max(0, got)) * 2);
    }

    MelonHost host_{};
    std::unique_ptr<NDS> nds_;
    uint32_t top_[SCREEN_PIXELS]{};
    uint32_t bottom_[SCREEN_PIXELS]{};
    std::vector<int16_t> audio_;
    std::vector<uint8_t> scratch_;
    bool drawn_ = true;
    bool stopped_ = false;
    bool saveDirty_ = false;
    bool ignoreSaveWrites_ = false;
    int framesSinceWrite_ = 1 << 20;
    bool cpuBoost_ = false;
    bool threaded3D_ = true;
};

} // namespace

std::unique_ptr<Backend> makeMelonDS() { return std::make_unique<MelonBackend>(); }
bool melonDSBuilt() { return true; }

} // namespace retra_nds

#else

namespace retra_nds {
std::unique_ptr<Backend> makeMelonDS() { return nullptr; }
bool melonDSBuilt() { return false; }
} // namespace retra_nds

#endif
