// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <string_view>
#include <vector>

namespace camsure::wireless {

using Time = std::chrono::steady_clock::time_point;
constexpr size_t max_datagram = 1200;
constexpr size_t lease_message_size = 96;
constexpr size_t keyframe_request_size = 24;
constexpr size_t nack_request_size = 24;

enum class LatencyProfile { UltraLow, Balanced, Stable };
enum class VideoCodec { H264, HEVC };

std::array<uint8_t, keyframe_request_size> make_keyframe_request(
 uint32_t ssrc, uint32_t sequence, uint8_t reason = 1);

struct NackRequest {
 uint32_t ssrc = 0;
 uint32_t feedback_seq = 0;
 uint32_t jitter_us = 0;
 uint16_t loss_permille = 0;
 std::vector<uint16_t> missing;
};

std::array<uint8_t, nack_request_size> make_nack_request(
 uint32_t ssrc, uint32_t feedback_seq, const std::vector<uint16_t> &missing,
 uint16_t loss_permille = 0, uint32_t jitter_us = 0);

std::optional<NackRequest> parse_nack_request(const uint8_t *data, size_t size);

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
 VideoCodec codec = VideoCodec::H264;
 std::vector<uint8_t> avcc;
 std::vector<uint8_t> vps, sps, pps;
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
 void begin(VideoCodec codec, uint32_t timestamp, std::optional<int64_t> pts, Time now);
 bool payload(const uint8_t *data, size_t size);
 bool payload_h264(const uint8_t *data, size_t size);
 bool payload_hevc(const uint8_t *data, size_t size);
 bool add_nal(const uint8_t *data, size_t size);
 bool append(const uint8_t *data, size_t size);
 bool finish_nal(size_t offset);
 std::optional<AccessUnit> finish();
 std::optional<uint16_t> last_sequence;
 std::optional<uint32_t> timestamp, clock_origin;
 std::optional<int64_t> source_pts, last_pts;
 int64_t rtp_pts_us = 0;
 Time started;
 VideoCodec active_codec = VideoCodec::H264, unit_codec = VideoCodec::H264;
 bool waiting_for_keyframe = true, damaged = false, closed = false;
 bool keyframe = false, has_picture = false;
 bool keyframe_needed = false;
 std::optional<Time> last_keyframe_request;
 uint32_t keyframe_sequence = 0;
 std::optional<size_t> fragment;
 std::vector<uint8_t> bytes, unit_vps, unit_sps, unit_pps, vps, sps, pps;
};

// Bounded RTP sequence reorder & CSNK selective NACK controller in front of H264Reassembler.
class RtpReorderBuffer {
public:
 explicit RtpReorderBuffer(LatencyProfile profile = LatencyProfile::Balanced);
 void set_profile(LatencyProfile profile);
 void reset();
 bool has_pending_gap() const { return !buffered.empty(); }
 std::vector<AccessUnit> push(H264Reassembler &reassembler, const uint8_t *data, size_t size, Time now);
 std::vector<AccessUnit> flush_due(H264Reassembler &reassembler, Time now);
 std::optional<std::array<uint8_t, nack_request_size>> consume_nack_or_telemetry(uint32_t ssrc, Time now);

 uint64_t reordered_delivered() const { return reordered_count; }
 uint64_t nack_repaired() const { return repaired_count; }
 uint64_t duplicates_ignored() const { return duplicate_count; }
 uint64_t nacks_sent() const { return nack_sent_count; }
 uint16_t loss_permille() const { return current_loss_permille; }
 uint32_t jitter_us() const;

private:
 struct BufferedPacket {
  std::vector<uint8_t> bytes;
  Time received;
 };

 std::chrono::milliseconds hold_duration() const;
 size_t max_packets() const;
 void reset_stream(uint32_t ssrc, uint16_t initial_seq, Time now);
 void drain_contiguous(H264Reassembler &reassembler, Time now, std::vector<AccessUnit> &out);
 bool advance_past_next_gap(H264Reassembler &reassembler, Time now, std::vector<AccessUnit> &out);
 void update_gap_start();
 void update_metrics(uint32_t rtp_ts, Time now, uint64_t rx, uint64_t lost, bool update_jitter);
 void maybe_expire_window(Time now);

 LatencyProfile profile = LatencyProfile::Balanced;
 std::map<uint16_t, BufferedPacket> buffered;
 std::map<uint16_t, Time> nacked_at;
 std::optional<uint32_t> current_ssrc;
 uint16_t expected_seq = 0;
 bool has_expected = false;
 std::optional<Time> gap_since;

 bool has_prev_arrival = false;
 Time prev_arrival{};
 uint32_t prev_rtp_ts = 0;
 double jitter_90k = 0.0;

 std::optional<Time> window_start;
 uint64_t window_rx = 0;
 uint64_t window_lost = 0;
 uint16_t current_loss_permille = 0;

 uint32_t feedback_seq = 0;
 std::optional<Time> last_telemetry;
 bool greeting_pending = false;

 uint64_t reordered_count = 0;
 uint64_t repaired_count = 0;
 uint64_t duplicate_count = 0;
 uint64_t nack_sent_count = 0;
};
}
