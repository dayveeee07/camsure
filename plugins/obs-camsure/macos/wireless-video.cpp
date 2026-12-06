// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-video.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <stdexcept>

using namespace std::chrono_literals;

namespace camsure::wireless {
namespace {
constexpr size_t max_access_unit = 4 * 1024 * 1024;
constexpr size_t max_parameter_set = 64 * 1024;

uint16_t be16(const uint8_t *p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }
uint32_t be32(const uint8_t *p) { return (uint32_t(be16(p)) << 16) | be16(p + 2); }
void write_be16(uint8_t *p, uint16_t v) { p[0] = uint8_t(v >> 8); p[1] = uint8_t(v); }
void write_be32(uint8_t *p, uint32_t v) {
 p[0] = uint8_t(v >> 24); p[1] = uint8_t(v >> 16); p[2] = uint8_t(v >> 8); p[3] = uint8_t(v);
}

unsigned popcount16(uint16_t v)
{
 unsigned c = 0;
 while (v) { c += (v & 1u); v >>= 1; }
 return c;
}

struct Packet {
 VideoCodec codec;
 const uint8_t *payload;
 size_t size;
 uint16_t sequence;
 uint32_t timestamp;
 bool marker;
 std::optional<int64_t> pts;
};

std::optional<Packet> parse_rtp(const uint8_t *data, size_t size)
{
 if (size < 12 || size > max_datagram || data[0] >> 6 != 2)
  return {};
 const int pt = data[1] & 127;
 if (pt != 96 && pt != 97) return {};
 const VideoCodec codec = pt == 97 ? VideoCodec::HEVC : VideoCodec::H264;
 size_t offset = 12 + size_t(data[0] & 15) * 4;
 if (offset >= size) return {};
 if (data[0] & 0x20) {
  const size_t padding = data[size - 1];
  if (!padding || padding >= size - offset) return {};
  size -= padding;
 }
 Packet packet{codec, nullptr, 0, be16(data + 2), be32(data + 4), (data[1] & 0x80) != 0, {}};
 if (data[0] & 0x10) {
  if (size - offset < 4) return {};
  const auto profile = be16(data + offset);
  const size_t end = offset + 4 + size_t(be16(data + offset + 2)) * 4;
  if (end >= size) return {};
  offset += 4;
  if (profile == 0xbede) {
   while (offset < end) {
    const auto header = data[offset++];
    if (!header) continue;
    if (header >> 4 == 15) break;
    const size_t length = 1 + size_t(header & 15);
    if (length > end - offset) return {};
    if (header >> 4 == 1 && length == 8) {
     const auto pts = (uint64_t(be32(data + offset)) << 32) | be32(data + offset + 4);
     if (packet.pts || pts > uint64_t(std::numeric_limits<int64_t>::max())) return {};
     packet.pts = int64_t(pts);
    }
    offset += length;
   }
  }
  offset = end;
 }
 packet.payload = data + offset;
 packet.size = size - offset;
 return packet;
}
}

Slot::Slot(std::string_view value)
{
 if (value.size() != id.size() || value.find_first_not_of("0123456789abcdef") != std::string_view::npos)
  throw std::invalid_argument("Invalid CamSure source UUID");
 std::copy(value.begin(), value.end(), id.begin());
}

bool Slot::is_message(const uint8_t *data, size_t size)
{
 return size >= 4 && std::memcmp(data, "CSWS", 4) == 0;
}

std::optional<std::array<uint8_t, lease_message_size>> Slot::reply(
 const uint8_t *data, size_t size, uint32_t peer, Time now, bool presented)
{
 if (size != lease_message_size || !is_message(data, size) || data[4] != 1 ||
     data[5] < 1 || data[5] > 5 || data[6] || data[7] || be32(data + 92))
  return {};
 expire(now);
 const bool matches_owner = owner && owner->peer == peer &&
  std::equal(owner->identity.begin(), owner->identity.end(), data + 56);
 uint8_t status = owner ? 2 : 4;
 if (data[5] == 1) status = owner ? 2 : 0;
 else if (!std::equal(id.begin(), id.end(), data + 24)) status = 3;
 else if (data[5] == 2 && (!owner || matches_owner)) {
  if (!owner) {
   Owner claimed{peer, {}, now + 5s};
   std::copy_n(data + 56, claimed.identity.size(), claimed.identity.begin());
   owner = claimed;
   ++epoch;
  }
  owner->expires = now + 5s;
  status = 1;
 } else if ((data[5] == 3 || data[5] == 5) && matches_owner) {
  owner->expires = now + 5s;
  status = data[5] == 5 && presented ? 5 : 1;
 } else if (data[5] == 4 && matches_owner) {
  owner.reset();
  ++epoch;
  status = 0;
 }
 std::array<uint8_t, lease_message_size> response;
 std::copy_n(data, response.size(), response.begin());
 std::copy(id.begin(), id.end(), response.begin() + 24);
 response[5] |= 0x80;
 response[6] = status;
 return response;
}

bool Slot::accepts(const uint8_t *data, size_t size, uint32_t peer) const
{
 const int pt = size >= 12 ? (data[1] & 127) : 0;
 return size >= 12 && size <= max_datagram && data[0] >> 6 == 2 &&
  (pt == 96 || pt == 97) && owns_stream(peer, be32(data + 8));
}

bool Slot::owns_peer(uint32_t peer) const
{
 return owner && owner->peer == peer;
}

bool Slot::owns_stream(uint32_t peer, uint32_t ssrc) const
{
 return owns_peer(peer) && be32(owner->identity.data() + 32) == ssrc;
}

bool Slot::expire(Time now)
{
 if (!owner || now < owner->expires) return false;
 owner.reset();
 ++epoch;
 return true;
}

std::array<uint8_t, keyframe_request_size> make_keyframe_request(
 uint32_t ssrc, uint32_t sequence, uint8_t reason)
{
 std::array<uint8_t, keyframe_request_size> out{};
 std::memcpy(out.data(), "CSKF", 4);
 out[4] = 1;
 out[5] = reason == 2 ? 2 : 1;
 const uint32_t safe_seq = sequence ? sequence : 1;
 write_be32(out.data() + 8, ssrc);
 write_be32(out.data() + 12, safe_seq);
 return out;
}

std::array<uint8_t, nack_request_size> make_nack_request(
 uint32_t ssrc, uint32_t feedback_seq, const std::vector<uint16_t> &missing,
 uint16_t loss_permille, uint32_t jitter_us)
{
 std::array<uint8_t, nack_request_size> out{};
 std::memcpy(out.data(), "CSNK", 4);
 out[4] = 1;
 uint8_t count = 0;
 uint16_t base_seq = 0;
 uint16_t bitmap = 0;
 if (!missing.empty()) {
  base_seq = missing[0];
  count = 1;
  for (size_t i = 1; i < missing.size(); ++i) {
   const uint16_t delta = uint16_t(missing[i] - base_seq);
   if (delta >= 1 && delta <= 16) {
    const uint16_t bit = uint16_t(1u << (delta - 1));
    if ((bitmap & bit) == 0) {
     bitmap = uint16_t(bitmap | bit);
     ++count;
    }
   }
  }
 }
 out[5] = count;
 write_be16(out.data() + 6, std::min<uint16_t>(loss_permille, 1000));
 write_be32(out.data() + 8, ssrc);
 write_be32(out.data() + 12, feedback_seq ? feedback_seq : 1);
 write_be16(out.data() + 16, base_seq);
 write_be16(out.data() + 18, bitmap);
 write_be32(out.data() + 20, jitter_us);
 return out;
}

std::optional<NackRequest> parse_nack_request(const uint8_t *data, size_t size)
{
 if (!data || size != nack_request_size || std::memcmp(data, "CSNK", 4) != 0) return {};
 const uint8_t version = data[4];
 const uint8_t count = data[5];
 const uint16_t loss = be16(data + 6);
 const uint32_t ssrc = be32(data + 8);
 const uint32_t seq = be32(data + 12);
 const uint16_t base_seq = be16(data + 16);
 const uint16_t bitmap = be16(data + 18);
 const uint32_t jitter = be32(data + 20);
 if (version != 1 || seq == 0 || loss > 1000) return {};

 NackRequest out{ssrc, seq, jitter, loss, {}};
 if (count == 0) {
  if (base_seq != 0 || bitmap != 0) return {};
  return out;
 }
 if (count > 17 || count != 1 + popcount16(bitmap)) return {};
 out.missing.reserve(count);
 out.missing.push_back(base_seq);
 for (unsigned bit = 0; bit < 16; ++bit) {
  if ((bitmap >> bit) & 1u) out.missing.push_back(uint16_t(base_seq + 1 + bit));
 }
 return out;
}

void H264Reassembler::begin(VideoCodec codec, uint32_t value, std::optional<int64_t> pts, Time now)
{
 if (timestamp && !closed) {
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
 }
 if (active_codec != codec) {
  active_codec = codec;
  vps.clear();
  sps.clear();
  pps.clear();
  waiting_for_keyframe = true;
 }
 unit_codec = codec;
 timestamp = value;
 source_pts = pts;
 started = now;
 bytes.clear();
 unit_vps.clear();
 unit_sps.clear();
 unit_pps.clear();
 fragment.reset();
 damaged = closed = keyframe = has_picture = false;
}

bool H264Reassembler::append(const uint8_t *data, size_t size)
{
 if (size > max_access_unit - bytes.size()) return false;
 bytes.insert(bytes.end(), data, data + size);
 return true;
}

bool H264Reassembler::finish_nal(size_t offset)
{
 const auto length = bytes.size() - offset - 4;
 if (unit_codec == VideoCodec::HEVC) {
  if (length < 2) return false;
  const uint8_t b0 = bytes[offset + 4];
  const int type = (b0 >> 1) & 0x3f;
  if ((b0 & 0x80) || type > 47) return false;
  if (type == 32 || type == 33 || type == 34) {
   if (length > max_parameter_set) return false;
   auto &parameter_set = type == 32 ? unit_vps : type == 33 ? unit_sps : unit_pps;
   parameter_set.assign(bytes.data() + offset + 4, bytes.data() + bytes.size());
   // VideoToolbox receives these out of band in the HEVC format description.
   bytes.resize(offset);
   return true;
  }
  keyframe = keyframe || (type >= 16 && type <= 21);
  has_picture = has_picture || type <= 31;
  for (size_t i = 0; i < 4; ++i)
   bytes[offset + i] = uint8_t(length >> (24 - 8 * i));
  return true;
 }
 const uint8_t header = bytes[offset + 4];
 const int type = header & 31;
 if (header & 0x80 || type < 1 || type > 23) return false;
 if (type == 7 || type == 8) {
  if (length > max_parameter_set) return false;
  auto &parameter_set = type == 7 ? unit_sps : unit_pps;
  parameter_set.assign(bytes.data() + offset + 4, bytes.data() + bytes.size());
  // VideoToolbox receives these out of band in the AVC format description.
  bytes.resize(offset);
  return true;
 }
 keyframe = keyframe || type == 5;
 has_picture = has_picture || type <= 5;
 for (size_t i = 0; i < 4; ++i)
  bytes[offset + i] = uint8_t(length >> (24 - 8 * i));
 return true;
}

bool H264Reassembler::add_nal(const uint8_t *data, size_t size)
{
 constexpr uint8_t length_prefix[4]{};
 const auto offset = bytes.size();
 return size && append(length_prefix, sizeof(length_prefix)) && append(data, size) && finish_nal(offset);
}

bool H264Reassembler::payload(const uint8_t *data, size_t size)
{
 return unit_codec == VideoCodec::HEVC ? payload_hevc(data, size) : payload_h264(data, size);
}

bool H264Reassembler::payload_h264(const uint8_t *data, size_t size)
{
 if (data[0] & 0x80) return false;
 const int type = data[0] & 31;
 if (type == 28) {
  if (size < 3) return false;
  const bool start = (data[1] & 0x80) != 0, end = (data[1] & 0x40) != 0;
  if ((start && end) || (data[1] & 0x20)) return false;
  const uint8_t header = uint8_t((data[0] & 0xe0) | (data[1] & 31));
  if (start) {
   if (fragment) return false;
   fragment = bytes.size();
   const uint8_t prefix[]{0, 0, 0, 0, header};
   if (!append(prefix, sizeof(prefix))) return false;
  } else if (!fragment || bytes[*fragment + 4] != header) return false;
  if (!append(data + 2, size - 2)) return false;
  if (end) {
   const auto offset = *fragment;
   fragment.reset();
   return finish_nal(offset);
  }
  return true;
 }
 if (fragment) return false;
 if (type != 24) return add_nal(data, size);
 size_t offset = 1;
 while (size - offset >= 2) {
  const size_t length = be16(data + offset);
  offset += 2;
  if (length > size - offset || !add_nal(data + offset, length)) return false;
  offset += length;
 }
 return offset > 1 && offset == size;
}

bool H264Reassembler::payload_hevc(const uint8_t *data, size_t size)
{
 if (size < 2 || (data[0] & 0x80)) return false;
 const int type = (data[0] >> 1) & 0x3f;
 if (type == 49) {
  if (size < 4) return false;
  const uint8_t fu = data[2];
  const bool start = (fu & 0x80) != 0, end = (fu & 0x40) != 0;
  const uint8_t nal_type = fu & 0x3f;
  if ((start && end) || nal_type >= 48) return false;
  const uint8_t orig_b0 = uint8_t((data[0] & 0x81) | (nal_type << 1));
  const uint8_t orig_b1 = data[1];
  if (start) {
   if (fragment) return false;
   fragment = bytes.size();
   const uint8_t prefix[]{0, 0, 0, 0, orig_b0, orig_b1};
   if (!append(prefix, sizeof(prefix))) return false;
  } else if (!fragment || bytes[*fragment + 4] != orig_b0 || bytes[*fragment + 5] != orig_b1) return false;
  if (!append(data + 3, size - 3)) return false;
  if (end) {
   const auto offset = *fragment;
   fragment.reset();
   return finish_nal(offset);
  }
  return true;
 }
 if (fragment) return false;
 if (type != 48) return add_nal(data, size);
 size_t offset = 2;
 while (size - offset >= 2) {
  const size_t length = be16(data + offset);
  offset += 2;
  if (length < 2 || length > size - offset || !add_nal(data + offset, length)) return false;
  offset += length;
 }
 return offset > 2 && offset == size;
}

std::optional<AccessUnit> H264Reassembler::finish()
{
 closed = true;
 if (damaged || fragment) {
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
  return {};
 }
 if (!unit_vps.empty()) vps = std::move(unit_vps);
 if (!unit_sps.empty()) sps = std::move(unit_sps);
 if (!unit_pps.empty()) pps = std::move(unit_pps);
 const bool have_params = unit_codec == VideoCodec::HEVC ? (!vps.empty() && !sps.empty() && !pps.empty()) : (!sps.empty() && !pps.empty());
 if (!has_picture || (waiting_for_keyframe && !keyframe) || (keyframe && !have_params)) return {};
 if (source_pts) {
  rtp_pts_us = *source_pts;
 } else if (clock_origin) {
  // Unsigned subtraction handles the 32-bit RTP clock wrap.
  const uint32_t ticks = *timestamp - *clock_origin;
  const int64_t elapsed = int64_t(ticks) * 1000000 / 90000;
  if (ticks > 0x7fffffff || elapsed > std::numeric_limits<int64_t>::max() - rtp_pts_us) {
   waiting_for_keyframe = true;
   if (last_sequence) keyframe_needed = true;
   return {};
  }
  rtp_pts_us += elapsed;
 }
 clock_origin = timestamp;
 const auto pts = rtp_pts_us;
 if (last_pts && pts <= *last_pts) {
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
  return {};
 }
 last_pts = pts;
 AccessUnit unit{unit_codec, std::move(bytes), {}, {}, {}, pts, keyframe, waiting_for_keyframe};
 if (keyframe) {
  unit.vps = vps;
  unit.sps = sps;
  unit.pps = pps;
  keyframe_needed = false;
 }
 waiting_for_keyframe = false;
 return unit;
}

void H264Reassembler::expire(Time now)
{
 if (timestamp && !closed && now - started >= 100ms) {
  damaged = true;
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
  bytes.clear();
 }
}

std::optional<AccessUnit> H264Reassembler::receive(const uint8_t *data, size_t size, Time now)
{
 expire(now);
 const auto packet = parse_rtp(data, size);
 if (!packet) {
  if (!closed) damaged = true;
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
  return {};
 }
 const uint16_t distance = last_sequence ? uint16_t(packet->sequence - *last_sequence) : 1;
 if (!distance || distance >= 0x8000) return {};
 last_sequence = packet->sequence;
 if (!timestamp || *timestamp != packet->timestamp) begin(packet->codec, packet->timestamp, packet->pts, now);
 if (closed) return {};
 if (distance > 1 || source_pts != packet->pts || unit_codec != packet->codec) {
  damaged = true;
  keyframe_needed = true;
 }
 if (!damaged && !payload(packet->payload, packet->size)) {
  damaged = true;
  keyframe_needed = true;
 }
 if (!packet->marker) return {};
 return finish();
}

std::optional<std::array<uint8_t, keyframe_request_size>> H264Reassembler::consume_keyframe_request(
 uint32_t ssrc, Time now, bool force_decode_error)
{
 if (force_decode_error) {
  waiting_for_keyframe = true;
  keyframe_needed = true;
 }
 if (!keyframe_needed) return {};
 if (last_keyframe_request && now - *last_keyframe_request < 250ms) return {};
 last_keyframe_request = now;
 keyframe_sequence = keyframe_sequence == std::numeric_limits<uint32_t>::max() ? 1 : keyframe_sequence + 1;
 return make_keyframe_request(ssrc, keyframe_sequence, force_decode_error ? 2 : 1);
}

RtpReorderBuffer::RtpReorderBuffer(LatencyProfile p) : profile(p) {}

void RtpReorderBuffer::set_profile(LatencyProfile p) { profile = p; }

void RtpReorderBuffer::reset()
{
 buffered.clear();
 nacked_at.clear();
 current_ssrc.reset();
 expected_seq = 0;
 has_expected = false;
 gap_since.reset();
 has_prev_arrival = false;
 prev_arrival = {};
 prev_rtp_ts = 0;
 jitter_90k = 0.0;
 window_start.reset();
 window_rx = window_lost = 0;
 current_loss_permille = 0;
 last_telemetry.reset();
 greeting_pending = false;
}

std::chrono::milliseconds RtpReorderBuffer::hold_duration() const
{
 switch (profile) {
 case LatencyProfile::UltraLow: return 8ms;
 case LatencyProfile::Stable: return 45ms;
 case LatencyProfile::Balanced:
 default: return 22ms;
 }
}

size_t RtpReorderBuffer::max_packets() const
{
 switch (profile) {
 case LatencyProfile::UltraLow: return 32;
 case LatencyProfile::Stable: return 128;
 case LatencyProfile::Balanced:
 default: return 64;
 }
}

uint32_t RtpReorderBuffer::jitter_us() const
{
 const double us = std::round(jitter_90k * 1000000.0 / 90000.0);
 if (us <= 0.0) return 0;
 if (us >= double(std::numeric_limits<uint32_t>::max())) return std::numeric_limits<uint32_t>::max();
 return uint32_t(us);
}

void RtpReorderBuffer::reset_stream(uint32_t ssrc, uint16_t initial_seq, Time now)
{
 buffered.clear();
 nacked_at.clear();
 current_ssrc = ssrc;
 expected_seq = initial_seq;
 has_expected = false;
 gap_since.reset();
 has_prev_arrival = false;
 jitter_90k = 0.0;
 window_start = now;
 window_rx = window_lost = 0;
 current_loss_permille = 0;
 greeting_pending = true;
 last_telemetry.reset();
}

std::vector<AccessUnit> RtpReorderBuffer::push(H264Reassembler &reassembler, const uint8_t *data, size_t size, Time now)
{
 std::vector<AccessUnit> out;
 if (!data || size < 12 || size > max_datagram || (data[0] >> 6) != 2 || ((data[1] & 127) != 96 && (data[1] & 127) != 97)) {
  if (auto au = reassembler.receive(data, size, now)) out.push_back(std::move(*au));
  return out;
 }

 const uint16_t seq = be16(data + 2);
 const uint32_t rtp_ts = be32(data + 4);
 const uint32_t ssrc = be32(data + 8);

 if (!current_ssrc || *current_ssrc != ssrc) {
  reset_stream(ssrc, seq, now);
  update_metrics(rtp_ts, now, 1, 0, true);
  if (auto au = reassembler.receive(data, size, now)) out.push_back(std::move(*au));
  expected_seq = uint16_t(seq + 1);
  has_expected = true;
  return out;
 }

 update_metrics(rtp_ts, now, 1, 0, true);

 if (!has_expected) {
  if (auto au = reassembler.receive(data, size, now)) out.push_back(std::move(*au));
  expected_seq = uint16_t(seq + 1);
  has_expected = true;
  return out;
 }

 uint16_t forward_distance = uint16_t(seq - expected_seq);
 if (forward_distance == 0) {
  if (nacked_at.erase(seq) > 0) ++repaired_count;
  if (auto au = reassembler.receive(data, size, now)) out.push_back(std::move(*au));
  expected_seq = uint16_t(expected_seq + 1);
  drain_contiguous(reassembler, now, out);
  return out;
 }

 if (forward_distance >= 0x8000 || buffered.count(seq) != 0) {
  ++duplicate_count;
  return out;
 }

 const size_t cap = max_packets();
 while (forward_distance >= cap || buffered.size() >= cap) {
  if (!advance_past_next_gap(reassembler, now, out)) break;
  forward_distance = uint16_t(seq - expected_seq);
  if (forward_distance == 0) {
   if (nacked_at.erase(seq) > 0) ++repaired_count;
   if (auto au = reassembler.receive(data, size, now)) out.push_back(std::move(*au));
   expected_seq = uint16_t(expected_seq + 1);
   drain_contiguous(reassembler, now, out);
   return out;
  }
  if (forward_distance >= 0x8000) {
   ++duplicate_count;
   return out;
  }
 }

 buffered.emplace(seq, BufferedPacket{std::vector<uint8_t>(data, data + size), now});
 if (!gap_since) gap_since = now;
 return out;
}

std::vector<AccessUnit> RtpReorderBuffer::flush_due(H264Reassembler &reassembler, Time now)
{
 std::vector<AccessUnit> out;
 const auto hold = hold_duration();
 while (!buffered.empty() && gap_since && now - *gap_since >= hold) {
  if (!advance_past_next_gap(reassembler, now, out)) break;
 }
 maybe_expire_window(now);
 return out;
}

std::optional<std::array<uint8_t, nack_request_size>> RtpReorderBuffer::consume_nack_or_telemetry(uint32_t ssrc, Time now)
{
 if (!current_ssrc || *current_ssrc != ssrc) return {};
 if (greeting_pending) {
  greeting_pending = false;
  last_telemetry = now;
  feedback_seq = feedback_seq == std::numeric_limits<uint32_t>::max() ? 1 : feedback_seq + 1;
  return make_nack_request(ssrc, feedback_seq, {}, current_loss_permille, jitter_us());
 }

 const auto hold = hold_duration();
 if (!buffered.empty() && gap_since) {
  const auto age = now - *gap_since;
  if (age >= 2ms && age < hold) {
   uint16_t highest_offset = 0;
   for (const auto &[k, _] : buffered) {
    const uint16_t d = uint16_t(k - expected_seq);
    if (d < 0x8000 && d > highest_offset) highest_offset = d;
   }
   std::vector<uint16_t> missing;
   const size_t limit = std::min<size_t>(highest_offset, 17);
   for (size_t offset = 0; offset < limit && missing.size() < 17; ++offset) {
    const uint16_t candidate = uint16_t(expected_seq + offset);
    if (buffered.count(candidate) != 0) continue;
    const auto it = nacked_at.find(candidate);
    if (it != nacked_at.end() && now - it->second < 10ms) continue;
    missing.push_back(candidate);
   }
   if (!missing.empty()) {
    const uint16_t base = missing[0];
    std::vector<uint16_t> capped;
    for (uint16_t seq : missing) {
     if (uint16_t(seq - base) <= 16) {
      nacked_at[seq] = now;
      capped.push_back(seq);
     }
    }
    last_telemetry = now;
    feedback_seq = feedback_seq == std::numeric_limits<uint32_t>::max() ? 1 : feedback_seq + 1;
    ++nack_sent_count;
    return make_nack_request(ssrc, feedback_seq, capped, current_loss_permille, jitter_us());
   }
  }
 }

 if (!last_telemetry || now - *last_telemetry >= 500ms) {
  last_telemetry = now;
  feedback_seq = feedback_seq == std::numeric_limits<uint32_t>::max() ? 1 : feedback_seq + 1;
  return make_nack_request(ssrc, feedback_seq, {}, current_loss_permille, jitter_us());
 }
 return {};
}

void RtpReorderBuffer::drain_contiguous(H264Reassembler &reassembler, Time now, std::vector<AccessUnit> &out)
{
 while (true) {
  const auto it = buffered.find(expected_seq);
  if (it == buffered.end()) break;
  ++reordered_count;
  if (nacked_at.erase(expected_seq) > 0) ++repaired_count;
  if (auto au = reassembler.receive(it->second.bytes.data(), it->second.bytes.size(), now))
   out.push_back(std::move(*au));
  buffered.erase(it);
  expected_seq = uint16_t(expected_seq + 1);
 }
 update_gap_start();
}

bool RtpReorderBuffer::advance_past_next_gap(H264Reassembler &reassembler, Time now, std::vector<AccessUnit> &out)
{
 if (buffered.empty()) {
  gap_since.reset();
  return false;
 }
 std::optional<uint16_t> next_seq;
 uint16_t min_dist = std::numeric_limits<uint16_t>::max();
 for (const auto &[k, _] : buffered) {
  const uint16_t dist = uint16_t(k - expected_seq);
  if (dist < 0x8000 && dist < min_dist) {
   min_dist = dist;
   next_seq = k;
  }
 }
 if (!next_seq) {
  buffered.clear();
  gap_since.reset();
  return false;
 }
 for (uint16_t offset = 0; offset < min_dist; ++offset)
  nacked_at.erase(uint16_t(expected_seq + offset));
 update_metrics(prev_rtp_ts, now, 0, min_dist, false);
 expected_seq = *next_seq;
 drain_contiguous(reassembler, now, out);
 return true;
}

void RtpReorderBuffer::update_gap_start()
{
 if (buffered.empty()) {
  gap_since.reset();
  return;
 }
 Time earliest = buffered.begin()->second.received;
 for (const auto &[_, pkt] : buffered) {
  if (pkt.received < earliest) earliest = pkt.received;
 }
 gap_since = earliest;
}

void RtpReorderBuffer::update_metrics(uint32_t rtp_ts, Time now, uint64_t rx, uint64_t lost, bool update_jitter)
{
 if (update_jitter) {
  if (has_prev_arrival) {
   const double arrival_delta_90k = std::chrono::duration<double>(now - prev_arrival).count() * 90000.0;
   const int32_t rtp_delta = static_cast<int32_t>(rtp_ts - prev_rtp_ts);
   const double d = std::abs(arrival_delta_90k - double(rtp_delta));
   jitter_90k += (d - jitter_90k) / 16.0;
  }
  prev_arrival = now;
  prev_rtp_ts = rtp_ts;
  has_prev_arrival = true;
 }
 if (!window_start) window_start = now;
 window_rx += rx;
 window_lost += lost;
 const uint64_t total = window_rx + window_lost;
 if (total > 0) {
  const auto pct = static_cast<long long>(std::llround(double(window_lost) * 1000.0 / double(total)));
  current_loss_permille = static_cast<uint16_t>(std::clamp<long long>(pct, 0, 1000));
 }
 maybe_expire_window(now);
}

void RtpReorderBuffer::maybe_expire_window(Time now)
{
 if (!window_start || now - *window_start < 2000ms) return;
 if (window_lost == 0) current_loss_permille = 0;
 window_start = now;
 window_rx = window_lost = 0;
}
}
