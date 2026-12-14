// Host benchmark of Retra's Nintendo DS session (app/src/main/cpp/nds): the
// real retra_nds.cpp, nds_melonds.cpp and melonDS sources, built for the PC
// with the software renderer (see build.sh). It runs frames back to back the
// way the 1x gameplay loop calls retra_nds::runFrame and reports how long each
// one took, so changes to the frame path can be compared before and after.
//
// What it measures is the CPU side of a frame: the core, the per-frame
// bookkeeping (audio ring, saves) and the once-a-second rewind snapshot. GPU
// presentation and Android scheduling need the phone (tools/ds-benchmark).
//
//   ds_host_bench <rom.nds> [frames=1800] [--label name] [--cpu-boost] [--repeat n=2]
//   ds_host_bench <rom.nds> --verify-rewind [--cpu-boost]
//   ds_host_bench <rom.nds> --speeds [slots=600] [--cpu-boost]
//
// --verify-rewind checks that rewinding restores the machine exactly: after
// rewinding 5, 10 or 15 seconds and running 30 frames, the full save state
// must equal, byte for byte, the one taken 30 frames after that snapshot was
// first captured. A quick-save round trip is checked the same way as control.
//
// --speeds runs every Speed Mode multiplier the way the DS loop does: display
// slots of one DS frame time, each running the frames DsFrameSchedule gives
// it (multiplier/divisor, as whole numbers) in one slice like runTurboSlice
// (every frame emulated, only the last drawn), back to back. It reports what
// a slot costs, the speed this machine could hold on one thread, how many
// slots fit DsSlotFit's budget, and whether reading one slot of audio at that
// speed always finds enough game audio (no gaps at 1.5x or 3x).

#include "retra_nds.h"

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <map>
#include <string>
#include <thread>
#include <vector>

namespace {

using Clock = std::chrono::steady_clock;
// Frames are paced at the DS's 59.83 Hz like the gameplay loop paces them:
// Retra takes a rewind snapshot once a second of wall-clock gameplay.
constexpr auto FRAME_TIME = std::chrono::nanoseconds(16'715'000);

double percentile(std::vector<double> v, double p)
{
    if (v.empty()) return 0;
    std::sort(v.begin(), v.end());
    const double at = p * (v.size() - 1);
    const size_t lo = static_cast<size_t>(at);
    const size_t hi = std::min(lo + 1, v.size() - 1);
    return v[lo] + (v[hi] - v[lo]) * (at - lo);
}

double mean(const std::vector<double>& v)
{
    double s = 0;
    for (double x : v) s += x;
    return v.empty() ? 0 : s / v.size();
}

struct Run {
    std::vector<double> all, plain, capture;   // ms per frame
    double rewindTotalMs = 0, rewindWorstMs = 0;
    long rewindSamples = 0;
    int rewindSeconds = 0;   // history held at the end of the run
};

Run runOnce(const char* rom, int frames, bool cpuBoost)
{
    Run run;
    retra_nds::setOption("retra.ds.resolution", "1");
    retra_nds::setOption("retra.ds.cpuboost", cpuBoost ? "1" : "0");
    retra_nds::setOption("retra.ds.jit", "0");  // no x86 JIT in this build
    if (!retra_nds::load(rom, "", 48000)) {
        std::fprintf(stderr, "could not load %s\n", rom);
        std::exit(1);
    }
    std::vector<int32_t> pixels(static_cast<size_t>(retra_nds::frameWidth()) * retra_nds::frameHeight());
    std::vector<int16_t> audio(4096 * 2);

    // Warm-up: boot, first allocations, the first rewind snapshots.
    auto next = Clock::now();
    for (int i = 0; i < 180; ++i) {
        retra_nds::runFrame(0, true, true, pixels.data());
        retra_nds::readAudio(audio.data(), 4096, 1.0, 48000);
        next += FRAME_TIME;
        std::this_thread::sleep_until(next);
    }
    // RETRA_BENCH_STATE=path: also write a full save state there (to inspect its sections).
    if (const char* statePath = std::getenv("RETRA_BENCH_STATE")) retra_nds::saveState(statePath);
    retra_nds::startFrameTiming();
    int64_t lastCapture = retra_nds::lastRewindCaptureNs();
    for (int i = 0; i < frames; ++i) {
        const auto start = Clock::now();
        retra_nds::runFrame(0, true, true, pixels.data());
        const double ms = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        retra_nds::readAudio(audio.data(), 4096, 1.0, 48000);
        run.all.push_back(ms);
        const int64_t capture = retra_nds::lastRewindCaptureNs();
        (capture != lastCapture ? run.capture : run.plain).push_back(ms);
        lastCapture = capture;
        next += FRAME_TIME;
        if (next < Clock::now()) next = Clock::now();
        std::this_thread::sleep_until(next);
    }
    const retra_nds::FrameTiming t = retra_nds::drainFrameTiming();
    run.rewindTotalMs = t.rewind.totalNs / 1e6;
    run.rewindWorstMs = t.rewind.worstNs / 1e6;
    run.rewindSamples = static_cast<long>(t.rewind.samples);
    run.rewindSeconds = retra_nds::rewindAvailableSeconds();
    retra_nds::shutdown();
    return run;
}

// ---- --verify-rewind

std::string stateBytes(const std::string& path)
{
    std::remove(path.c_str());   // Windows' rename() does not replace a file; Android's does
    if (!retra_nds::saveState(path.c_str())) return {};
    std::ifstream in(path, std::ios::binary);
    return std::string(std::istreambuf_iterator<char>(in), {});
}

// The real-time clock section follows the host's clock, not the emulation:
// blanked before comparing (Retra's 24-byte header, melonDS's 16, then
// sections of a 4-byte tag and a 4-byte length that counts the header).
std::string withoutClock(std::string state)
{
    size_t at = 24 + 16;
    while (at + 8 <= state.size()) {
        uint32_t length = 0;
        std::memcpy(&length, state.data() + at + 4, 4);
        if (length < 8 || at + length > state.size()) break;
        if (!state.compare(at, 4, "RTC.")) std::fill(state.begin() + at + 8, state.begin() + at + length, '\0');
        at += length;
    }
    return state;
}

void loadRom(const char* rom, bool cpuBoost)
{
    retra_nds::setOption("retra.ds.resolution", "1");
    retra_nds::setOption("retra.ds.cpuboost", cpuBoost ? "1" : "0");
    retra_nds::setOption("retra.ds.jit", "0");
    if (!retra_nds::load(rom, "", 48000)) {
        std::fprintf(stderr, "could not load %s\n", rom);
        std::exit(1);
    }
}

int verifyRewind(const char* rom, bool cpuBoost)
{
    constexpr int AFTER = 30;
    const std::string tmp = "verify-state.tmp";
    std::vector<int32_t> pixels(256 * 384 * 16);
    std::vector<int16_t> audio(4096 * 2);
    int failures = 0;
    auto frame = [&](Clock::time_point& next) {
        retra_nds::runFrame(0, true, true, pixels.data());
        retra_nds::readAudio(audio.data(), 4096, 1.0, 48000);
        next += FRAME_TIME;
        if (next < Clock::now()) next = Clock::now();
        std::this_thread::sleep_until(next);
    };

    // Control: a quick save loaded back.
    {
        loadRom(rom, cpuBoost);
        auto next = Clock::now();
        for (int i = 0; i < 120; ++i) frame(next);
        const std::string path = "verify-quick.tmp";
        retra_nds::saveState(path.c_str());
        for (int i = 0; i < AFTER; ++i) frame(next);
        const std::string expected = withoutClock(stateBytes(tmp));
        const bool loaded = retra_nds::loadState(path.c_str());
        for (int i = 0; i < AFTER; ++i) frame(next);
        const std::string got = withoutClock(stateBytes(tmp));
        const bool same = loaded && !expected.empty() && got == expected;
        if (!same && std::getenv("RETRA_VERIFY_DUMP")) {
            std::ofstream("verify-expected.bin", std::ios::binary) << expected;
            std::ofstream("verify-got.bin", std::ios::binary) << got;
        }
        // A save file holds the ARM9 clock in DS units: with the CPU boost on
        // (ARM9 at twice that) its timestamps are rounded, by design.
        std::printf("  quick save round trip: %s\n",
                    same ? "identical" : cpuBoost ? "differs (save files round the boosted ARM9 clock)" : "DIFFERENT");
        failures += same || cpuBoost ? 0 : 1;
        retra_nds::shutdown();
        std::remove(path.c_str());
    }

    for (int seconds : {5, 10, 15}) {
        loadRom(rom, cpuBoost);
        auto next = Clock::now();
        std::map<int, std::string> expected;   // capture frame -> state AFTER frames later
        std::vector<int> captures;
        int64_t last = retra_nds::lastRewindCaptureNs();
        const int frames = 60 * 19;
        for (int i = 0; i < frames + AFTER; ++i) {
            frame(next);
            const int64_t c = retra_nds::lastRewindCaptureNs();
            if (c != last && i < frames) captures.push_back(i);
            last = c;
            for (int at : captures) if (i == at + AFTER) expected[at] = withoutClock(stateBytes(tmp));
        }
        const int held = retra_nds::rewindAvailableSeconds();
        const bool rewound = retra_nds::rewindBySeconds(seconds);
        for (int i = 0; i < AFTER; ++i) frame(next);
        const std::string got = rewound ? withoutClock(stateBytes(tmp)) : std::string();
        int match = -1;
        for (const auto& [at, bytes] : expected) if (!got.empty() && bytes == got) match = at;
        std::printf("  rewind %2d s (held %2d s): %s", seconds, held,
                    !rewound ? "NOT AVAILABLE" : match >= 0 ? "identical" : "DIFFERENT");
        if (match >= 0) std::printf(" to the snapshot of frame %d", match);
        std::printf("\n");
        failures += (rewound && match >= 0) ? 0 : 1;
        retra_nds::shutdown();
    }
    std::remove(tmp.c_str());
    return failures;
}

// ---- --speeds

struct Ratio { int multiplier, divisor; };

Ratio ratioOf(double speed)
{
    // EmulationSpeedPolicy.ratio: twentieths, reduced.
    int steps = std::max(1, static_cast<int>(speed * 20.0 + 0.5));
    int a = steps, b = 20;
    while (b) { const int t = a % b; a = b; b = t; }
    return {steps / a, 20 / a};
}

int benchSpeeds(const char* rom, int slots, bool cpuBoost)
{
    constexpr double SLOT_MS = 16.715141;
    constexpr double BUDGET = 0.75;  // DsSlotFit.BUDGET
    const double speeds[] = {0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 8.0, 16.0};
    retra_nds::setOption("retra.ds.resolution", "1");
    retra_nds::setOption("retra.ds.cpuboost", cpuBoost ? "1" : "0");
    retra_nds::setOption("retra.ds.jit", "0");
    if (!retra_nds::load(rom, "", 48000)) {
        std::fprintf(stderr, "could not load %s\n", rom);
        return 1;
    }
    std::vector<int32_t> pixels(static_cast<size_t>(retra_nds::frameWidth()) * retra_nds::frameHeight());
    std::vector<int16_t> audio(8192 * 2);
    for (int i = 0; i < 180; ++i) {
        retra_nds::runFrame(0, true, true, pixels.data());
        retra_nds::readAudio(audio.data(), 4096, 1.0, 48000);
    }
    std::printf("speeds slots=%d cpu_boost=%d (slot = one DS frame time, %.3f ms)\n", slots, cpuBoost ? 1 : 0, SLOT_MS);
    std::printf("%-6s %-7s %-12s %8s %8s %8s %8s %8s %8s %8s %7s %8s\n", "speed", "ratio", "pattern", "slot ms", "p95",
                "p99", "max", "hidden", "drawn", "can run", "fit", "audio");
    for (double speed : speeds) {
        const Ratio r = ratioOf(speed);
        int phase = std::max(0, r.divisor - r.multiplier);  // DsFrameSchedule.reset
        std::vector<double> slotMs, hiddenMs, drawnMs;
        std::string pattern;
        long frames = 0;
        double busyMs = 0, audioWanted = 0, audioCarry = 0;
        double audioGot = 0;
        retra_nds::discardAudio();
        for (int slot = 0; slot < slots; ++slot) {
            phase += r.multiplier;
            const int n = std::min(16, phase / r.divisor);
            phase -= (phase / r.divisor) * r.divisor;
            if (slot < 4) pattern += (slot ? "," : "") + std::to_string(n);
            const auto start = Clock::now();
            if (n > 0) {
                retra_nds::beginSlice();
                for (int i = 0; i < n; ++i) {
                    const auto f = Clock::now();
                    const bool shown = i == n - 1;
                    retra_nds::runFrame(0, shown, i >= n - 2, shown ? pixels.data() : nullptr);
                    const double ms = std::chrono::duration<double, std::milli>(Clock::now() - f).count();
                    (shown ? drawnMs : hiddenMs).push_back(ms);
                }
                retra_nds::endSlice();
            }
            const double ms = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
            busyMs += ms;
            frames += n;
            if (n > 0) slotMs.push_back(ms);
            // One slot of playback (48 kHz) at this speed, as the audio thread asks for it.
            audioCarry += 48000.0 * SLOT_MS / 1000.0;
            const size_t want = static_cast<size_t>(audioCarry);
            audioCarry -= static_cast<double>(want);
            if (slot >= 60) audioWanted += static_cast<double>(want);  // after the ring settles
            const size_t got = retra_nds::readAudio(audio.data(), want, speed, 48000);
            if (slot >= 60) audioGot += static_cast<double>(got);
        }
        const double canRun = busyMs > 0 ? frames * SLOT_MS / busyMs : 0;
        const long fit = std::count_if(slotMs.begin(), slotMs.end(), [&](double v) { return v <= SLOT_MS * BUDGET; });
        char ratio[16];
        std::snprintf(ratio, sizeof ratio, "%d/%d", r.multiplier, r.divisor);
        std::printf("%-6g %-7s %-12s %8.3f %8.3f %8.3f %8.3f %8.3f %8.3f %7.1fx %6.1f%% %7.1f%%\n", speed, ratio,
                    pattern.c_str(), mean(slotMs), percentile(slotMs, 0.95), percentile(slotMs, 0.99),
                    slotMs.empty() ? 0.0 : *std::max_element(slotMs.begin(), slotMs.end()), mean(hiddenMs),
                    mean(drawnMs), canRun, slotMs.empty() ? 100.0 : fit * 100.0 / slotMs.size(),
                    audioWanted > 0 ? audioGot * 100.0 / audioWanted : 0.0);
    }
    retra_nds::shutdown();
    return 0;
}

} // namespace

int main(int argc, char** argv)
{
    if (argc < 2) {
        std::fprintf(stderr, "usage: %s <rom.nds> [frames] [--label name] [--cpu-boost] [--repeat n]\n", argv[0]);
        return 2;
    }
    const char* rom = argv[1];
    int frames = 1800;
    int repeat = 2;
    bool cpuBoost = false;
    std::string label = "run";
    bool verify = false;
    bool speeds = false;
    for (int i = 2; i < argc; ++i) {
        if (!std::strcmp(argv[i], "--verify-rewind")) { verify = true; continue; }
        if (!std::strcmp(argv[i], "--speeds")) { speeds = true; continue; }
        if (!std::strcmp(argv[i], "--label") && i + 1 < argc) label = argv[++i];
        else if (!std::strcmp(argv[i], "--repeat") && i + 1 < argc) repeat = std::max(1, std::atoi(argv[++i]));
        else if (!std::strcmp(argv[i], "--cpu-boost")) cpuBoost = true;
        else frames = std::max(60, std::atoi(argv[i]));
    }

    if (speeds) return benchSpeeds(rom, frames == 1800 ? 600 : frames, cpuBoost);

    if (verify) {
        std::printf("verify-rewind cpu_boost=%d\n", cpuBoost ? 1 : 0);
        const int failures = verifyRewind(rom, cpuBoost);
        std::printf("  %s\n", failures ? "FAILED" : "all identical");
        return failures ? 1 : 0;
    }

    Run total;
    for (int r = 0; r < repeat; ++r) {
        Run one = runOnce(rom, frames, cpuBoost);
        total.all.insert(total.all.end(), one.all.begin(), one.all.end());
        total.plain.insert(total.plain.end(), one.plain.begin(), one.plain.end());
        total.capture.insert(total.capture.end(), one.capture.begin(), one.capture.end());
        total.rewindTotalMs += one.rewindTotalMs;
        total.rewindWorstMs = std::max(total.rewindWorstMs, one.rewindWorstMs);
        total.rewindSamples += one.rewindSamples;
        total.rewindSeconds = one.rewindSeconds;
    }

    const double p50 = percentile(total.all, 0.50);
    std::printf("label=%s frames=%zu repeat=%d cpu_boost=%d\n", label.c_str(), total.all.size(), repeat, cpuBoost ? 1 : 0);
    std::printf("  frame ms     mean %.3f  p50 %.3f  p95 %.3f  p99 %.3f  max %.3f\n", mean(total.all), p50,
                percentile(total.all, 0.95), percentile(total.all, 0.99),
                *std::max_element(total.all.begin(), total.all.end()));
    std::printf("  plain frames mean %.3f  p99 %.3f  (n=%zu)\n", mean(total.plain), percentile(total.plain, 0.99),
                total.plain.size());
    std::printf("  rewind frame mean %.3f  max %.3f  (n=%zu)  extra over p50 %.3f\n", mean(total.capture),
                total.capture.empty() ? 0.0 : *std::max_element(total.capture.begin(), total.capture.end()),
                total.capture.size(), mean(total.capture) - p50);
    std::printf("  rewind stage mean %.3f  worst %.3f  (n=%ld)\n",
                total.rewindSamples ? total.rewindTotalMs / total.rewindSamples : 0.0, total.rewindWorstMs,
                total.rewindSamples);
    std::printf("  rewind history held at the end: %d s\n", total.rewindSeconds);
    return 0;
}
