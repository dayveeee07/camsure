// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-audio.hpp"

#include <algorithm>
#include <cstring>
#include <limits>
#include <utility>

using namespace std::chrono_literals;

namespace camsure::wireless {
namespace {
constexpr size_t pcm_header_size = 32;
constexpr size_t opus_header_size = 40;

uint16_t le16(const uint8_t *data)
{
 return uint16_t(data[0] | (uint16_t(data[1]) << 8));
}

uint32_t le32(const uint8_t *data)
{
 return data[0] | (uint32_t(data[1]) << 8) | (uint32_t(data[2]) << 16) | (uint32_t(data[3]) << 24);
}

uint64_t le64(const uint8_t *data)
{
 return uint64_t(le32(data)) | (uint64_t(le32(data + 4)) << 32);
}

uint64_t distance(uint64_t a, uint64_t b) { return a > b ? a - b : b - a; }
}

bool is_pcm(const uint8_t *data, size_t size)
{
 return size >= 4 && std::memcmp(data, "CSAP", 4) == 0;
}

std::optional<PcmBlock> parse_pcm(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now)
{
 if (size != pcm_header_size + pcm_frames * 2 || !is_pcm(data, size) || le32(data + 4) != 1 ||
     !slot.owns_stream(peer, le32(data + 8)) || le32(data + 24) != pcm_frames || le32(data + 28) > 1)
  return {};
 const uint64_t pts = le64(data + 16);
 if (pts > uint64_t(std::numeric_limits<int64_t>::max() / 1000)) return {};

 PcmBlock block{int64_t(pts), now, le32(data + 28) != 0, {}};
 for (size_t i = 0; i < block.samples.size(); ++i) {
  const auto *sample = data + pcm_header_size + i * 2;
  const int bits = int(sample[0]) | (int(sample[1]) << 8);
  block.samples[i] = int16_t(bits < 0x8000 ? bits : bits - 0x10000);
 }
 return block;
}

bool is_opus(const uint8_t *data, size_t size)
{
 return size >= 4 && std::memcmp(data, "CSAO", 4) == 0;
}

std::optional<ParsedOpusDatagram> parse_opus(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now)
{
 if (size < opus_header_size || !is_opus(data, size) || le32(data + 4) != 1 ||
     !slot.owns_stream(peer, le32(data + 8)))
  return {};
 const uint64_t pts = le64(data + 16);
 const uint16_t samples = le16(data + 24);
 const uint8_t channels = data[26];
 const uint8_t flags = data[27];
 const uint16_t primary_len = le16(data + 28);
 const uint16_t redundant_len = le16(data + 30);
 const uint64_t redundant_pts = le64(data + 32);

 if (pts > uint64_t(std::numeric_limits<int64_t>::max() / 1000)) return {};
 if (samples != opus_frames || (channels != 1 && channels != 2) || (flags & ~3u) != 0) return {};

 const bool muted = (flags & 1u) != 0;
 const bool has_redundant = (flags & 2u) != 0;
 if (muted) {
  if (has_redundant || primary_len != 0 || redundant_len != 0 || redundant_pts != 0) return {};
 } else {
  if (primary_len == 0 || primary_len > 512) return {};
  if (has_redundant) {
   if (redundant_len == 0 || redundant_len > 512 || redundant_pts >= pts) return {};
  } else if (redundant_len != 0 || redundant_pts != 0) {
   return {};
  }
 }
 if (opus_header_size + size_t(primary_len) + size_t(redundant_len) != size) return {};

 ParsedOpusDatagram out;
 out.primary.pts_us = int64_t(pts);
 out.primary.received = now;
 out.primary.channels = channels;
 out.primary.muted = muted;
 if (primary_len > 0)
  out.primary.payload.assign(data + opus_header_size, data + opus_header_size + primary_len);
 if (redundant_len > 0) {
  OpusFrame red;
  red.pts_us = int64_t(redundant_pts);
  red.received = now;
  red.channels = channels;
  red.muted = false;
  red.payload.assign(data + opus_header_size + primary_len, data + size);
  out.redundant = std::move(red);
 }
 return out;
}

void WirelessAudio::set_latency_profile(LatencyProfile profile)
{
 latency_profile = profile;
}

std::chrono::milliseconds WirelessAudio::max_age() const
{
 switch (latency_profile) {
 case LatencyProfile::UltraLow: return 150ms;
 case LatencyProfile::Stable: return 350ms;
 case LatencyProfile::Balanced:
 default: return 250ms;
 }
}

std::chrono::milliseconds WirelessAudio::reorder_window() const
{
 switch (latency_profile) {
 case LatencyProfile::UltraLow: return 30ms;
 case LatencyProfile::Stable: return 100ms;
 case LatencyProfile::Balanced:
 default: return 60ms;
 }
}

size_t WirelessAudio::queue_capacity() const
{
 switch (latency_profile) {
 case LatencyProfile::UltraLow: return 20;
 case LatencyProfile::Stable: return 40;
 case LatencyProfile::Balanced:
 default: return pcm_queue_capacity;
 }
}

uint64_t WirelessAudio::max_skew_ns() const
{
 switch (latency_profile) {
 case LatencyProfile::UltraLow: return 250000000ULL;
 case LatencyProfile::Stable: return 400000000ULL;
 case LatencyProfile::Balanced:
 default: return 300000000ULL;
 }
}

int64_t WirelessAudio::max_delta_us() const
{
 return latency_profile == LatencyProfile::Stable ? 350000 : 250000;
}

void WirelessAudio::clear()
{
 queue.clear();
 converter.reset();
 last_pts = -1;
 last_output = timeline_start = timeline_frames = 0;
}

void WirelessAudio::anchor(int64_t pts_us, uint64_t obs_ns)
{
 clear();
 origin_pts = pts_us;
 origin_obs = obs_ns;
}

void WirelessAudio::reanchor_clock(int64_t pts_us, uint64_t obs_ns)
{
 origin_pts = pts_us;
 origin_obs = obs_ns;
 converter.reset();
 converter.arm_fade_in();
 timeline_start = timeline_frames = 0;
 queue.erase(std::remove_if(queue.begin(), queue.end(), [&](const QueuedAudio &block) {
  return block.pts_us < origin_pts;
 }), queue.end());
}

void WirelessAudio::reset_clock()
{
 clear();
 origin_obs = 0;
}

std::optional<uint64_t> WirelessAudio::map(int64_t pts_us) const
{
 if (!origin_obs || pts_us < origin_pts) return {};
 const auto delta = uint64_t(pts_us - origin_pts);
 if (delta > (UINT64_MAX - origin_obs) / 1000) return {};
 return origin_obs + delta * 1000;
}

bool WirelessAudio::enqueue(QueuedAudio item, bool count_dup_or_late)
{
 if (!origin_obs || item.pts_us < origin_pts) return false;
 if (item.pts_us == last_pts) {
  if (count_dup_or_late) ++metrics.duplicates;
  return false;
 }
 if (item.pts_us < last_pts) {
  if (count_dup_or_late) ++metrics.late;
  return false;
 }
 const auto position = std::lower_bound(queue.begin(), queue.end(), item.pts_us,
  [](const QueuedAudio &existing, int64_t pts) { return existing.pts_us < pts; });
 if (position != queue.end() && position->pts_us == item.pts_us) {
  if (count_dup_or_late) ++metrics.duplicates;
  return false;
 }
 const size_t cap = queue_capacity();
 if (position == queue.begin() && queue.size() >= cap) {
  ++metrics.overflow;
  return false;
 }
 queue.insert(position, std::move(item));
 if (queue.size() > cap) {
  queue.pop_front();
  ++metrics.overflow;
  converter.reset();
  timeline_start = timeline_frames = 0;
 }
 return true;
}

void WirelessAudio::push(PcmBlock block)
{
 ++metrics.received;
 QueuedAudio item;
 item.pts_us = block.pts_us;
 item.received = block.received;
 item.frame_samples = uint16_t(pcm_frames);
 item.channels = 1;
 item.muted = block.muted;
 item.is_opus = false;
 item.planes[0].resize(pcm_frames);
 for (size_t i = 0; i < pcm_frames; ++i)
  item.planes[0][i] = block.muted ? 0.0f : float(block.samples[i]) / 32768.0f;
 enqueue(std::move(item), true);
}

void WirelessAudio::push_opus(ParsedOpusDatagram datagram)
{
 ++metrics.received;
 auto to_item = [](OpusFrame &&f) {
  QueuedAudio item;
  item.pts_us = f.pts_us;
  item.received = f.received;
  item.frame_samples = uint16_t(opus_frames);
  item.channels = f.channels;
  item.muted = f.muted;
  item.is_opus = true;
  item.opus_payload = std::move(f.payload);
  return item;
 };
 if (datagram.redundant) {
  if (enqueue(to_item(std::move(*datagram.redundant)), false))
   ++metrics.fec_recovered;
 }
 enqueue(to_item(std::move(datagram.primary)), true);
}

bool WirelessAudio::materialize(QueuedAudio &item)
{
 if (!item.is_opus) return !item.planes[0].empty();
 if (!item.planes[0].empty()) return true;
 if (item.muted) {
  for (uint8_t ch = 0; ch < item.channels; ++ch)
   item.planes[ch].assign(opus_frames, 0.0f);
  return true;
 }
 if (!opus_decoder || !opus_decoder(item.opus_payload.data(), item.opus_payload.size(), item.channels, item.planes)) {
  for (uint8_t ch = 0; ch < item.channels; ++ch)
   item.planes[ch].assign(opus_frames, 0.0f);
  item.muted = true;
  return false;
 }
 return true;
}

std::optional<AudioOutput> WirelessAudio::take_planar(Time now, uint64_t obs_ns)
{
 const auto age_limit = max_age();
 const auto reorder = reorder_window();
 const auto skew_limit = max_skew_ns();
 const auto delta_limit = max_delta_us();

 const auto expired = std::remove_if(queue.begin(), queue.end(), [&](const QueuedAudio &block) {
  return now - block.received > age_limit;
 });
 if (expired != queue.end()) {
  metrics.expired += uint64_t(std::distance(expired, queue.end()));
  queue.erase(expired, queue.end());
  converter.reset();
  timeline_start = timeline_frames = 0;
 }
 while (queue.size() >= 2 && std::any_of(queue.begin(), queue.end(), [&](const QueuedAudio &block) {
  return now - block.received >= reorder;
 })) {
  auto previous = std::move(queue.front());
  queue.pop_front();
  auto &next = queue.front();
  const auto delta = next.pts_us - previous.pts_us;
  last_pts = previous.pts_us;
  const auto mapped_timestamp = map(last_pts);
  if (!mapped_timestamp || *mapped_timestamp <= last_output || distance(*mapped_timestamp, obs_ns) > skew_limit ||
      delta <= 0 || delta > delta_limit) {
   ++metrics.skew_drops;
   converter.reset();
   timeline_start = timeline_frames = 0;
   continue;
  }
  if (!materialize(previous)) {
   converter.arm_fade_in();
  }
  if (previous.channels != next.channels || previous.frame_samples != next.frame_samples) {
   converter.reset();
   converter.arm_fade_in();
   timeline_start = timeline_frames = 0;
   continue;
  }
  materialize(next);

  AudioOutput out{*mapped_timestamp, previous.channels, {}};
  const int64_t interp_limit = previous.frame_samples == opus_frames ? 30000 : 15000;
  if (delta < interp_limit) {
   if (!timeline_start) {
    timeline_start = *mapped_timestamp;
    timeline_frames = 0;
   }
   const auto continuous = timeline_start + (timeline_frames / pcm_rate) * 1000000000ULL +
    (timeline_frames % pcm_rate) * 1000000000ULL / pcm_rate;
   if (continuous <= last_output || distance(continuous, *mapped_timestamp) > skew_limit ||
       distance(continuous, obs_ns) > skew_limit) {
    ++metrics.skew_drops;
    converter.reset();
    timeline_start = timeline_frames = 0;
    continue;
   }
   out.timestamp = continuous;
   out.planes = converter.convert(previous.planes, next.planes, previous.channels, delta, previous.muted, next.muted);
   timeline_frames += out.planes[0].size();
  } else {
   converter.reset();
   converter.arm_fade_in();
   timeline_start = timeline_frames = 0;
   const size_t frames = size_t(delta * pcm_rate / 1000000);
   out.planes = PlanarAudioConverter::conceal_gap(previous.planes, previous.channels, frames, previous.muted);
   metrics.concealed_samples += frames > previous.frame_samples ? frames - previous.frame_samples : 0;
  }
  last_output = out.timestamp;
  return out;
 }
 return {};
}

std::optional<PcmOutput> WirelessAudio::take(Time now, uint64_t obs_ns)
{
 const auto out = take_planar(now, obs_ns);
 if (!out) return {};
 return PcmOutput{out->timestamp, std::move(out->planes[0])};
}
}
