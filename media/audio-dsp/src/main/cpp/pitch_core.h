#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>

#include "signalsmith-stretch.h"

namespace pitchshift {

enum BiquadType : int {
    kPeak = 0,
    kLowShelf = 1,
    kHighShelf = 2,
    kHighPass = 3,
};

class PitchCore {
public:
    static constexpr int kMaxBands = 6;
    static constexpr int kChunkFrames = 4096;
    static constexpr float kSoftClipThreshold = 0.9f;
    // Manual pitch (no voice preset): limit the linear frequency mapping to the
    // tonal range and keep headroom so loud masters do not hit the soft clipper.
    static constexpr float kManualTonalityHz = 8000.f;
    static constexpr float kManualGainDb = -3.f;
    static constexpr float kFormantBaseHz = 150.f;
    // Peak limiter: stays below the soft clipper, so loud peaks are turned down
    // smoothly instead of being reshaped (which is audible as crackle).
    static constexpr float kLimiterCeiling = 0.89f;
    static constexpr float kAttackSeconds = 0.005f;
    static constexpr float kReleaseSeconds = 0.4f;

    PitchCore(int channels, int sampleRate)
        : channels_(channels), sampleRate_(sampleRate) {

        stretch_.configure(
                channels,
                static_cast<int>(sampleRate * 0.12),
                std::max(1, static_cast<int>(sampleRate * 0.03)),
                true);

        // A fresh handle must match the state after setVoice(null): manual pitch.
        // Formant compensation stays off there, because its single-voice pitch
        // estimate is unreliable on mixed music and adds noise and doubling.
        stretch_.setFormantSemitones(0.f, false);
        tonality_ = tonalityFor(kManualTonalityHz);
        targetGain_ = currentGain_ = dbToGain(kManualGainDb);

        int maxFlush = std::max(kChunkFrames, stretch_.inputLatency() + stretch_.outputLatency());
        for (int c = 0; c < channels; ++c) {
            planarIn_.emplace_back(kChunkFrames, 0.f);
            // Sized (not just reserved) up front so flush() never allocates on
            // the real-time audio thread, even at 192 kHz.
            planarOut_.emplace_back(static_cast<size_t>(maxFlush), 0.f);
        }
        limiter_.assign(static_cast<size_t>(maxFlush), 1.f);
        // Looking backwards from a peak, the gain may rise 6 dB per attack time.
        attackSlope_ = std::pow(2.f, 1.f / (kAttackSeconds * sampleRate));
        releaseCoeff_ = std::exp(-1.f / (kReleaseSeconds * sampleRate));
        inPtr_.resize(channels);
        outPtr_.resize(channels);

        bandStates_.assign(static_cast<size_t>(kMaxBands) * channels, BiquadState{});
        bandActive_.fill(false);
        for (auto& band : biquads_) band = identity();
    }

    int channels() const { return channels_; }

    int latencyFrames() const { return stretch_.inputLatency() + stretch_.outputLatency(); }

    int tailFrames() const { return stretch_.outputLatency(); }

    void setPitch(float factor) {
        if (!(factor > 0.f) || !std::isfinite(factor)) factor = 1.f;
        pitchFactor_ = factor;
        applyTranspose();
    }

    void setVoice(float formantSemitones, float tonalityHz, float gainDb,
                  const std::vector<std::array<float, 4>>& bands) {
        if (!std::isfinite(formantSemitones)) formantSemitones = 0.f;
        formantSemitones = std::max(-24.f, std::min(24.f, formantSemitones));

        if (!std::isfinite(gainDb)) gainDb = 0.f;
        const bool manual = bands.empty() && formantSemitones == 0.f &&
                            !(tonalityHz > 0.f) && gainDb == 0.f;

        stretch_.setFormantSemitones(formantSemitones, !manual);
        // A fixed envelope base: re-estimating it on every block wavers on music.
        stretch_.setFormantBase(kFormantBaseHz / static_cast<float>(sampleRate_));

        if (manual) {
            tonality_ = tonalityFor(kManualTonalityHz);
            gainDb = kManualGainDb;
        } else if (std::isfinite(tonalityHz) && tonalityHz > 0.f) {
            tonality_ = tonalityFor(tonalityHz);
        } else {
            tonality_ = 0.f;
        }
        applyTranspose();

        targetGain_ = dbToGain(std::max(-24.f, std::min(24.f, gainDb)));
        startGainRamp();

        configureBands(bands);
    }

    void reset() {
        stretch_.reset();
        // Do not carry filter delay lines or gain ramps across seek/flush discontinuities.
        std::fill(bandStates_.begin(), bandStates_.end(), BiquadState{});
        currentGain_ = targetGain_;
        rampRemaining_ = 0;
        limiterGain_ = 1.f;
    }

    void process(const int16_t* in, int16_t* out, int frames) {
        if (frames <= 0) return;
        int done = 0;
        do {
            int n = std::min(kChunkFrames, frames - done);
            processChunk(in + static_cast<size_t>(done) * channels_,
                         out + static_cast<size_t>(done) * channels_, n);
            done += n;
        } while (done < frames);
    }

    void flush(int16_t* out, int frames) {
        if (frames <= 0) return;
        if (frames > static_cast<int>(planarOut_[0].size())) {
            for (int c = 0; c < channels_; ++c)
                planarOut_[c].resize(static_cast<size_t>(frames), 0.f);
            limiter_.resize(static_cast<size_t>(frames), 1.f);
        }
        for (int c = 0; c < channels_; ++c) outPtr_[c] = planarOut_[c].data();
        stretch_.flush(outPtr_.data(), frames);
        interleave(out, frames);
    }

private:
    struct Biquad {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
    };

    struct BiquadState {
        double z1 = 0.0, z2 = 0.0;
    };

    static Biquad identity() { return Biquad{}; }

    float tonalityFor(float hz) const {
        return std::min(0.49f, hz / static_cast<float>(sampleRate_));
    }

    static double dbToGain(float db) { return std::pow(10.0, db / 20.0); }

    void applyTranspose() {
        stretch_.setTransposeFactor(pitchFactor_, tonality_);
    }

    void startGainRamp() {
        if (std::abs(targetGain_ - currentGain_) < 1e-6) {
            currentGain_ = targetGain_;
            rampRemaining_ = 0;
            return;
        }
        rampRemaining_ = std::max(1, static_cast<int>(sampleRate_ * 0.015));
        gainStep_ = (targetGain_ - currentGain_) / rampRemaining_;
    }

    void configureBands(const std::vector<std::array<float, 4>>& bands) {
        const int count = std::min(static_cast<int>(bands.size()), kMaxBands);
        for (int i = 0; i < kMaxBands; ++i) {
            const bool active = i < count && isValidBand(bands[i]);
            if (active) {
                if (!bandActive_[i]) {
                    for (int c = 0; c < channels_; ++c)
                        bandStates_[static_cast<size_t>(i) * channels_ + c] = BiquadState{};
                }
                biquads_[i] = makeBiquad(bands[i]);
            } else {
                biquads_[i] = identity();
            }
            bandActive_[i] = active;
        }
        activeBands_ = count;
    }

    bool isValidBand(const std::array<float, 4>& band) const {
        return std::isfinite(band[0]) && band[0] > 0.f &&
               std::isfinite(band[1]) &&
               std::isfinite(band[2]) && band[2] > 0.f &&
               band[3] >= static_cast<float>(kPeak) &&
               band[3] <= static_cast<float>(kHighPass);
    }

    Biquad makeBiquad(const std::array<float, 4>& band) const {
        const double fs = static_cast<double>(sampleRate_);
        const double freq = std::min(static_cast<double>(band[0]), fs * 0.49);
        const double gainDb = std::max(-30.0, std::min(30.0, static_cast<double>(band[1])));
        const double q = std::max(0.1, std::min(10.0, static_cast<double>(band[2])));
        const int type = static_cast<int>(band[3]);

        const double w0 = 2.0 * M_PI * freq / fs;
        const double cosW = std::cos(w0);
        const double sinW = std::sin(w0);
        const double A = std::pow(10.0, gainDb / 40.0);
        const double alpha = sinW / (2.0 * q);

        double b0, b1, b2, a0, a1, a2;
        switch (type) {
            case kLowShelf: {
                const double sqrtA = std::sqrt(A);
                const double twoSqrtAAlpha = 2.0 * sqrtA * alpha;
                b0 = A * ((A + 1.0) - (A - 1.0) * cosW + twoSqrtAAlpha);
                b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW);
                b2 = A * ((A + 1.0) - (A - 1.0) * cosW - twoSqrtAAlpha);
                a0 = (A + 1.0) + (A - 1.0) * cosW + twoSqrtAAlpha;
                a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW);
                a2 = (A + 1.0) + (A - 1.0) * cosW - twoSqrtAAlpha;
                break;
            }
            case kHighShelf: {
                const double sqrtA = std::sqrt(A);
                const double twoSqrtAAlpha = 2.0 * sqrtA * alpha;
                b0 = A * ((A + 1.0) + (A - 1.0) * cosW + twoSqrtAAlpha);
                b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW);
                b2 = A * ((A + 1.0) + (A - 1.0) * cosW - twoSqrtAAlpha);
                a0 = (A + 1.0) - (A - 1.0) * cosW + twoSqrtAAlpha;
                a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW);
                a2 = (A + 1.0) - (A - 1.0) * cosW - twoSqrtAAlpha;
                break;
            }
            case kHighPass: {
                b0 = (1.0 + cosW) * 0.5;
                b1 = -(1.0 + cosW);
                b2 = (1.0 + cosW) * 0.5;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW;
                a2 = 1.0 - alpha;
                break;
            }
            case kPeak:
            default: {
                b0 = 1.0 + alpha * A;
                b1 = -2.0 * cosW;
                b2 = 1.0 - alpha * A;
                a0 = 1.0 + alpha / A;
                a1 = -2.0 * cosW;
                a2 = 1.0 - alpha / A;
                break;
            }
        }

        Biquad out;
        out.b0 = b0 / a0;
        out.b1 = b1 / a0;
        out.b2 = b2 / a0;
        out.a1 = a1 / a0;
        out.a2 = a2 / a0;
        return out;
    }

    static float softClip(float x) {
        constexpr float t = kSoftClipThreshold;
        constexpr float span = 1.0f - t;
        if (x > t) return t + span * std::tanh((x - t) / span);
        if (x < -t) return -t - span * std::tanh((-x - t) / span);
        return x;
    }

    void processChunk(const int16_t* in, int16_t* out, int frames) {
        for (int c = 0; c < channels_; ++c) {
            inPtr_[c] = planarIn_[c].data();
            outPtr_[c] = planarOut_[c].data();
        }
        constexpr float kScale = 1.0f / 32768.0f;
        for (int i = 0; i < frames; ++i)
            for (int c = 0; c < channels_; ++c)
                planarIn_[c][i] = static_cast<float>(in[i * channels_ + c]) * kScale;

        stretch_.process(inPtr_.data(), frames, outPtr_.data(), frames);
        interleave(out, frames);
    }

    void interleave(int16_t* out, int frames) {
        applyToneAndGain(frames);
        computeLimiter(frames);
        for (int i = 0; i < frames; ++i) {
            for (int c = 0; c < channels_; ++c) {
                float v = softClip(planarOut_[c][i] * limiter_[i]);
                if (!std::isfinite(v)) v = 0.f;
                v = std::max(-0.999f, std::min(0.999f, v));
                out[i * channels_ + c] = static_cast<int16_t>(std::lrintf(v * 32768.0f));
            }
        }
    }

    // One gain for all channels (keeps the stereo image). The whole chunk is
    // known, so the reduction starts before each peak without adding latency.
    void computeLimiter(int frames) {
        for (int i = 0; i < frames; ++i) {
            float peak = 0.f;
            for (int c = 0; c < channels_; ++c) peak = std::max(peak, std::fabs(planarOut_[c][i]));
            limiter_[i] = peak > kLimiterCeiling ? kLimiterCeiling / peak : 1.f;
        }
        for (int i = frames - 2; i >= 0; --i)
            limiter_[i] = std::min(limiter_[i], limiter_[i + 1] * attackSlope_);
        for (int i = 0; i < frames; ++i) {
            const float released = 1.f - (1.f - limiterGain_) * releaseCoeff_;
            limiterGain_ = std::min(limiter_[i], released);
            limiter_[i] = limiterGain_;
        }
    }

    void applyToneAndGain(int frames) {
        for (int i = 0; i < frames; ++i) {
            if (rampRemaining_ > 0) {
                currentGain_ += gainStep_;
                if (--rampRemaining_ == 0) currentGain_ = targetGain_;
            }
            const float gain = static_cast<float>(currentGain_);

            for (int c = 0; c < channels_; ++c) {
                float v = planarOut_[c][i];
                // Never let a NaN/Inf sample poison the filter state.
                if (!std::isfinite(v)) v = 0.f;

                for (int b = 0; b < activeBands_; ++b) {
                    if (!bandActive_[b]) continue;
                    const Biquad& q = biquads_[b];
                    BiquadState& st = bandStates_[static_cast<size_t>(b) * channels_ + c];
                    const double y = q.b0 * v + st.z1;
                    if (!std::isfinite(y)) {
                        st = BiquadState{};
                        v = 0.f;
                        continue;
                    }
                    st.z1 = q.b1 * v - q.a1 * y + st.z2;
                    st.z2 = q.b2 * v - q.a2 * y;
                    if (!std::isfinite(st.z1) || !std::isfinite(st.z2)) {
                        st = BiquadState{};
                        v = 0.f;
                        continue;
                    }
                    v = static_cast<float>(y);
                }

                planarOut_[c][i] = v * gain;
            }
        }
    }

    int channels_;
    int sampleRate_;
    signalsmith::stretch::SignalsmithStretch<float> stretch_;
    std::vector<std::vector<float>> planarIn_, planarOut_;
    std::vector<float*> outPtr_;
    std::vector<float> limiter_;
    float limiterGain_ = 1.f;
    float attackSlope_ = 1.f;
    float releaseCoeff_ = 0.f;
    std::vector<const float*> inPtr_;

    float pitchFactor_ = 1.f;
    float tonality_ = 0.f;
    double currentGain_ = 1.0;
    double targetGain_ = 1.0;
    double gainStep_ = 0.0;
    int rampRemaining_ = 0;

    std::array<Biquad, kMaxBands> biquads_{};
    std::array<bool, kMaxBands> bandActive_{};
    std::vector<BiquadState> bandStates_;
    int activeBands_ = 0;
};

}
