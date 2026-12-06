// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <obs-module.h>
#include <atomic>
#include <memory>
#include <thread>
#include <string>
#include <condition_variable>
#include "stream-clock.hpp"
namespace camsure {
class AudioSession {
 obs_source_t *source;
 std::string camera_uuid;
 std::string pipe_name;
 std::shared_ptr<StreamClock> clock;
 int latency_profile = 1; // 0 = ultra-low, 1 = balanced, 2 = stable
 std::atomic<bool> stop{false};
 std::atomic<bool> enabled{true};
 std::mutex pause_mutex;
 std::condition_variable wake;
 std::atomic<bool> failed{false};
 std::atomic<uint64_t> last_submitted{0};
 std::thread worker;
 void run() noexcept;
public:
 AudioSession(obs_source_t *, const std::string &, std::shared_ptr<StreamClock>, int latency_profile = 1);
 ~AudioSession();
 void set_enabled(bool);
 std::string status(bool video_ready) const;
};
}
