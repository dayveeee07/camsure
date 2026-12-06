// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <cstdint>
#include <vector>
#include <functional>
#include <memory>

namespace camsure {
enum class VideoCodec { H264, HEVC };
struct EncodedVideoAccessUnit {
 uint64_t session_id = 0;
 VideoCodec codec = VideoCodec::H264;
 std::vector<uint8_t> annex_b, codec_configuration;
 int64_t presentation_time_us = 0;
 bool keyframe = false, discontinuity = false;
 int64_t reconstructed_qpc = 0;
};
enum class PixelFormat { I420, NV12, P010, I010 };
enum class VideoColorSpace { BT709, BT601, BT2020_HLG, BT2020_PQ };
struct DecodedVideoFrame {
 uint32_t width = 0, height = 0;
 PixelFormat format = PixelFormat::I420;
 VideoColorSpace color_space = VideoColorSpace::BT709;
 bool full_range = false, bt601 = false;
 int64_t presentation_time_us = 0;
 uint8_t *data[3] = {nullptr, nullptr, nullptr};
 uint32_t linesize[3] = {0, 0, 0};
 std::shared_ptr<const void> owner; // ref-counted decoded plane storage (zero extra CPU copy)
};
// All calls and destruction belong to the session decoder thread.
class VideoDecoder {
public:
 struct Timing {
  uint64_t transfer_count = 0, conversion_count = 0, codec_count = 0;
  double transfer_total_ms = 0, transfer_max_ms = 0;
  double conversion_total_ms = 0, conversion_max_ms = 0;
  double codec_total_ms = 0, codec_max_ms = 0;
 };
 using Output = std::function<void(DecodedVideoFrame)>;
 virtual ~VideoDecoder() = default;
 virtual void submit(const EncodedVideoAccessUnit &, const Output &) = 0;
 virtual void reset() = 0;
 virtual const char *backend() const { return "software"; }
 virtual Timing timing() const { return {}; }
};
std::unique_ptr<VideoDecoder> make_video_decoder();
std::unique_ptr<VideoDecoder> make_h264_decoder();
}
