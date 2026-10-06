// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <thread>

namespace camsure {
struct ZoomState {
 uint32_t ssrc = 0, status = 4;
 uint64_t nonce = 0;
 float minimum = 0, maximum = 0, requested = 1, submitted = 1, reported = 0;
 bool available() const { return nonce && status != 1 && status != 4 && maximum > minimum && minimum > 0; }
 std::string describe() const;
};
// Per-source local IPC client. Network ownership stays with the selected receiver.
class ZoomControl {
 std::atomic<bool> stop{false};
 mutable std::mutex mutex;
 std::thread worker;
 ZoomState current;
 uint64_t sampled_at = 0, pending_at = 0;
 std::optional<std::array<uint8_t, 64>> pending;
 void run(std::string pipe) noexcept;
public:
 explicit ZoomControl(std::string pipe);
 ~ZoomControl();
 ZoomState state() const;
 bool set_zoom(float value);
};
}
