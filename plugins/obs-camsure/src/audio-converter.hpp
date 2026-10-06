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
public:
 void reset() { phase = 0; step = 1; window_us = 0; window_blocks = 0; }
 double input_step() const { return step; }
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
   result.push_back(mute ? 0.0f : float((left * (1 - fraction) + right * fraction) / 32768.0));
   phase += step;
  }
  phase -= 480;
  return result;
 }
};
}
