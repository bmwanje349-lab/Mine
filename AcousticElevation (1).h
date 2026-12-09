#pragma once

// Auralis - Acoustic Elevation & Spatial Air
//
// Recreates the feeling of headphones held slightly below and away from the
// ears: sound that sits outside the head, softer and less intrusive, with a
// real sense of air and room around it.
//
// Signal flow (interleaved stereo, in place, no allocation in process()):
//
//   in -> side lift -> "held away" tone -> head-shadow crossfeed (with ITD) -> dry
//   in -> early reflections + short diffuse tail -> wet filter ----------------> wet
//   out = (dry + wet) * loudness match -> optional soft peak guard
//
// One main control, Spatial Air (0..100). Every stage is tuned so that the
// effect is clearly audible from about 25% and still pleasant at 100%.
// Two optional trims let you rebalance without recompiling.
//
// Threading: setParameters(), setSpatialAir(), setPeakGuard() and setAutoLevel()
// are safe to call from any thread while process() runs (lock-free atomics).
// setSampleRate() and reset() allocate or clear state; call them only while the
// audio thread is stopped (prepare / stop).
//
// Loudness: the output level is matched to the input with a slow (~0.4 s)
// tracker of ear-weighted RMS (bass above ~200 Hz only, so the intentional bass
// cut doesn't get "corrected" by lifting the mids). It is an approximation of
// perceived loudness, not LUFS, and limited to +/-3 dB.
//
// Peak guard: a gentle tanh saturator that only touches peaks above -0.7 dBFS.
// It is NOT a limiter and is not transparent on peaks it touches; switch it off
// with setPeakGuard(false) if the host already limits.

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace auralis::dsp {

class AcousticElevation {
public:
    struct Parameters {
        float spatialAir = 60.0f; // 0..100  main control
        float softness   = 100.0f; // 0..150  "held away" tone trim (percent)
        float room       = 100.0f; // 0..150  reflections / air trim (percent)
    };

    AcousticElevation() {
        setSampleRate(48000.0);
        reset();
    }

    void setSampleRate(double sampleRate) {
        sampleRate_ = std::max(sampleRate, 8000.0);
        const double sr = sampleRate_;

        // ---- parameter smoothing (~25 ms) --------------------------------
        smoothCoef_ = static_cast<float>(1.0 - std::exp(-1.0 / (sr * 0.025)));

        // ---- "held away from the ears" tonal shaping (full-strength) ------
        // Leakage: headphones off the ears lose bass.
        lowShelf_.makeLowShelf(sr, 190.0, -4.5);
        // Pinna cue for a source below the ear axis: dip around 7 kHz.
        elevDip_.makePeak(sr, 7200.0, 1.0, -2.5);
        // Softer, less intrusive top end.
        highShelf_.makeHighShelf(sr, 9000.0, -2.0);

        // ---- wet path filtering (keeps reflections soft and clean) --------
        wetHp_.makeHighpass(sr, 170.0, 0.7071);
        wetLp_.makeLowpass(sr, 5200.0, 0.7071);

        // ---- loudness tracking ---------------------------------------------
        lvlHpCoef_ = onePoleCoef(200.0);
        lvlCoef_   = static_cast<float>(1.0 - std::exp(-1.0 / (sr * 0.4)));
        autoCoef_  = static_cast<float>(1.0 - std::exp(-1.0 / (sr * 0.4)));

        // ---- crossfeed -----------------------------------------------------
        xfeedLpCoef_ = onePoleCoef(1500.0);
        itdSamples_  = static_cast<float>(0.00028 * sr); // ~0.28 ms

        // ---- delay buffers --------------------------------------------------
        inL_.init(static_cast<std::size_t>(0.060 * sr) + 8);
        inR_.init(static_cast<std::size_t>(0.060 * sr) + 8);
        xfL_.init(static_cast<std::size_t>(0.004 * sr) + 8);
        xfR_.init(static_cast<std::size_t>(0.004 * sr) + 8);

        // ---- early reflections ---------------------------------------------
        for (int k = 0; k < kTaps; ++k) {
            erDelayL_[k] = static_cast<float>(kErMsL[k] * 0.001 * sr);
            erDelayR_[k] = static_cast<float>(kErMsR[k] * 0.001 * sr);
        }
        fdnFeedDelay_ = static_cast<float>(0.009 * sr);

        // ---- short diffuse tail (4-line FDN) --------------------------------
        const double rt60 = 0.42; // seconds, intentionally short and tasteful
        for (int i = 0; i < 4; ++i) {
            fdnLen_[i] = std::max<std::size_t>(
                16, static_cast<std::size_t>(kFdnBase[i] * sr / 48000.0));
            fdn_[i].init(fdnLen_[i] + 8);
            fdnGain_[i] = static_cast<float>(
                std::pow(10.0, -3.0 * static_cast<double>(fdnLen_[i]) / (rt60 * sr)));
        }
        fdnDampCoef_ = onePoleCoef(4200.0);

        reset();
    }

    void setParameters(const Parameters& p) {
        targetAir_.store(std::clamp(p.spatialAir, 0.0f, 100.0f) / 100.0f, std::memory_order_relaxed);
        targetSoft_.store(std::clamp(p.softness, 0.0f, 150.0f) / 100.0f, std::memory_order_relaxed);
        targetRoom_.store(std::clamp(p.room, 0.0f, 150.0f) / 100.0f, std::memory_order_relaxed);
    }

    void setSpatialAir(float percent) {
        targetAir_.store(std::clamp(percent, 0.0f, 100.0f) / 100.0f, std::memory_order_relaxed);
    }

    // Soft saturation of peaks above -0.7 dBFS (default on). Not a limiter.
    void setPeakGuard(bool on) { peakGuard_.store(on, std::memory_order_relaxed); }

    // Measured loudness match (default on). Off = fixed makeup gain only.
    void setAutoLevel(bool on) { autoLevel_.store(on, std::memory_order_relaxed); }

    void reset() {
        air_ = targetAir_.load(std::memory_order_relaxed);
        soft_ = targetSoft_.load(std::memory_order_relaxed);
        room_ = targetRoom_.load(std::memory_order_relaxed);
        makeup_ = std::pow(10.0f, kMakeupDb * air_ / 20.0f);
        lpInL_ = lpInR_ = lpOutL_ = lpOutR_ = 0.0f;
        pIn_ = pOut_ = 0.0f;
        autoGain_ = 1.0f;

        lowShelf_.reset();
        elevDip_.reset();
        highShelf_.reset();
        wetHp_.reset();
        wetLp_.reset();

        inL_.clear();
        inR_.clear();
        xfL_.clear();
        xfR_.clear();
        for (auto& d : fdn_) d.clear();
        fdnDamp_.fill(0.0f);

        xfeedLpL_ = xfeedLpR_ = 0.0f;
        denormalSign_ = 1.0f;
    }

    // Interleaved stereo: L, R, L, R, ...  In place.
    void process(float* audio, std::size_t frames) {
        if (!audio || frames == 0) return;

        // Read the thread-shared controls once per block.
        const float tAir  = targetAir_.load(std::memory_order_relaxed);
        const float tSoft = targetSoft_.load(std::memory_order_relaxed);
        const float tRoom = targetRoom_.load(std::memory_order_relaxed);
        const bool guard  = peakGuard_.load(std::memory_order_relaxed);
        const bool autoLv = autoLevel_.load(std::memory_order_relaxed);

        // One pow() per block (fixed-makeup target); smoothed per sample below.
        const float makeupTarget = std::pow(10.0f, kMakeupDb * tAir / 20.0f);

        for (std::size_t n = 0; n < frames; ++n) {
            // smooth controls
            air_    += (tAir  - air_)  * smoothCoef_;
            soft_   += (tSoft - soft_) * smoothCoef_;
            room_   += (tRoom - room_) * smoothCoef_;
            makeup_ += (makeupTarget - makeup_) * smoothCoef_;

            const float a = air_;

            // Tiny alternating offset keeps recursive states out of denormals.
            denormalSign_ = -denormalSign_;
            const float dn = denormalSign_ * 1e-18f;

            const float inL = audio[2 * n]     + dn;
            const float inR = audio[2 * n + 1] + dn;

            inL_.push(inL);
            inR_.push(inR);

            // ===== DRY PATH =================================================

            // 1) Side lift. Compensates for the narrowing that crossfeed causes,
            //    so the image stays open instead of collapsing toward the centre.
            const float mid  = 0.5f * (inL + inR);
            const float side = 0.5f * (inL - inR) * (1.0f + kSideLift * a);
            float l = mid + side;
            float r = mid - side;

            // 2) "Held away from the ears" tone (bass leakage, pinna dip, soft top).
            //    Filters run at full strength; amount blends linearly toward them,
            //    which scales the response smoothly with no zipper noise.
            const float t = std::min(a * soft_, 1.5f);
            {
                float tl = highShelf_.processL(elevDip_.processL(lowShelf_.processL(l)));
                float tr = highShelf_.processR(elevDip_.processR(lowShelf_.processR(r)));
                l += t * (tl - l);
                r += t * (tr - r);
            }

            // 3) Head-shadow crossfeed with interaural time delay.
            //    Each ear hears a delayed, low-passed copy of the other channel,
            //    which pulls the image out of the middle of the head. The own-channel
            //    copy is subtracted through the same filter, so a centred (mono)
            //    signal passes through exactly untouched: no comb filtering,
            //    no hollow vocals, perfect mono compatibility.
            xfL_.push(l);
            xfR_.push(r);
            const float g = kCrossfeed * a;
            const float dlL = xfL_.read(itdSamples_);
            const float dlR = xfR_.read(itdSamples_);
            xfeedLpL_ += xfeedLpCoef_ * (dlL - xfeedLpL_);
            xfeedLpR_ += xfeedLpCoef_ * (dlR - xfeedLpR_);
            const float dryL = l + g * (xfeedLpR_ - xfeedLpL_);
            const float dryR = r + g * (xfeedLpL_ - xfeedLpR_);

            // ===== WET PATH =================================================

            // 4) Early reflections: different times per ear, channels interleaved
            //    between taps, mixed polarities. This is the externalization cue.
            float erL = 0.0f, erR = 0.0f;
            for (int k = 0; k < kTaps; ++k) {
                const bool even = (k & 1) == 0;
                const float sL = (even ? inL_ : inR_).read(erDelayL_[k]);
                const float sR = (even ? inR_ : inL_).read(erDelayR_[k]);
                erL += kErGain[k] * kErPol[k] * sL;
                erR += kErGain[k] * kErPol[k] * sR;
            }

            // 5) Short diffuse tail, fed after a small pre-delay.
            const float fL = inL_.read(fdnFeedDelay_);
            const float fR = inR_.read(fdnFeedDelay_);
            const std::array<float, 4> x = {0.5f * fL, 0.5f * fR, 0.5f * fL, 0.5f * fR};

            std::array<float, 4> y{};
            for (int i = 0; i < 4; ++i) {
                float v = fdn_[i].readInt(fdnLen_[i]);
                fdnDamp_[i] += fdnDampCoef_ * (v - fdnDamp_[i]);
                y[i] = fdnDamp_[i] * fdnGain_[i];
            }
            // Normalised Hadamard feedback matrix
            const float m0 = 0.5f * (y[0] + y[1] + y[2] + y[3]);
            const float m1 = 0.5f * (y[0] - y[1] + y[2] - y[3]);
            const float m2 = 0.5f * (y[0] + y[1] - y[2] - y[3]);
            const float m3 = 0.5f * (y[0] - y[1] - y[2] + y[3]);
            fdn_[0].push(x[0] + m0);
            fdn_[1].push(x[1] + m1);
            fdn_[2].push(x[2] + m2);
            fdn_[3].push(x[3] + m3);

            const float tailL = 0.5f * (y[0] - y[1] + y[2] - y[3]);
            const float tailR = 0.5f * (y[0] + y[1] - y[2] - y[3]);

            // 6) Wet level and filtering.
            const float wetAmt = a * room_;
            float wetL = (kErLevel * erL + kTailLevel * tailL) * wetAmt;
            float wetR = (kErLevel * erR + kTailLevel * tailR) * wetAmt;
            wetL = wetLp_.processL(wetHp_.processL(wetL));
            wetR = wetLp_.processR(wetHp_.processR(wetR));

            // ===== OUTPUT ===================================================
            const float oL = dryL + wetL;
            const float oR = dryR + wetR;

            // Measured loudness match: compare ear-weighted power of the input
            // and of the processed signal (before the gain), then glide toward
            // the ratio. Feed-forward, so it cannot oscillate.
            lpInL_  += lvlHpCoef_ * (inL - lpInL_);
            lpInR_  += lvlHpCoef_ * (inR - lpInR_);
            lpOutL_ += lvlHpCoef_ * (oL - lpOutL_);
            lpOutR_ += lvlHpCoef_ * (oR - lpOutR_);
            const float wiL = inL - lpInL_, wiR = inR - lpInR_;
            const float woL = oL - lpOutL_, woR = oR - lpOutR_;
            pIn_  += lvlCoef_ * (0.5f * (wiL * wiL + wiR * wiR) - pIn_);
            pOut_ += lvlCoef_ * (0.5f * (woL * woL + woR * woR) - pOut_);
            float target = 1.0f;
            if (pIn_ > 1e-9f && pOut_ > 1e-9f)
                target = std::clamp(std::sqrt(pIn_ / pOut_), 0.708f, 1.413f);
            autoGain_ += autoCoef_ * (target - autoGain_);

            const float gain = autoLv ? autoGain_ : makeup_;
            float yL = oL * gain;
            float yR = oR * gain;
            if (guard) { yL = peakGuard(yL); yR = peakGuard(yR); }
            audio[2 * n]     = yL;
            audio[2 * n + 1] = yR;
        }
    }

private:
    // ------------------------------------------------------------------ tuning
    static constexpr float kSideLift   = 0.30f; // +2.3 dB side at full
    static constexpr float kCrossfeed  = 0.50f; // about -6 dB, low-passed
    static constexpr float kErLevel    = 0.55f;
    static constexpr float kTailLevel  = 0.50f;
    static constexpr float kMakeupDb   = 0.8f;  // fixed fallback when autoLevel is off (tuned on noise only)

    static constexpr int kTaps = 6;
    static constexpr double kErMsL[kTaps] = {3.7, 6.9, 11.3, 16.1, 21.9, 28.3};
    static constexpr double kErMsR[kTaps] = {4.6, 8.1, 12.9, 18.4, 24.7, 31.1};
    static constexpr float kErGain[kTaps] = {0.55f, 0.46f, 0.38f, 0.30f, 0.23f, 0.17f};
    static constexpr float kErPol[kTaps]  = {1.f, -1.f, 1.f, 1.f, -1.f, 1.f};
    static constexpr double kFdnBase[4]   = {1087, 1283, 1481, 1699}; // samples @48k

    static constexpr double kPi = 3.14159265358979323846;

    // ----------------------------------------------------------------- helpers
    static float peakGuard(float x) {
        // Soft saturator: identical below -0.7 dBFS, tanh-rounded above it.
        // Introduces (mild) harmonic distortion on the peaks it touches.
        constexpr float knee = 0.92f, room = 0.08f;
        const float ax = std::fabs(x);
        if (ax <= knee) return x;
        const float y = knee + room * std::tanh((ax - knee) / room);
        return x < 0.0f ? -y : y;
    }

    float onePoleCoef(double fc) const {
        return static_cast<float>(1.0 - std::exp(-2.0 * kPi * fc / sampleRate_));
    }

    class Biquad {
    public:
        void makeLowShelf(double sr, double f, double gainDb) {
            const double A = std::pow(10.0, gainDb / 40.0);
            const double w = 2.0 * kPi * f / sr, c = std::cos(w);
            const double al = std::sin(w) / (2.0 * 0.7071);
            const double sA = 2.0 * std::sqrt(A) * al;
            set(A * ((A + 1) - (A - 1) * c + sA),
                2 * A * ((A - 1) - (A + 1) * c),
                A * ((A + 1) - (A - 1) * c - sA),
                (A + 1) + (A - 1) * c + sA,
                -2 * ((A - 1) + (A + 1) * c),
                (A + 1) + (A - 1) * c - sA);
        }
        void makeHighShelf(double sr, double f, double gainDb) {
            const double A = std::pow(10.0, gainDb / 40.0);
            const double w = 2.0 * kPi * f / sr, c = std::cos(w);
            const double al = std::sin(w) / (2.0 * 0.7071);
            const double sA = 2.0 * std::sqrt(A) * al;
            set(A * ((A + 1) + (A - 1) * c + sA),
                -2 * A * ((A - 1) + (A + 1) * c),
                A * ((A + 1) + (A - 1) * c - sA),
                (A + 1) - (A - 1) * c + sA,
                2 * ((A - 1) - (A + 1) * c),
                (A + 1) - (A - 1) * c - sA);
        }
        void makePeak(double sr, double f, double q, double gainDb) {
            const double A = std::pow(10.0, gainDb / 40.0);
            const double w = 2.0 * kPi * f / sr, c = std::cos(w);
            const double al = std::sin(w) / (2.0 * q);
            set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
        }
        void makeLowpass(double sr, double f, double q) {
            const double w = 2.0 * kPi * f / sr, c = std::cos(w);
            const double al = std::sin(w) / (2.0 * q);
            set((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al);
        }
        void makeHighpass(double sr, double f, double q) {
            const double w = 2.0 * kPi * f / sr, c = std::cos(w);
            const double al = std::sin(w) / (2.0 * q);
            set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
        }
        float processL(float x) { return run(x, z1_[0], z2_[0]); }
        float processR(float x) { return run(x, z1_[1], z2_[1]); }
        void reset() { z1_[0] = z1_[1] = z2_[0] = z2_[1] = 0.0f; }

    private:
        void set(double b0, double b1, double b2, double a0, double a1, double a2) {
            b0_ = static_cast<float>(b0 / a0);
            b1_ = static_cast<float>(b1 / a0);
            b2_ = static_cast<float>(b2 / a0);
            a1_ = static_cast<float>(a1 / a0);
            a2_ = static_cast<float>(a2 / a0);
        }
        float run(float x, float& z1, float& z2) {
            const float y = b0_ * x + z1;
            z1 = b1_ * x - a1_ * y + z2;
            z2 = b2_ * x - a2_ * y;
            return y;
        }
        float b0_ = 1, b1_ = 0, b2_ = 0, a1_ = 0, a2_ = 0;
        float z1_[2] = {0, 0}, z2_[2] = {0, 0};
    };

    class Delay {
    public:
        void init(std::size_t minSize) {
            std::size_t n = 16;
            while (n < minSize) n <<= 1;
            buf_.assign(n, 0.0f);
            mask_ = n - 1;
            w_ = 0;
        }
        void clear() { std::fill(buf_.begin(), buf_.end(), 0.0f); w_ = 0; }
        void push(float x) { w_ = (w_ + 1) & mask_; buf_[w_] = x; }
        // d = 0 returns the newest sample; fractional d is linearly interpolated.
        float read(float d) const {
            const std::size_t i = static_cast<std::size_t>(d);
            const float f = d - static_cast<float>(i);
            const float a = buf_[(w_ - i) & mask_];
            const float b = buf_[(w_ - i - 1) & mask_];
            return a + f * (b - a);
        }
        float readInt(std::size_t d) const { return buf_[(w_ - d) & mask_]; }
    private:
        std::vector<float> buf_;
        std::size_t mask_ = 0, w_ = 0;
    };

    // ------------------------------------------------------------------- state
    double sampleRate_ = 48000.0;
    float smoothCoef_ = 0.001f;

    std::atomic<float> targetAir_{0.0f}, targetSoft_{1.0f}, targetRoom_{1.0f};
    std::atomic<bool> peakGuard_{true}, autoLevel_{true};
    float air_ = 0.0f, soft_ = 1.0f, room_ = 1.0f, makeup_ = 1.0f;

    float lvlHpCoef_ = 0.025f, lvlCoef_ = 0.0001f, autoCoef_ = 0.0001f;
    float lpInL_ = 0, lpInR_ = 0, lpOutL_ = 0, lpOutR_ = 0;
    float pIn_ = 0, pOut_ = 0, autoGain_ = 1.0f;

    Biquad lowShelf_, elevDip_, highShelf_, wetHp_, wetLp_;

    Delay inL_, inR_, xfL_, xfR_;
    float xfeedLpCoef_ = 0.2f, itdSamples_ = 13.0f;
    float xfeedLpL_ = 0.0f, xfeedLpR_ = 0.0f;

    float erDelayL_[kTaps] = {}, erDelayR_[kTaps] = {};
    float fdnFeedDelay_ = 432.0f;

    std::array<Delay, 4> fdn_;
    std::array<std::size_t, 4> fdnLen_{};
    std::array<float, 4> fdnGain_{};
    std::array<float, 4> fdnDamp_{};
    float fdnDampCoef_ = 0.4f;

    float denormalSign_ = 1.0f;
};

} // namespace auralis::dsp
