// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <string_view>
#include <vector>

namespace camsure::wireless {

using Time = std::chrono::steady_clock::time_point;
constexpr size_t max_datagram = 1200;
constexpr size_t lease_message_size = 96;
constexpr size_t keyframe_request_size = 24;

std::array<uint8_t, keyframe_request_size> make_keyframe_request(
 uint32_t ssrc, uint32_t sequence, uint8_t reason = 1);

class Slot {
public:
 explicit Slot(std::string_view id);
 static bool is_message(const uint8_t *data, size_t size);
 std::optional<std::array<uint8_t, lease_message_size>> reply(
  const uint8_t *data, size_t size, uint32_t peer, Time now, bool presented);
 bool accepts(const uint8_t *data, size_t size, uint32_t peer) const;
 bool owns_peer(uint32_t peer) const;
 bool owns_stream(uint32_t peer, uint32_t ssrc) const;
 bool expire(Time now);
 bool reserved() const { return owner.has_value(); }
 uint64_t generation() const { return epoch; }

private:
 struct Owner {
  uint32_t peer;
  std::array<uint8_t, 36> identity;
  Time expires;
 };
 std::array<uint8_t, 32> id;
 std::optional<Owner> owner;
 uint64_t epoch = 0;
};

struct AccessUnit {
 std::vector<uint8_t> avcc;
 std::vector<uint8_t> sps, pps;
 int64_t pts_us = 0;
 bool keyframe = false;
 bool discontinuity = false;
};

// One bounded access unit in flight. After loss, resume at an IDR with SPS/PPS.
class H264Reassembler {
public:
 std::optional<AccessUnit> receive(const uint8_t *data, size_t size, Time now);
 void expire(Time now);
 std::optional<std::array<uint8_t, keyframe_request_size>> consume_keyframe_request(
  uint32_t ssrc, Time now, bool force_decode_error = false);

private:
 void begin(uint32_t timestamp, std::optional<int64_t> pts, Time now);
 bool payload(const uint8_t *data, size_t size);
 bool add_nal(const uint8_t *data, size_t size);
 bool append(const uint8_t *data, size_t size);
 bool finish_nal(size_t offset);
 std::optional<AccessUnit> finish();
 std::optional<uint16_t> last_sequence;
 std::optional<uint32_t> timestamp, clock_origin;
 std::optional<int64_t> source_pts, last_pts;
 int64_t rtp_pts_us = 0;
 Time started;
 bool waiting_for_keyframe = true, damaged = false, closed = false;
 bool keyframe = false, has_picture = false;
 bool keyframe_needed = false;
 std::optional<Time> last_keyframe_request;
 uint32_t keyframe_sequence = 0;
 std::optional<size_t> fragment;
 std::vector<uint8_t> bytes, unit_sps, unit_pps, sps, pps;
};
}
