// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-video.hpp"

#include <algorithm>
#include <cstring>
#include <limits>
#include <stdexcept>

using namespace std::chrono_literals;

namespace camsure::wireless {
namespace {
constexpr size_t max_access_unit = 2 * 1024 * 1024;
constexpr size_t max_parameter_set = 64 * 1024;

uint16_t be16(const uint8_t *p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }
uint32_t be32(const uint8_t *p) { return (uint32_t(be16(p)) << 16) | be16(p + 2); }

struct Packet {
 const uint8_t *payload;
 size_t size;
 uint16_t sequence;
 uint32_t timestamp;
 bool marker;
 std::optional<int64_t> pts;
};

std::optional<Packet> parse_rtp(const uint8_t *data, size_t size)
{
 if (size < 12 || size > max_datagram || data[0] >> 6 != 2 || (data[1] & 127) != 96)
  return {};
 size_t offset = 12 + size_t(data[0] & 15) * 4;
 if (offset >= size) return {};
 if (data[0] & 0x20) {
  const size_t padding = data[size - 1];
  if (!padding || padding >= size - offset) return {};
  size -= padding;
 }
 Packet packet{nullptr, 0, be16(data + 2), be32(data + 4), (data[1] & 0x80) != 0, {}};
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
 return size >= 12 && size <= max_datagram && data[0] >> 6 == 2 &&
  (data[1] & 127) == 96 && owns_stream(peer, be32(data + 8));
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
 for (int i = 0; i < 4; ++i) {
  out[8 + size_t(i)] = uint8_t(ssrc >> (24 - 8 * i));
  out[12 + size_t(i)] = uint8_t(safe_seq >> (24 - 8 * i));
 }
 return out;
}

void H264Reassembler::begin(uint32_t value, std::optional<int64_t> pts, Time now)
{
 if (timestamp && !closed) {
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
 }
 timestamp = value;
 source_pts = pts;
 started = now;
 bytes.clear();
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

std::optional<AccessUnit> H264Reassembler::finish()
{
 closed = true;
 if (damaged || fragment) {
  waiting_for_keyframe = true;
  if (last_sequence) keyframe_needed = true;
  return {};
 }
 if (!unit_sps.empty()) sps = std::move(unit_sps);
 if (!unit_pps.empty()) pps = std::move(unit_pps);
 if (!has_picture || (waiting_for_keyframe && !keyframe) ||
     (keyframe && (sps.empty() || pps.empty()))) return {};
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
 AccessUnit unit{std::move(bytes), {}, {}, pts, keyframe, waiting_for_keyframe};
 if (keyframe) {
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
 if (!timestamp || *timestamp != packet->timestamp) begin(packet->timestamp, packet->pts, now);
 if (closed) return {};
 if (distance > 1 || source_pts != packet->pts) {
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
}
