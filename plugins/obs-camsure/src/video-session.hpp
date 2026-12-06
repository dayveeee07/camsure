// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <obs-module.h>
#include <atomic>
#include <thread>
#include <string>
#include <mutex>
#include <optional>
#include "video-decoder.hpp"
#include "stream-clock.hpp"

namespace camsure {
class VideoSession {
 obs_source_t *source;
 std::string pipe_name;
 std::shared_ptr<StreamClock> clock;
 std::atomic<bool> stop{false};
 std::thread worker;
 struct PendingFrame {
  DecodedVideoFrame frame;
  uint64_t obs_timestamp;
  int64_t available_qpc;
  uint64_t session;
 };
 std::mutex frame_mutex;
 std::optional<PendingFrame> latest;
 std::atomic<uint64_t> submitted{0}, stale{0}, replaced{0};
 std::atomic<double> max_frame_age{0}, max_output_ms{0};
 std::atomic<bool> clear_output{false};
 std::atomic<uint64_t> last_presented{0};
 std::atomic<bool> failed{false};
 std::atomic<uint32_t> current_width{0}, current_height{0};
 std::atomic<int> current_backend{0};
 void run() noexcept;
public:
 VideoSession(obs_source_t *, std::string, std::shared_ptr<StreamClock> = {});
 ~VideoSession();
 uint64_t present(); // OBS video tick; returns the epoch of newly submitted video.
 uint64_t last_frame_time() const { return last_presented.load(); }
 uint32_t frame_width() const { return current_width.load(); }
 uint32_t frame_height() const { return current_height.load(); }
 const char *decoder_backend() const
 {
  const int backend = current_backend.load();
  return backend == 1 ? "D3D11VA" : backend == 2 ? "Software" : "";
 }
 bool has_failed() const { return failed.load(); }
 VideoSession(const VideoSession &) = delete;
 VideoSession &operator=(const VideoSession &) = delete;
};
}
