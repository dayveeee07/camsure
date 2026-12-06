// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "wireless-video.hpp"
#include "../src/audio-converter.hpp"

#include <deque>
#include <functional>

namespace camsure::wireless {

constexpr size_t pcm_frames = 480;
constexpr size_t opus_frames = 960;
constexpr uint32_t pcm_rate = 48000;
constexpr size_t pcm_queue_capacity = 30;

struct PcmBlock {
 int64_t pts_us;
 Time received;
 bool muted;
 std::array<int16_t, pcm_frames> samples;
};

struct OpusFrame {
 int64_t pts_us = 0;
 Time received;
 uint8_t channels = 1;
 bool muted = false;
 std::vector<uint8_t> payload;
};

struct ParsedOpusDatagram {
 OpusFrame primary;
 std::optional<OpusFrame> redundant;
};

struct AudioStats {
 uint64_t received = 0;
 uint64_t duplicates = 0;
 uint64_t late = 0;
 uint64_t overflow = 0;
 uint64_t expired = 0;
 uint64_t skew_drops = 0;
 uint64_t concealed_samples = 0;
 uint64_t fec_recovered = 0;
};

bool is_pcm(const uint8_t *data, size_t size);
std::optional<PcmBlock> parse_pcm(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now);

bool is_opus(const uint8_t *data, size_t size);
std::optional<ParsedOpusDatagram> parse_opus(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now);

struct PcmOutput {
 uint64_t timestamp;
 std::vector<float> samples;
};

struct AudioOutput {
 uint64_t timestamp = 0;
 uint8_t channels = 1;
 std::array<std::vector<float>, 2> planes;
};

// One per camera. The caller serializes access with the receiver mutex.
class WirelessAudio {
public:
 using OpusDecoderFn = std::function<bool(const uint8_t *, size_t, uint8_t, std::array<std::vector<float>, 2> &)>;

 void set_opus_decoder(OpusDecoderFn fn) { opus_decoder = std::move(fn); }
 void set_latency_profile(LatencyProfile profile);
 void anchor(int64_t pts_us, uint64_t obs_ns);
 void reanchor_clock(int64_t pts_us, uint64_t obs_ns);
 void reset_clock();
 void clear();
 void push(PcmBlock block);
 void push_opus(ParsedOpusDatagram datagram);
 std::optional<PcmOutput> take(Time now, uint64_t obs_ns);
 std::optional<AudioOutput> take_planar(Time now, uint64_t obs_ns);
 AudioStats stats() const { return metrics; }

private:
 struct QueuedAudio {
  int64_t pts_us = 0;
  Time received;
  uint16_t frame_samples = pcm_frames;
  uint8_t channels = 1;
  bool muted = false;
  bool is_opus = false;
  std::array<std::vector<float>, 2> planes;
  std::vector<uint8_t> opus_payload;
 };

 std::chrono::milliseconds max_age() const;
 std::chrono::milliseconds reorder_window() const;
 size_t queue_capacity() const;
 uint64_t max_skew_ns() const;
 int64_t max_delta_us() const;
 bool enqueue(QueuedAudio item, bool count_dup_or_late);
 bool materialize(QueuedAudio &item);
 std::optional<uint64_t> map(int64_t pts_us) const;

 std::deque<QueuedAudio> queue;
 PlanarAudioConverter converter;
 OpusDecoderFn opus_decoder;
 AudioStats metrics;
 LatencyProfile latency_profile = LatencyProfile::Balanced;
 int64_t origin_pts = 0, last_pts = -1;
 uint64_t origin_obs = 0, last_output = 0, timeline_start = 0, timeline_frames = 0;
};
}
