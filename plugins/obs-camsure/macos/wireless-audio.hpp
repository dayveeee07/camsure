// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "wireless-video.hpp"
#include "../src/audio-converter.hpp"

#include <deque>

namespace camsure::wireless {

constexpr size_t pcm_frames = 480;
constexpr uint32_t pcm_rate = 48000;
constexpr size_t pcm_queue_capacity = 10;

struct PcmBlock {
 int64_t pts_us;
 Time received;
 bool muted;
 std::array<int16_t, pcm_frames> samples;
};

bool is_pcm(const uint8_t *data, size_t size);
std::optional<PcmBlock> parse_pcm(const uint8_t *data, size_t size, uint32_t peer, const Slot &slot, Time now);

struct PcmOutput {
 uint64_t timestamp;
 std::vector<float> samples;
};

// One per camera. The caller serializes access with the receiver mutex.
class WirelessAudio {
public:
 void anchor(int64_t pts_us, uint64_t obs_ns);
 void reset_clock();
 void clear();
 void push(PcmBlock block);
 std::optional<PcmOutput> take(Time now, uint64_t obs_ns);

private:
 std::optional<uint64_t> map(int64_t pts_us) const;
 std::deque<PcmBlock> queue;
 AudioConverter converter;
 int64_t origin_pts = 0, last_pts = -1;
 uint64_t origin_obs = 0, last_output = 0, timeline_start = 0, timeline_frames = 0;
};
}
