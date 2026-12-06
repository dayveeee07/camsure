// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "../src/camera-dock-types.hpp"
#include "../src/crew-channel.hpp"

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <vector>

namespace camsure::control {

constexpr uint32_t csc2_magic = 0x43534332; // "CSC2"
constexpr uint32_t csz1_magic = 0x43535a31; // "CSZ1"
constexpr uint16_t csc2_version = 1;
constexpr size_t csc2_header_size = 16;
constexpr size_t csc2_max_payload = 1024;

constexpr uint16_t type_hello = 1;
constexpr uint16_t type_status = 2;
constexpr uint16_t type_command = 3;
constexpr uint16_t type_ack = 4;
constexpr uint16_t type_poll = 5;

struct FrameV2 {
 uint16_t type = 0;
 uint32_t ssrc = 0;
 std::map<std::string, std::string> fields;
};

struct PhoneHealth {
 bool connected = false;
 int battery_pct = -1;
 bool charging = false;
 float temp_c = -1.0f;
 int thermal = -1;
 float fps = 0.0f;
 int bitrate_kbps = 0;
 std::string lens;
 std::string format_summary() const;
 camsure::PhoneTelemetry to_telemetry() const;
};

std::string sanitize_value(const std::string &raw, size_t max_bytes);
std::vector<uint8_t> encode_frame(uint16_t type, uint32_t ssrc, const std::map<std::string, std::string> &fields);
// Returns bytes consumed if complete, 0 if more bytes needed, or nullopt on protocol error.
std::optional<size_t> try_parse_frame(const uint8_t *data, size_t size, FrameV2 &out);

class ControlSession {
public:
 bool active() const { return established; }
 uint32_t ssrc() const { return stream_ssrc; }
 uint64_t nonce() const { return session_nonce; }
 PhoneHealth health() const { return current_health; }
 camsure::ZoomState zoom() const { return current_zoom; }
 camsure::RemoteCapabilities capabilities() const { return current_caps; }
 camsure::RemoteControlState controls() const { return current_controls; }
 CrewStatus crew_status() const { return current_crew; }

 void reset();
 // Validates HELLO/STATUS/ACK from the phone and returns true if accepted.
 bool on_phone_frame(const FrameV2 &frame);
 std::vector<uint8_t> make_poll(int tally, uint32_t identify_seq, const std::string &identify_name,
  std::optional<std::string_view> cue = std::nullopt);
 std::vector<uint8_t> make_command(int tally, uint32_t identify_seq, const std::string &identify_name,
  uint32_t req_id, const std::string &cmd, const std::string &val, std::optional<float> zoom_req = std::nullopt,
  std::optional<std::string_view> cue = std::nullopt);

private:
 bool established = false;
 uint32_t stream_ssrc = 0;
 uint64_t session_nonce = 0;
 PhoneHealth current_health;
 camsure::ZoomState current_zoom;
 camsure::RemoteCapabilities current_caps;
 camsure::RemoteControlState current_controls;
 CrewStatus current_crew;

 std::map<std::string, std::string> tally_fields(int tally, uint32_t identify_seq, const std::string &identify_name,
  std::optional<std::string_view> cue) const;
};

enum class HandshakeAction { accepted, pending, rejected };

class ControlHandshake {
public:
 using Clock = std::chrono::steady_clock;
 static constexpr auto hello_wait_limit = std::chrono::milliseconds(1500);

 void reset();
 bool has_pending() const { return pending_hello.has_value(); }
 std::optional<uint32_t> pending_ssrc() const
 {
  return pending_hello ? std::optional<uint32_t>(pending_hello->ssrc) : std::nullopt;
 }
 HandshakeAction receive(ControlSession &session, const FrameV2 &frame, bool stream_owned, Clock::time_point now);
 HandshakeAction poll_pending(ControlSession &session, bool stream_owned, Clock::time_point now);

private:
 std::optional<FrameV2> pending_hello;
 Clock::time_point pending_since{};
};

}
