// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <cstdint>
#include <mutex>
#include <optional>

namespace camsure {
// One per OBS source. Video recovery within an epoch never shifts audio time.
class StreamClock {
 std::mutex mutex;
 uint64_t session = 0, obs_origin = 0;
 int64_t pts_origin = 0;
 bool ready = false;
public:
 void reset() { std::lock_guard<std::mutex> lock(mutex); ready = false; }
 void anchor(uint64_t epoch, int64_t pts, uint64_t now) {
  std::lock_guard<std::mutex> lock(mutex);
  if (!ready || session != epoch) { session = epoch; pts_origin = pts; obs_origin = now; ready = true; }
 }
 std::optional<uint64_t> reanchor_drift(uint64_t epoch, int64_t pts, uint64_t obs_ns) {
  std::lock_guard<std::mutex> lock(mutex);
  if (!ready || session != epoch) return {};
  pts_origin = pts;
  obs_origin = obs_ns;
  return obs_origin;
 }
 std::optional<uint64_t> map(uint64_t epoch, int64_t pts) {
  std::lock_guard<std::mutex> lock(mutex);
  if (!ready || session != epoch || pts < pts_origin) return {};
  const auto delta = uint64_t(pts - pts_origin);
  if (delta > (UINT64_MAX - obs_origin) / 1000) return {};
  return obs_origin + delta * 1000;
 }
};
}
