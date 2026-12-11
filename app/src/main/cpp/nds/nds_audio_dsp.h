// Retra Nintendo DS audio DSP: speed and rate conversion for melonDS output.
//
// Header-only and free of melonDS / Android dependencies so the host tests in
// tools/ds-audio-dsp-test can build and measure it on a PC.
//
// Both engines read interleaved stereo int16 frames from a caller-owned
// buffer that starts at the oldest unread frame. They keep their read position
// relative to in[0] and, after each call, report how many leading frames they
// no longer need (`drop`); the caller removes those and the engine shifts its
// own position by the same amount. Nothing allocates once a kernel / grain
// buffer has been sized.
//
//  - SincResampler: Blackman-windowed sinc, any ratio from 0.1 to 16 (input
//    frames consumed per output frame). Below 1 it is slow motion; around 1
//    it absorbs Retra's dynamic rate control (±0.5%); above 1 it compresses
//    fast-forward audio. The cutoff sits just under the lower of the two
//    Nyquist frequencies, so fast-forward does not alias and slow motion does
//    not image. The kernel is interpolated between its phases.
//  - TimeStretch: WSOLA. Plays the game's audio at its own pitch while
//    consuming it `ratio` times as fast ("Keep pitch" Speed Mode / slow motion).

#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace retra_dsp {

inline int16_t clampPcm(float value) {
    if (value >= 32767.0f) return 32767;
    if (value <= -32768.0f) return -32768;
    return static_cast<int16_t>(std::lrintf(value));
}

class SincResampler {
public:
    static constexpr int ZERO_CROSSINGS = 8;
    static constexpr int PHASES = 256;
    static constexpr double MIN_RATIO = 0.1;
    static constexpr double MAX_RATIO = 16.5;

    void reset() { position_ = 0.0; }

    // Frames of history the kernel needs on each side at this ratio.
    int halfWidth() const { return half_; }

    // Produces up to maxOut stereo frames from in[0 .. inFrames). Returns the
    // number produced; *drop receives the leading input frames the caller may
    // now discard (the resampler has already rebased its position).
    size_t process(const int16_t* in, size_t inFrames, double ratio,
                   int16_t* out, size_t maxOut, size_t* drop) {
        *drop = 0;
        ratio = std::max(MIN_RATIO, std::min(ratio, MAX_RATIO));
        // The kernel only depends on max(1, ratio). Redesign only for a real
        // change: rate control and the measured DS speed move a little every
        // window, and a kernel a few percent off is inaudible.
        const double factor = std::max(1.0, ratio);
        if (builtFor_ <= 0.0 || std::abs(factor - builtFor_) > builtFor_ * 0.05) build(factor);

        size_t produced = 0;
        const long frames = static_cast<long>(inFrames);
        while (produced < maxOut) {
            const long centre = static_cast<long>(std::floor(position_));
            if (centre + half_ >= frames) break;
            const double phasePos = (position_ - static_cast<double>(centre)) * PHASES;
            int phase = static_cast<int>(phasePos);
            phase = std::max(0, std::min(phase, PHASES - 1));
            const float blend = static_cast<float>(phasePos - phase);
            const float* a = &kernel_[static_cast<size_t>(phase) * taps_];
            const float* b = a + taps_;  // row PHASES exists, so phase + 1 is valid
            const long first = centre - half_ + 1;
            float left = 0.0f, right = 0.0f;
            for (int tap = 0; tap < taps_; ++tap) {
                const long index = first + tap;
                if (index < 0) continue;  // only right after a reset
                const float w = a[tap] + (b[tap] - a[tap]) * blend;
                left += w * static_cast<float>(in[index * 2]);
                right += w * static_cast<float>(in[index * 2 + 1]);
            }
            out[produced * 2] = clampPcm(left);
            out[produced * 2 + 1] = clampPcm(right);
            ++produced;
            position_ += ratio;
        }
        // Keep the left half of the kernel as history; everything older can go.
        const long keepFrom = static_cast<long>(std::floor(position_)) - half_;
        if (keepFrom > 0) {
            const size_t d = std::min(static_cast<size_t>(keepFrom), inFrames);
            *drop = d;
            position_ -= static_cast<double>(d);
        }
        return produced;
    }

    // Input frames already consumed (the read position), for handing over to
    // another engine.
    size_t consumedFrames() const { return position_ > 0.0 ? static_cast<size_t>(position_) : 0; }

private:
    void build(double factor) {
        builtFor_ = factor;
        half_ = static_cast<int>(std::ceil(ZERO_CROSSINGS * factor));
        taps_ = half_ * 2;
        // PHASES + 1 rows: the last one (fraction 1.0) lets process() blend
        // between phase and phase + 1 without a wrap.
        kernel_.assign(static_cast<size_t>(PHASES + 1) * taps_, 0.0f);
        const double cutoff = 0.92 / factor;  // of the input's Nyquist frequency
        const double span = static_cast<double>(half_);
        constexpr double PI = 3.14159265358979323846;
        for (int phase = 0; phase <= PHASES; ++phase) {
            const double fraction = static_cast<double>(phase) / PHASES;
            float* row = &kernel_[static_cast<size_t>(phase) * taps_];
            double sum = 0.0;
            for (int tap = 0; tap < taps_; ++tap) {
                const double x = static_cast<double>(tap - half_ + 1) - fraction;
                const double t = x / span;  // -1..1 across the window
                if (t <= -1.0 || t >= 1.0) continue;
                const double window = 0.42 + 0.5 * std::cos(PI * t) + 0.08 * std::cos(2.0 * PI * t);
                const double arg = PI * cutoff * x;
                const double sinc = std::abs(arg) < 1e-12 ? 1.0 : std::sin(arg) / arg;
                row[tap] = static_cast<float>(sinc * window);
                sum += row[tap];
            }
            if (std::abs(sum) > 1e-12) {
                for (int tap = 0; tap < taps_; ++tap) row[tap] = static_cast<float>(row[tap] / sum);
            }
        }
    }

    double position_ = 0.0;
    double builtFor_ = 0.0;
    int half_ = 0;
    int taps_ = 0;
    std::vector<float> kernel_;
};

// WSOLA (waveform-similarity overlap-add) time stretch.
//
// Output is built from grains of `hop_` frames, each a Hann crossfade from the
// natural continuation of the previous grain into a new segment. The new
// segment is taken near its nominal position (advancing `ratio * hop_` input
// frames per grain) at the offset whose waveform best matches that
// continuation, so the crossfade is phase-coherent and the pitch is kept.
class TimeStretch {
public:
    // Grain hop (= crossfade length) and similarity search radius.
    static constexpr double HOP_SECONDS = 0.010;
    static constexpr double SEARCH_SECONDS = 0.005;

    void configure(unsigned sampleRate) {
        const int hop = std::max(32, static_cast<int>(std::lround(sampleRate * HOP_SECONDS)));
        const int search = std::max(8, static_cast<int>(std::lround(sampleRate * SEARCH_SECONDS)));
        if (hop == hop_ && search == search_) return;
        hop_ = hop;
        search_ = search;
        fadeIn_.resize(static_cast<size_t>(hop_));
        constexpr double PI = 3.14159265358979323846;
        for (int n = 0; n < hop_; ++n) {
            fadeIn_[static_cast<size_t>(n)] =
                static_cast<float>(0.5 - 0.5 * std::cos(PI * (n + 0.5) / hop_));
        }
        grain_.assign(static_cast<size_t>(hop_) * 2, 0);
        reset();
    }

    void reset() {
        started_ = false;
        nominal_ = 0.0;
        previous_ = 0;
        grainFill_ = 0;
        grainRead_ = 0;
    }

    int hop() const { return hop_; }
    int search() const { return search_; }

    // Input frames already played: everything before the natural continuation
    // of the last grain, for handing over to another engine.
    size_t consumedFrames() const {
        return started_ ? static_cast<size_t>(std::max(0L, previous_ + hop_)) : 0;
    }

    size_t process(const int16_t* in, size_t inFrames, double ratio,
                   int16_t* out, size_t maxOut, size_t* drop) {
        *drop = 0;
        if (hop_ <= 0) configure(48000);
        ratio = std::max(0.1, std::min(ratio, 16.5));
        const long frames = static_cast<long>(inFrames);
        size_t produced = 0;
        while (produced < maxOut) {
            if (grainRead_ < grainFill_) {
                const size_t n = std::min(maxOut - produced, static_cast<size_t>(grainFill_ - grainRead_));
                std::copy(grain_.begin() + grainRead_ * 2, grain_.begin() + (grainRead_ + static_cast<long>(n)) * 2,
                          out + produced * 2);
                grainRead_ += static_cast<long>(n);
                produced += n;
                continue;
            }
            if (!nextGrain(in, frames, ratio)) break;
        }
        // Frames before both the next continuation and the next search window
        // are no longer needed.
        long keepFrom = std::min(previous_ + hop_, static_cast<long>(std::floor(nominal_)) - search_);
        if (!started_) keepFrom = 0;
        if (keepFrom > 0) {
            const long d = std::min(keepFrom, frames);
            *drop = static_cast<size_t>(d);
            previous_ -= d;
            nominal_ -= static_cast<double>(d);
        }
        return produced;
    }

private:
    // Builds the next hop_ output frames into grain_. False when more input is needed.
    bool nextGrain(const int16_t* in, long frames, double ratio) {
        if (!started_) {
            if (frames < hop_ * 2) return false;
            for (long i = 0; i < hop_ * 2; ++i) grain_[static_cast<size_t>(i)] = in[i];
            previous_ = 0;
            nominal_ = ratio * hop_;
            started_ = true;
            grainFill_ = hop_;
            grainRead_ = 0;
            return true;
        }
        const long tail = previous_ + hop_;  // natural continuation of the last grain
        const long nominal = static_cast<long>(std::floor(nominal_));
        const long lowest = std::max(0L, nominal - search_);
        const long highest = nominal + search_;
        if (tail + hop_ > frames || highest + hop_ > frames) return false;

        const long best = bestOffset(in, tail, lowest, highest);
        for (int n = 0; n < hop_; ++n) {
            const float w = fadeIn_[static_cast<size_t>(n)];
            const size_t t = static_cast<size_t>(tail + n) * 2;
            const size_t c = static_cast<size_t>(best + n) * 2;
            grain_[static_cast<size_t>(n) * 2] = clampPcm(in[t] * (1.0f - w) + in[c] * w);
            grain_[static_cast<size_t>(n) * 2 + 1] = clampPcm(in[t + 1] * (1.0f - w) + in[c + 1] * w);
        }
        previous_ = best;
        nominal_ += ratio * hop_;
        grainFill_ = hop_;
        grainRead_ = 0;
        return true;
    }

    // Normalised cross-correlation of mono (L + R) over the crossfade length:
    // a coarse pass every 4th offset on every 4th frame, then a fine pass
    // around the winner on every 2nd frame.
    long bestOffset(const int16_t* in, long tail, long lowest, long highest) const {
        auto score = [&](long candidate, int stride) {
            double cross = 0.0, energy = 1.0;
            for (int n = 0; n < hop_; n += stride) {
                const size_t t = static_cast<size_t>(tail + n) * 2;
                const size_t c = static_cast<size_t>(candidate + n) * 2;
                const double x = static_cast<double>(in[c]) + in[c + 1];
                const double y = static_cast<double>(in[t]) + in[t + 1];
                cross += x * y;
                energy += x * x;
            }
            return cross / std::sqrt(energy);
        };
        long best = std::max(lowest, std::min(highest, static_cast<long>(std::floor(nominal_))));
        double bestScore = score(best, 4);
        for (long c = lowest; c <= highest; c += 4) {
            const double s = score(c, 4);
            if (s > bestScore) { bestScore = s; best = c; }
        }
        const long from = std::max(lowest, best - 3);
        const long to = std::min(highest, best + 3);
        bestScore = score(best, 2);
        for (long c = from; c <= to; ++c) {
            const double s = score(c, 2);
            if (s > bestScore) { bestScore = s; best = c; }
        }
        return best;
    }

    int hop_ = 0;
    int search_ = 0;
    bool started_ = false;
    double nominal_ = 0.0;  // nominal start of the next segment (input frames)
    long previous_ = 0;     // start of the segment the last grain faded into
    std::vector<float> fadeIn_;
    std::vector<int16_t> grain_;  // one grain of output, interleaved stereo
    long grainFill_ = 0;
    long grainRead_ = 0;
};

}  // namespace retra_dsp
