// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include "camera-dock-types.hpp"
#include "crew-channel.hpp"
#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <vector>

namespace camsure {
// Per-source local IPC client. Network ownership stays with the selected receiver.
class ZoomControl {
 std::atomic<bool> stop{false};
 mutable std::mutex mutex;
 std::thread worker;
 ZoomState current;
 PhoneTelemetry current_telemetry;
 RemoteCapabilities current_caps;
 RemoteControlState current_controls;
 TallyState target_tally = TallyState::Unknown;
 CrewStatus current_crew;
 CrewChannel crew;
 uint32_t identify_seq = 0;
 std::string identify_name;
 uint64_t sampled_at = 0, pending_at = 0;
 std::optional<std::array<uint8_t, 64>> pending;
 std::optional<float> pending_zoom_value;
 struct PendingCmd {
  std::string cmd;
  std::string val;
  uint32_t ssrc = 0;
  uint64_t nonce = 0;
  uint64_t queued_at = 0;
 };
 std::vector<PendingCmd> pending_cmds;
 uint32_t pending_zoom_ssrc = 0;
 uint64_t pending_zoom_nonce = 0;
 void run(std::string pipe) noexcept;
public:
 explicit ZoomControl(std::string pipe);
 ~ZoomControl();
 ZoomState state() const;
 PhoneTelemetry telemetry() const;
 RemoteCapabilities capabilities() const;
 RemoteControlState controls() const;
 CrewStatus crew_status(const ZoomState &expected) const;
 uint32_t set_cue(CueMode mode, const std::string &text, const ZoomState &expected);
 void set_tally(TallyState tally);
 void trigger_identify(std::string slot_name);
 bool set_zoom(float value, const ZoomState *expected = nullptr);
 bool send_command(std::string cmd, std::string value, uint32_t expected_ssrc, uint64_t expected_nonce);
};
}
