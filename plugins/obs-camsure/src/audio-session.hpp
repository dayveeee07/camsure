// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <obs-module.h>
#include <atomic>
#include <memory>
#include <thread>
#include <string>
#include "stream-clock.hpp"
namespace camsure {
class AudioSession {
 obs_source_t *source;
 std::string pipe_name;
 std::shared_ptr<StreamClock> clock;
 std::atomic<bool> stop{false};
 std::atomic<bool> failed{false};
 std::atomic<uint64_t> last_submitted{0};
 std::thread worker;
 void run() noexcept;
public:
 AudioSession(obs_source_t *, const std::string &, std::shared_ptr<StreamClock>);
 ~AudioSession();
 std::string status() const;
};
}
