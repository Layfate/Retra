// Host tests for app/src/main/cpp/ds_audio_dsp.h (Retra's DS audio DSP).
//
// Build and run (any C++17 compiler; on Windows `zig c++` works):
//   zig c++ -std=c++17 -O2 -I app/src/main/cpp/nds tools/ds-audio-dsp-test/dsp_test.cpp -o dsp_test.exe
//   ./dsp_test.exe
// Exits non-zero when a check fails. "before" figures reproduce the paths the
// DS used until v1.2.5 (Kotlin linear interpolation for slow motion, box
// average for fast-forward) so the improvement is measured, not asserted.

#include "nds_audio_dsp.h"

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace {

constexpr double PI = 3.14159265358979323846;
constexpr int RATE = 48000;
constexpr int DS_FRAME = 802;  // ~48000 / 59.8261 frames per emulated DS frame
int failures = 0;

void check(bool ok, const char* what, double value, const char* unit) {
    std::printf("  [%s] %-58s %10.2f %s\n", ok ? "ok" : "FAIL", what, value, unit);
    if (!ok) ++failures;
}

std::vector<int16_t> tone(double hz, double seconds, double amplitude = 16000.0) {
    const size_t n = static_cast<size_t>(seconds * RATE);
    std::vector<int16_t> out(n * 2);
    for (size_t i = 0; i < n; ++i) {
        const auto v = static_cast<int16_t>(std::lrint(amplitude * std::sin(2.0 * PI * hz * i / RATE)));
        out[i * 2] = v;
        out[i * 2 + 1] = v;
    }
    return out;
}

std::vector<int16_t> chord(double seconds) {
    // A music-like signal: a 220 Hz note with decaying harmonics plus a fifth.
    const size_t n = static_cast<size_t>(seconds * RATE);
    std::vector<int16_t> out(n * 2);
    for (size_t i = 0; i < n; ++i) {
        double v = 0.0;
        for (int h = 1; h <= 6; ++h) v += std::sin(2.0 * PI * 220.0 * h * i / RATE) / h;
        v += 0.6 * std::sin(2.0 * PI * 330.0 * i / RATE);
        const auto s = static_cast<int16_t>(std::lrint(5000.0 * v));
        out[i * 2] = s;
        out[i * 2 + 1] = static_cast<int16_t>(s / 2);
    }
    return out;
}

// Streams `input` through an engine the way ds_core.cpp does: one DS frame of
// audio appended at a time, read out, leading frames dropped as reported.
template <typename Engine>
std::vector<int16_t> stream(Engine& engine, const std::vector<int16_t>& input, double ratio, size_t chunk = DS_FRAME) {
    std::vector<int16_t> buffer;
    std::vector<int16_t> out;
    std::vector<int16_t> scratch(8192 * 2);
    const size_t frames = input.size() / 2;
    for (size_t at = 0; at < frames; at += chunk) {
        const size_t n = std::min(chunk, frames - at);
        buffer.insert(buffer.end(), input.begin() + at * 2, input.begin() + (at + n) * 2);
        while (true) {
            size_t drop = 0;
            const size_t got = engine.process(buffer.data(), buffer.size() / 2, ratio, scratch.data(), 8192, &drop);
            out.insert(out.end(), scratch.begin(), scratch.begin() + got * 2);
            buffer.erase(buffer.begin(), buffer.begin() + drop * 2);
            if (got < 8192) break;
        }
    }
    return out;
}

std::vector<double> left(const std::vector<int16_t>& stereo, size_t skip = 0) {
    std::vector<double> out;
    for (size_t i = skip; i * 2 < stereo.size(); ++i) out.push_back(stereo[i * 2]);
    return out;
}

double rms(const std::vector<double>& x) {
    double s = 0.0;
    for (double v : x) s += v * v;
    return x.empty() ? 0.0 : std::sqrt(s / x.size());
}

// Signal-to-residual ratio after a least-squares fit of a sinusoid at `hz`.
double sinadDb(const std::vector<double>& x, double hz) {
    double ss = 0, sc = 0, cc = 0, xs = 0, xc = 0;
    for (size_t i = 0; i < x.size(); ++i) {
        const double s = std::sin(2.0 * PI * hz * i / RATE), c = std::cos(2.0 * PI * hz * i / RATE);
        ss += s * s; sc += s * c; cc += c * c; xs += x[i] * s; xc += x[i] * c;
    }
    const double det = ss * cc - sc * sc;
    const double a = (xs * cc - xc * sc) / det, b = (xc * ss - xs * sc) / det;
    double signal = 0, residual = 0;
    for (size_t i = 0; i < x.size(); ++i) {
        const double fit = a * std::sin(2.0 * PI * hz * i / RATE) + b * std::cos(2.0 * PI * hz * i / RATE);
        signal += fit * fit;
        residual += (x[i] - fit) * (x[i] - fit);
    }
    return 10.0 * std::log10(signal / std::max(residual, 1e-9));
}

// Dominant frequency from interpolated rising zero crossings.
double frequency(const std::vector<double>& x) {
    double first = -1, last = -1;
    int crossings = 0;
    for (size_t i = 1; i < x.size(); ++i) {
        if (x[i - 1] < 0 && x[i] >= 0) {
            const double t = (i - 1) + (-x[i - 1]) / (x[i] - x[i - 1]);
            if (first < 0) first = t; else ++crossings;
            last = t;
        }
    }
    return crossings > 0 ? crossings * RATE / (last - first) : 0.0;
}

double maxStep(const std::vector<double>& x) {
    double m = 0;
    for (size_t i = 1; i < x.size(); ++i) m = std::max(m, std::abs(x[i] - x[i - 1]));
    return m;
}

// ---- "before": the paths v1.2.5 used for DS slow motion / 1x / fast-forward ----
std::vector<int16_t> oldSlowLinear(const std::vector<int16_t>& in, int factor) {
    std::vector<int16_t> out;
    int prev = 0; bool has = false;
    for (size_t i = 0; i + 1 < in.size(); i += 2) {
        const int cur = in[i];
        if (!has) { for (int k = 0; k < factor; ++k) { out.push_back(cur); out.push_back(cur); } has = true; }
        else for (int k = 1; k <= factor; ++k) { const int v = prev + (cur - prev) * k / factor; out.push_back(v); out.push_back(v); }
        prev = cur;
    }
    return out;
}

std::vector<int16_t> oldBoxAverage(const std::vector<int16_t>& in, int factor) {
    std::vector<int16_t> out;
    long acc = 0; int n = 0;
    for (size_t i = 0; i + 1 < in.size(); i += 2) {
        acc += in[i];
        if (++n >= factor) { out.push_back(static_cast<int16_t>(acc / n)); out.push_back(static_cast<int16_t>(acc / n)); acc = 0; n = 0; }
    }
    return out;
}

void resamplerTests() {
    std::printf("SincResampler\n");
    // Pitch and purity at every DS speed (a resampler changes pitch by the ratio).
    const double ratios[] = {0.2, 0.5, 0.995, 1.0, 1.005, 2.0, 4.0, 8.0, 16.0};
    for (double r : ratios) {
        retra_dsp::SincResampler rs;
        // r input frames per output frame: the pitch rises by r. Pick the
        // input so the output is a mid-range tone.
        const double inHz = r >= 2.0 ? 4000.0 / r : 1000.0;
        const auto out = stream(rs, tone(inHz, 2.0 * std::max(1.0, r)), r);
        const auto x = left(out, 2000);
        const double expected = inHz * r;
        char label[96];
        std::snprintf(label, sizeof label, "ratio %.3f: output pitch error (expected %.1f Hz)", r, expected);
        check(std::abs(frequency(x) - expected) / expected < 0.001, label, 100.0 * std::abs(frequency(x) - expected) / expected, "%");
        std::snprintf(label, sizeof label, "ratio %.3f: SINAD", r);
        check(sinadDb(x, expected) > 70.0, label, sinadDb(x, expected), "dB");
    }

    // Fast-forward aliasing: a 15 kHz tone played 4x faster lands above the
    // output Nyquist frequency and must disappear, not fold back.
    {
        const auto in = tone(15000.0, 2.0);
        retra_dsp::SincResampler rs;
        const double now = 20.0 * std::log10(std::max(rms(left(stream(rs, in, 4.0), 200)), 1e-9) / rms(left(in)));
        const double before = 20.0 * std::log10(rms(left(oldBoxAverage(in, 4), 200)) / rms(left(in)));
        std::printf("  before (box average, 4x): 15 kHz alias at %.1f dB\n", before);
        check(now < -60.0, "4x: 15 kHz tone folded back (alias level)", now, "dB");
    }
    // Slow-motion imaging: 0.5x of a 3 kHz tone must be a clean 1.5 kHz tone.
    {
        const auto in = tone(3000.0, 2.0);
        retra_dsp::SincResampler rs;
        const double now = sinadDb(left(stream(rs, in, 0.5), 2000), 1500.0);
        const double before = sinadDb(left(oldSlowLinear(in, 2), 2000), 1500.0);
        std::printf("  before (linear interpolation, 0.5x): SINAD %.1f dB\n", before);
        check(now > 70.0 && now > before + 20.0, "0.5x of 3 kHz: SINAD (images removed)", now, "dB");
    }
    // Streaming must equal one-shot processing (no seams at DS frame edges).
    {
        const auto in = chord(1.0);
        retra_dsp::SincResampler a, b;
        const auto chunked = stream(a, in, 1.0037, 802);
        const auto whole = stream(b, in, 1.0037, in.size() / 2);
        size_t diff = 0;
        const size_t n = std::min(chunked.size(), whole.size());
        for (size_t i = 0; i < n; ++i) diff = std::max<size_t>(diff, std::abs(chunked[i] - whole[i]));
        check(diff <= 1 && n + 2 * 64 >= whole.size(), "streamed in DS-frame chunks vs one-shot (max diff)", static_cast<double>(diff), "LSB");
    }
    // Full-scale square wave: sinc overshoot must saturate, never wrap.
    {
        std::vector<int16_t> in(RATE * 2);
        for (int i = 0; i < RATE; ++i) in[i * 2] = in[i * 2 + 1] = (i / 50) % 2 ? 32767 : -32768;
        retra_dsp::SincResampler rs;
        const auto out = stream(rs, in, 0.5);
        double worst = 0;
        for (size_t i = 2; i + 2 < out.size(); i += 2) {
            // A wrap shows up as a jump of more than half the int16 range.
            worst = std::max(worst, std::abs(static_cast<double>(out[i]) - out[i - 2]));
        }
        check(worst < 32768.0, "full-scale square at 0.5x: largest step (no int16 wrap)", worst, "LSB");
    }
}

void stretchTests() {
    std::printf("TimeStretch (WSOLA, keep pitch)\n");
    const double ratios[] = {0.5, 2.0, 4.0, 8.0};
    for (double r : ratios) {
        retra_dsp::TimeStretch ts;
        ts.configure(RATE);
        const auto in = tone(440.0, 8.0);
        const auto out = stream(ts, in, r);
        const auto x = left(out, 0);
        char label[96];
        std::snprintf(label, sizeof label, "ratio %.1f: pitch kept at 440 Hz (error)", r);
        const double f = frequency(left(out, 1000));
        check(std::abs(f - 440.0) / 440.0 < 0.01, label, 100.0 * std::abs(f - 440.0) / 440.0, "%");
        std::snprintf(label, sizeof label, "ratio %.1f: output length vs input / ratio", r);
        const double expectedLen = (in.size() / 2) / r;
        const double lenErr = std::abs(x.size() - expectedLen) / expectedLen;
        check(lenErr < 0.02, label, 100.0 * lenErr, "%");
        // A pure 440 Hz tone at amplitude 16000 never steps more than 922 LSB
        // between samples; a bad splice would.
        std::snprintf(label, sizeof label, "ratio %.1f: largest sample step (pure tone: 922)", r);
        const double step = maxStep(left(out, 10));
        check(step < 922.0 * 1.5, label, step, "LSB");
    }
    {
        retra_dsp::TimeStretch ts;
        ts.configure(RATE);
        const auto out = stream(ts, chord(8.0), 3.0);
        const auto x = left(out, 1000);
        const double f = frequency(x);
        // The chord repeats at 110 Hz (gcd of 220 and 330); its dominant
        // rising crossings follow the 220 Hz fundamental pattern.
        std::printf("  chord at 3x: %zu frames out, crossing rate %.1f Hz\n", x.size(), f);
        check(maxStep(x) < 6000.0, "chord at 3x: largest sample step", maxStep(x), "LSB");
    }
}

void throughput() {
    std::printf("Throughput (one core of this PC; phones are ~3-5x slower)\n");
    const auto in = chord(10.0);
    auto time = [&](auto& engine, double ratio, const char* label) {
        const auto start = std::chrono::steady_clock::now();
        const auto out = stream(engine, in, ratio);
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
        std::printf("  %-34s %7.2f ms per 10 s of game audio (%zu frames out)\n", label, ms, out.size() / 2);
    };
    retra_dsp::SincResampler a; time(a, 1.003, "resampler 1x + rate control");
    retra_dsp::SincResampler b; time(b, 4.0, "resampler 4x");
    retra_dsp::SincResampler c; time(c, 16.0, "resampler 16x");
    retra_dsp::TimeStretch d; d.configure(RATE); time(d, 4.0, "keep pitch 4x");
    retra_dsp::TimeStretch e; e.configure(RATE); time(e, 16.0, "keep pitch 16x");
}

}  // namespace

int main() {
    resamplerTests();
    stretchTests();
    throughput();
    std::printf(failures ? "\n%d check(s) FAILED\n" : "\nall checks passed\n", failures);
    return failures ? 1 : 0;
}
