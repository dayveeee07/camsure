// SPDX-License-Identifier: GPL-2.0-or-later
#include "video-decoder.hpp"
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/hwcontext.h>
}
#include <stdexcept>
#include <cstring>
#include <string>
#include <cstdlib>
#include <chrono>
#include <algorithm>
namespace camsure {
struct HardwareDecodeError : std::runtime_error { using std::runtime_error::runtime_error; };
static bool force_software_env() {
 const char *v = std::getenv("CAMSURE_FORCE_SOFTWARE");
 return v && v[0] != '\0' && !(v[0] == '0' && v[1] == '\0');
}
static void check(int result) {
 if (result < 0) { char error[AV_ERROR_MAX_STRING_SIZE]{}; av_strerror(result, error, sizeof(error)); throw std::runtime_error(error); }
}
class FfmpegVideoDecoder final : public VideoDecoder {
 AVCodecContext *context = nullptr;
 AVBufferRef *hardware_device = nullptr;
 uint64_t session = 0;
 VideoCodec active_codec = VideoCodec::H264;
 std::vector<uint8_t> configuration;
 bool hardware_disabled = false, hardware_used = false;
 unsigned consecutive_hw_errors = 0;
 Timing measurements;
 using Clock = std::chrono::steady_clock;
 static void record(Clock::time_point start, uint64_t &count, double &total, double &maximum) {
  const double elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
  ++count; total += elapsed; maximum = std::max(maximum, elapsed);
 }
 static AVPixelFormat choose_format(AVCodecContext *ctx, const AVPixelFormat *formats) {
  auto *self = static_cast<FfmpegVideoDecoder *>(ctx->opaque);
  self->hardware_used = false;
  if (!self->hardware_disabled && !force_software_env()) {
   for (const auto *p = formats; *p != AV_PIX_FMT_NONE; ++p) {
    if (*p == AV_PIX_FMT_D3D11) {
     if (!self->hardware_device && av_hwdevice_ctx_create(&self->hardware_device, AV_HWDEVICE_TYPE_D3D11VA, nullptr, nullptr, 0) < 0) {
      self->hardware_disabled = true; break;
     }
     if (!ctx->hw_device_ctx) ctx->hw_device_ctx = av_buffer_ref(self->hardware_device);
     if (!ctx->hw_device_ctx) return AV_PIX_FMT_NONE;
     self->hardware_used = true;
     return *p;
    }
   }
  }
  for (const auto *p = formats; *p != AV_PIX_FMT_NONE; ++p) {
   if (*p == AV_PIX_FMT_P010LE || *p == AV_PIX_FMT_YUV420P10LE || *p == AV_PIX_FMT_NV12 || *p == AV_PIX_FMT_YUV420P)
    return *p;
  }
  return AV_PIX_FMT_NONE;
 }
 void initialize(VideoCodec codec_id) {
  const AVCodec *codec = avcodec_find_decoder(codec_id == VideoCodec::HEVC ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264);
  if (!codec) throw std::runtime_error(codec_id == VideoCodec::HEVC ? "HEVC decoder unavailable" : "H.264 decoder unavailable");
  context = avcodec_alloc_context3(codec);
  if (!context) throw std::bad_alloc();
  context->pkt_timebase = AVRational{1, 1000000};
  context->flags |= AV_CODEC_FLAG_LOW_DELAY;
  context->thread_count = 2;
  context->thread_type = FF_THREAD_SLICE;
  context->err_recognition = AV_EF_CAREFUL | AV_EF_EXPLODE;
  context->max_pixels = 3840LL * 2160;
  context->opaque = this;
  context->get_format = choose_format;
  active_codec = codec_id;
  check(avcodec_open2(context, codec, nullptr));
 }
 void drain(const Output &output) {
  auto release = [](AVFrame *frame) { av_frame_free(&frame); };
  std::unique_ptr<AVFrame, decltype(release)> frame(av_frame_alloc(), release);
  if (!frame) throw std::bad_alloc();
  for (unsigned i = 0; i < 16; ++i) {
   const auto codec_start = Clock::now();
   const int result = avcodec_receive_frame(context, frame.get());
   record(codec_start, measurements.codec_count, measurements.codec_total_ms, measurements.codec_max_ms);
   if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) return;
   check(result);
   if (frame->format == AV_PIX_FMT_D3D11) {
    std::unique_ptr<AVFrame, decltype(release)> cpu(av_frame_alloc(), release);
    if (!cpu) throw std::bad_alloc();
    const auto transfer_start = Clock::now();
    const int xfer = av_hwframe_transfer_data(cpu.get(), frame.get(), 0);
    if (xfer < 0) {
     char error[AV_ERROR_MAX_STRING_SIZE]{};
     av_strerror(xfer, error, sizeof(error));
     throw HardwareDecodeError(error);
    }
    record(transfer_start, measurements.transfer_count, measurements.transfer_total_ms, measurements.transfer_max_ms);
    check(av_frame_copy_props(cpu.get(), frame.get()));
    av_frame_unref(frame.get());
    av_frame_move_ref(frame.get(), cpu.get());
   }
   if (frame->flags & AV_FRAME_FLAG_CORRUPT || frame->decode_error_flags) throw std::runtime_error("Corrupt decoded frame");
   PixelFormat out_fmt = PixelFormat::I420;
   bool two_plane = false;
   int min_stride0 = frame->width;
   int min_stride_uv = frame->width / 2;
   switch (frame->format) {
   case AV_PIX_FMT_NV12:
    out_fmt = PixelFormat::NV12; two_plane = true; min_stride0 = frame->width; min_stride_uv = frame->width; break;
   case AV_PIX_FMT_YUV420P:
    out_fmt = PixelFormat::I420; two_plane = false; min_stride0 = frame->width; min_stride_uv = frame->width / 2; break;
   case AV_PIX_FMT_P010LE:
    out_fmt = PixelFormat::P010; two_plane = true; min_stride0 = frame->width * 2; min_stride_uv = frame->width * 2; break;
   case AV_PIX_FMT_YUV420P10LE:
    out_fmt = PixelFormat::I010; two_plane = false; min_stride0 = frame->width * 2; min_stride_uv = frame->width; break;
   default:
    throw std::runtime_error("Unsupported decoder pixel format (NV12/I420/P010/I010 required)");
   }
   if (frame->width <= 0 || frame->height <= 0 || frame->width > 3840 || frame->height > 2160 || ((frame->width | frame->height) & 1))
    throw std::runtime_error("Unsupported decoder dimensions (even dimensions up to 3840x2160 required)");
   if (frame->pts == AV_NOPTS_VALUE) throw std::runtime_error("Decoder output has no source PTS");
   if (two_plane) {
    if (!frame->data[0] || !frame->data[1] || frame->linesize[0] < min_stride0 || frame->linesize[1] < min_stride_uv)
     throw std::runtime_error("Invalid decoded 2-plane stride");
   } else {
    if (!frame->data[0] || !frame->data[1] || !frame->data[2] ||
        frame->linesize[0] < min_stride0 || frame->linesize[1] < min_stride_uv || frame->linesize[2] < min_stride_uv)
     throw std::runtime_error("Invalid decoded 3-plane stride");
   }
   const auto conversion_start = Clock::now();
   std::shared_ptr<AVFrame> owned(av_frame_alloc(), release);
   if (!owned) throw std::bad_alloc();
   av_frame_move_ref(owned.get(), frame.get());
   DecodedVideoFrame decoded;
   decoded.width = static_cast<uint32_t>(owned->width);
   decoded.height = static_cast<uint32_t>(owned->height);
   decoded.presentation_time_us = owned->pts;
   decoded.format = out_fmt;
   decoded.full_range = owned->color_range == AVCOL_RANGE_JPEG;
   if (owned->color_trc == AVCOL_TRC_ARIB_STD_B67) {
    decoded.color_space = VideoColorSpace::BT2020_HLG;
   } else if (owned->color_trc == AVCOL_TRC_SMPTE2084) {
    decoded.color_space = VideoColorSpace::BT2020_PQ;
   } else if (owned->colorspace == AVCOL_SPC_SMPTE170M || owned->colorspace == AVCOL_SPC_BT470BG) {
    decoded.color_space = VideoColorSpace::BT601;
   } else {
    decoded.color_space = VideoColorSpace::BT709;
   }
   decoded.bt601 = (decoded.color_space == VideoColorSpace::BT601);
   decoded.data[0] = owned->data[0];
   decoded.data[1] = owned->data[1];
   decoded.data[2] = two_plane ? nullptr : owned->data[2];
   decoded.linesize[0] = static_cast<uint32_t>(owned->linesize[0]);
   decoded.linesize[1] = static_cast<uint32_t>(owned->linesize[1]);
   decoded.linesize[2] = two_plane ? 0u : static_cast<uint32_t>(owned->linesize[2]);
   decoded.owner = std::move(owned);
   record(conversion_start, measurements.conversion_count, measurements.conversion_total_ms, measurements.conversion_max_ms);
   consecutive_hw_errors = 0;
   output(std::move(decoded));
   av_frame_unref(frame.get());
  }
  throw std::runtime_error("Decoder exceeded bounded output drain");
 }
public:
 ~FfmpegVideoDecoder() override { reset(); av_buffer_unref(&hardware_device); }
 Timing timing() const override { return measurements; }
 const char *backend() const override { return hardware_used ? "D3D11VA" : (hardware_disabled ? "software-fallback" : "software"); }
 void reset() override { avcodec_free_context(&context); configuration.clear(); }
 void submit(const EncodedVideoAccessUnit &unit, const Output &output) override {
  try { submit_impl(unit, output); }
  catch (const HardwareDecodeError &) {
   if (hardware_used) { hardware_disabled = true; hardware_used = false; reset(); av_buffer_unref(&hardware_device); }
   throw;
  }
  catch (...) {
   if (hardware_used) {
    reset();
    if (++consecutive_hw_errors >= 3) { hardware_disabled = true; hardware_used = false; av_buffer_unref(&hardware_device); }
   }
   throw;
  }
 }
 void submit_impl(const EncodedVideoAccessUnit &unit, const Output &output) {
  if ((unit.codec != VideoCodec::H264 && unit.codec != VideoCodec::HEVC) || unit.presentation_time_us < 0 || unit.annex_b.empty() || unit.annex_b.size() > 4 * 1024 * 1024 || unit.codec_configuration.size() > 65536)
   throw std::runtime_error("Invalid encoded AU");
  if (unit.discontinuity || session != unit.session_id || (context && active_codec != unit.codec) || (!unit.codec_configuration.empty() && configuration != unit.codec_configuration)) reset();
  if (!context) {
   if (!unit.keyframe || unit.codec_configuration.empty()) return;
   initialize(unit.codec); session = unit.session_id; configuration = unit.codec_configuration;
  }
  auto release = [](AVPacket *packet) { av_packet_free(&packet); };
  std::unique_ptr<AVPacket, decltype(release)> packet(av_packet_alloc(), release);
  if (!packet) throw std::bad_alloc();
  const size_t prefix = unit.keyframe ? configuration.size() : 0;
  check(av_new_packet(packet.get(), static_cast<int>(prefix + unit.annex_b.size())));
  if (prefix) std::memcpy(packet->data, configuration.data(), prefix);
  std::memcpy(packet->data + prefix, unit.annex_b.data(), unit.annex_b.size());
  packet->pts = unit.presentation_time_us;
  packet->dts = AV_NOPTS_VALUE;
  if (unit.keyframe) packet->flags |= AV_PKT_FLAG_KEY;
  auto codec_start = Clock::now();
  int result = avcodec_send_packet(context, packet.get());
  record(codec_start, measurements.codec_count, measurements.codec_total_ms, measurements.codec_max_ms);
  if (result == AVERROR(EAGAIN)) {
   drain(output); codec_start = Clock::now(); result = avcodec_send_packet(context, packet.get());
   record(codec_start, measurements.codec_count, measurements.codec_total_ms, measurements.codec_max_ms);
  }
  check(result); drain(output);
 }
};
std::unique_ptr<VideoDecoder> make_video_decoder() { return std::make_unique<FfmpegVideoDecoder>(); }
std::unique_ptr<VideoDecoder> make_h264_decoder() { return make_video_decoder(); }
}