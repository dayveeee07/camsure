// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <array>
#include <vector>
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace camsure {
// One continuous interpolation phase. PTS estimates rate over one-second
// windows; it never determines an individual PCM block's stretch factor.
class AudioConverter {
 double phase = 0, step = 1;
 int64_t window_us = 0;
 unsigned window_blocks = 0;
 size_t fade_in_remaining = 0, fade_in_total = 0;
public:
 void reset() { phase = 0; step = 1; window_us = 0; window_blocks = 0; fade_in_remaining = 0; fade_in_total = 0; }
 void arm_fade_in(size_t samples = 144) { fade_in_total = fade_in_remaining = samples; }
 double input_step() const { return step; }
 static std::vector<float> conceal_gap(const std::array<int16_t, 480> &previous,
     size_t total_frames, bool previous_muted, size_t fade_out_samples = 144) {
  std::vector<float> out(total_frames, 0.0f);
  if (previous_muted || total_frames == 0) return out;
  const size_t valid = std::min(total_frames, size_t(480));
  for (size_t i = 0; i < valid; ++i)
   out[i] = float(previous[i]) / 32768.0f;
  if (total_frames > valid && fade_out_samples > 0) {
   const size_t fade = std::min(valid, fade_out_samples);
   const size_t start = valid - fade;
   for (size_t k = 0; k < fade; ++k) {
    const float gain = float(fade - 1 - k) / float(fade);
    out[start + k] *= gain;
   }
  }
  return out;
 }
 std::vector<float> convert(const std::array<int16_t, 480> &a,
     const std::array<int16_t, 480> &b, int64_t delta_us, bool mute, bool next_mute) {
  window_us += delta_us;
  if (++window_blocks == 100) {
   const double estimate = 100.0 * 480.0 / (double(window_us) * .048);
   // Unsupported clock jumps remain the session's responsibility. Limit both
   // drift and rate slew; transient timestamp error cannot modulate each block.
   const double target = std::clamp(estimate, .998, 1.002);
   step += std::clamp((target - step) * .1, -.00002, .00002);
   window_us = 0; window_blocks = 0;
  }
  std::vector<float> result;
  result.reserve(482);
  while (phase < 480) {
   const size_t i = std::min(size_t(phase), size_t(479));
   const double fraction = phase - double(i);
   const double left = mute ? 0 : a[i];
   const double right = i < 479 ? (mute ? 0 : a[i + 1]) : (next_mute ? 0 : b[0]);
   float gain = 1.0f;
   if (fade_in_remaining > 0) {
    gain = float(fade_in_total - fade_in_remaining) / float(fade_in_total);
    --fade_in_remaining;
   }
   result.push_back(mute ? 0.0f : float((left * (1 - fraction) + right * fraction) / 32768.0) * gain);
   phase += step;
  }
  phase -= 480;
  return result;
 }
};

// Portable mono/stereo float planar converter supporting 10 ms (480) and 20 ms (960) blocks.
class PlanarAudioConverter {
 double phase = 0, step = 1;
 int64_t window_us = 0;
 size_t window_frames = 0;
 size_t fade_in_remaining = 0, fade_in_total = 0;
public:
 void reset() { phase = 0; step = 1; window_us = 0; window_frames = 0; fade_in_remaining = 0; fade_in_total = 0; }
 void arm_fade_in(size_t samples = 144) { fade_in_total = fade_in_remaining = samples; }
 double input_step() const { return step; }

 static std::array<std::vector<float>, 2> conceal_gap(
     const std::array<std::vector<float>, 2> &previous,
     uint8_t channels, size_t total_frames, bool previous_muted, size_t fade_out_samples = 144) {
  std::array<std::vector<float>, 2> out;
  const uint8_t ch_count = channels == 2 ? 2 : 1;
  for (uint8_t ch = 0; ch < ch_count; ++ch) {
   out[ch].assign(total_frames, 0.0f);
   if (previous_muted || total_frames == 0 || previous[ch].empty()) continue;
   const size_t valid = std::min(total_frames, previous[ch].size());
   std::copy_n(previous[ch].data(), valid, out[ch].data());
   if (total_frames > valid && fade_out_samples > 0) {
    const size_t fade = std::min(valid, fade_out_samples);
    const size_t start = valid - fade;
    for (size_t k = 0; k < fade; ++k) {
     const float gain = float(fade - 1 - k) / float(fade);
     out[ch][start + k] *= gain;
    }
   }
  }
  return out;
 }

 std::array<std::vector<float>, 2> convert(
     const std::array<std::vector<float>, 2> &a,
     const std::array<std::vector<float>, 2> &b,
     uint8_t channels, int64_t delta_us, bool mute, bool next_mute) {
  const uint8_t ch_count = channels == 2 ? 2 : 1;
  const size_t block_frames = a[0].size();
  std::array<std::vector<float>, 2> result;
  if (block_frames == 0) return result;
  window_us += delta_us;
  window_frames += block_frames;
  if (window_frames >= 48000 && window_us > 0) {
   const double estimate = double(window_frames) / (double(window_us) * .048);
   const double target = std::clamp(estimate, .998, 1.002);
   step += std::clamp((target - step) * .1, -.00002, .00002);
   window_us = 0;
   window_frames = 0;
  }
  for (uint8_t ch = 0; ch < ch_count; ++ch)
   result[ch].reserve(block_frames + 4);
  const double limit = double(block_frames);
  while (phase < limit) {
   const size_t i = std::min(size_t(phase), block_frames - 1);
   const double fraction = phase - double(i);
   float gain = 1.0f;
   if (fade_in_remaining > 0) {
    gain = float(fade_in_total - fade_in_remaining) / float(fade_in_total);
    --fade_in_remaining;
   }
   for (uint8_t ch = 0; ch < ch_count; ++ch) {
    if (mute) {
     result[ch].push_back(0.0f);
    } else {
     const double left = i < a[ch].size() ? a[ch][i] : 0.0;
     const double right = (i + 1 < a[ch].size()) ? a[ch][i + 1]
         : (next_mute || b[ch].empty() ? 0.0 : b[ch][0]);
     result[ch].push_back(float(left * (1.0 - fraction) + right * fraction) * gain);
    }
   }
   phase += step;
  }
  phase -= limit;
  return result;
 }
};
}
