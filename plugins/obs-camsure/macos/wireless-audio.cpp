// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-audio.hpp"

#include <algorithm>
#include <cstring>
#include <limits>
#include <utility>

using namespace std::chrono_literals;

namespace camsure::wireless {
namespace {
constexpr size_t header_size = 32;
constexpr auto max_age = 100ms, reorder_window = 30ms;
constexpr int64_t max_delta_us = 100000;
constexpr uint64_t max_skew_ns = 100000000;

uint32_t le32(const uint8_t *data)
{
 return data[0] | (uint32_t(data[1]) << 8) | (uint32_t(data[2]) << 16) | (uint32_t(data[3]) << 24);
}

uint64_t distance(uint64_t a, uint64_t b) { return a > b ? a - b : b - a; }
}

bool is_pcm(const uint8_t *data, size_t size)
{
 return size >= 4 && std::memcmp(data, "CSAP", 4) == 0;
}

std::optional<PcmBlock> parse_pcm(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now)
{
 if (size != header_size + pcm_frames * 2 || !is_pcm(data, size) || le32(data + 4) != 1 ||
     !slot.owns_stream(peer, le32(data + 8)) || le32(data + 24) != pcm_frames || le32(data + 28) > 1)
  return {};
 const uint64_t pts = le32(data + 16) | (uint64_t(le32(data + 20)) << 32);
 if (pts > uint64_t(std::numeric_limits<int64_t>::max() / 1000)) return {};

 PcmBlock block{int64_t(pts), now, le32(data + 28) != 0, {}};
 for (size_t i = 0; i < block.samples.size(); ++i) {
  const auto *sample = data + header_size + i * 2;
  const int bits = int(sample[0]) | (int(sample[1]) << 8);
  block.samples[i] = int16_t(bits < 0x8000 ? bits : bits - 0x10000);
 }
 return block;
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

void WirelessAudio::push(PcmBlock block)
{
 if (!origin_obs || block.pts_us < origin_pts || block.pts_us <= last_pts) return;
 const auto position = std::lower_bound(queue.begin(), queue.end(), block.pts_us,
  [](const PcmBlock &existing, int64_t pts) { return existing.pts_us < pts; });
 if (position != queue.end() && position->pts_us == block.pts_us) return;
 if (position == queue.begin() && queue.size() >= pcm_queue_capacity) return;
 queue.insert(position, std::move(block));
 if (queue.size() > pcm_queue_capacity) {
  queue.pop_front();
  converter.reset();
  timeline_start = timeline_frames = 0;
 }
}

std::optional<PcmOutput> WirelessAudio::take(Time now, uint64_t obs_ns)
{
 const auto expired = std::remove_if(queue.begin(), queue.end(), [&](const PcmBlock &block) {
  return now - block.received > max_age;
 });
 if (expired != queue.end()) {
  queue.erase(expired, queue.end());
  converter.reset();
  timeline_start = timeline_frames = 0;
 }
 while (queue.size() >= 2 && std::any_of(queue.begin(), queue.end(), [&](const PcmBlock &block) {
  return now - block.received >= reorder_window;
 })) {
  const auto previous = std::move(queue.front());
  queue.pop_front();
  const auto &next = queue.front();
  const auto delta = next.pts_us - previous.pts_us;
  last_pts = previous.pts_us;
  const auto mapped_timestamp = map(last_pts);
  if (!mapped_timestamp || *mapped_timestamp <= last_output || distance(*mapped_timestamp, obs_ns) > max_skew_ns ||
      delta <= 0 || delta > max_delta_us) {
   converter.reset();
   timeline_start = timeline_frames = 0;
   continue;
  }
  PcmOutput out{*mapped_timestamp, {}};
  if (delta < 15000) {
   if (!timeline_start) {
    timeline_start = *mapped_timestamp;
    timeline_frames = 0;
   }
   const auto continuous = timeline_start + (timeline_frames / pcm_rate) * 1000000000ULL +
    (timeline_frames % pcm_rate) * 1000000000ULL / pcm_rate;
   if (continuous <= last_output || distance(continuous, *mapped_timestamp) > max_skew_ns ||
       distance(continuous, obs_ns) > max_skew_ns) {
    converter.reset();
    timeline_start = timeline_frames = 0;
    continue;
   }
   out.timestamp = continuous;
   out.samples = converter.convert(previous.samples, next.samples, delta, previous.muted, next.muted);
   timeline_frames += out.samples.size();
  } else {
   converter.reset();
   timeline_start = timeline_frames = 0;
   out.samples.assign(size_t(delta * pcm_rate / 1000000), 0.0f);
   if (!previous.muted) {
    const auto frames = std::min(out.samples.size(), pcm_frames);
    for (size_t i = 0; i < frames; ++i) out.samples[i] = float(previous.samples[i]) / 32768.0f;
   }
  }
  last_output = out.timestamp;
  return out;
 }
 return {};
}
}
