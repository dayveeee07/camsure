// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-video.hpp"
#include "wireless-audio.hpp"
#include "control-v2.hpp"
#include "../src/audio-feed-bus.hpp"
#include "../src/audio-feed-source.hpp"
#include "../src/camera-dock.hpp"
#include "../src/camera-dock-model.hpp"

#include <obs-module.h>
#include <util/platform.h>
#include <CoreFoundation/CoreFoundation.h>
#include <CoreMedia/CoreMedia.h>
#include <CoreVideo/CoreVideo.h>
#include <SystemConfiguration/SystemConfiguration.h>
#include <VideoToolbox/VideoToolbox.h>
#include <AudioToolbox/AudioToolbox.h>
#include <arpa/inet.h>
#include <dns_sd.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstring>
#include <limits>
#include <memory>
#include <mutex>
#include <new>
#include <optional>
#include <stdexcept>
#include <string>
#include <thread>
#include <type_traits>
#include <unordered_map>
#include <utility>
#include <vector>

OBS_DECLARE_MODULE()

MODULE_EXPORT const char *obs_module_description(void)
{
 return "CamSure wireless H.264/HEVC camera sources for macOS";
}

namespace {
using namespace std::chrono_literals;
using namespace camsure::wireless;
using Clock = std::chrono::steady_clock;

template<typename Ref> struct CFDeleter {
 void operator()(Ref value) const { CFRelease(value); }
};
template<typename Ref> using CFPtr = std::unique_ptr<std::remove_pointer_t<Ref>, CFDeleter<Ref>>;
using Image = CFPtr<CVImageBufferRef>;

void check_status(OSStatus status, const char *operation)
{
 if (status != noErr) throw std::runtime_error(std::string(operation) + " failed (" + std::to_string(status) + ")");
}

class Decoder {
public:
 ~Decoder() { reset(); }

 void reset()
 {
  if (session) VTDecompressionSessionInvalidate(session.get());
  session.reset();
  format.reset();
  vps.clear();
  sps.clear();
  pps.clear();
 }

 Image decode(const AccessUnit &unit)
 {
  if (unit.keyframe && (!session || unit.discontinuity || active_codec != unit.codec ||
                        (unit.codec == VideoCodec::HEVC && unit.vps != vps) ||
                        unit.sps != sps || unit.pps != pps))
   configure(unit);
  if (!session) return {};

  CMBlockBufferRef block_ref = nullptr;
  check_status(CMBlockBufferCreateWithMemoryBlock(kCFAllocatorDefault, nullptr, unit.avcc.size(),
   kCFAllocatorDefault, nullptr, 0, unit.avcc.size(), kCMBlockBufferAssureMemoryNowFlag, &block_ref), "H.264 buffer");
  CFPtr<CMBlockBufferRef> block(block_ref);
  check_status(CMBlockBufferReplaceDataBytes(unit.avcc.data(), block.get(), 0, unit.avcc.size()), "H.264 copy");
  CMSampleBufferRef sample_ref = nullptr;
  const CMSampleTimingInfo timing{kCMTimeInvalid, CMTimeMake(unit.pts_us, 1000000), kCMTimeInvalid};
  const auto size = unit.avcc.size();
  check_status(CMSampleBufferCreateReady(kCFAllocatorDefault, block.get(), format.get(), 1,
   1, &timing, 1, &size, &sample_ref), "H.264 sample");
  CFPtr<CMSampleBufferRef> sample(sample_ref);
  if (!unit.keyframe) {
   const auto attachments = CMSampleBufferGetSampleAttachmentsArray(sample.get(), true);
   if (attachments && CFArrayGetCount(attachments)) {
    auto flags = static_cast<CFMutableDictionaryRef>(const_cast<void *>(CFArrayGetValueAtIndex(attachments, 0)));
    CFDictionarySetValue(flags, kCMSampleAttachmentKey_NotSync, kCFBooleanTrue);
   }
  }

  // With neither asynchronous nor temporal processing flags, the callback
  // completes before DecodeFrame returns, so this refcon stays on the stack.
  Output output;
  const auto flags = static_cast<VTDecodeFrameFlags>(0);
  check_status(VTDecompressionSessionDecodeFrame(session.get(), sample.get(), flags, &output, nullptr), "H.264 decode");
  check_status(output.status, "H.264 output");
  return std::move(output.image);
 }

private:
 struct Output {
  Image image;
  OSStatus status = noErr;
 };

 static void decoded(void *, void *ref, OSStatus status, VTDecodeInfoFlags, CVImageBufferRef image, CMTime, CMTime)
 {
  auto &output = *static_cast<Output *>(ref);
  output.status = status;
  if (status == noErr && image) {
   CVBufferRetain(image);
   output.image.reset(image);
  }
 }

 void configure(const AccessUnit &unit)
 {
  reset();
  CMFormatDescriptionRef format_ref = nullptr;
  if (unit.codec == VideoCodec::HEVC) {
   const uint8_t *sets[]{unit.vps.data(), unit.sps.data(), unit.pps.data()};
   const size_t lengths[]{unit.vps.size(), unit.sps.size(), unit.pps.size()};
   check_status(CMVideoFormatDescriptionCreateFromHEVCParameterSets(kCFAllocatorDefault,
    3, sets, lengths, 4, nullptr, &format_ref), "HEVC format");
  } else {
   const uint8_t *sets[]{unit.sps.data(), unit.pps.data()};
   const size_t lengths[]{unit.sps.size(), unit.pps.size()};
   check_status(CMVideoFormatDescriptionCreateFromH264ParameterSets(kCFAllocatorDefault,
    2, sets, lengths, 4, &format_ref), "H.264 format");
  }
  format.reset(format_ref);
  const auto dimensions = CMVideoFormatDescriptionGetDimensions(format.get());
  if (dimensions.width < 2 || dimensions.height < 2 || dimensions.width > 4096 || dimensions.height > 4096)
   throw std::runtime_error("Unsupported video dimensions");

  bool is_hdr_10bit = false;
  if (const auto bits = static_cast<CFNumberRef>(CMFormatDescriptionGetExtension(
       format.get(), kCMFormatDescriptionExtension_BitsPerComponent))) {
   int32_t bpc = 8;
   if (CFNumberGetValue(bits, kCFNumberSInt32Type, &bpc) && bpc > 8) is_hdr_10bit = true;
  }
  if (!is_hdr_10bit) {
   if (const auto tf = static_cast<CFStringRef>(CMFormatDescriptionGetExtension(
        format.get(), kCMFormatDescriptionExtension_TransferFunction))) {
    if (CFEqual(tf, kCMFormatDescriptionTransferFunction_ITU_R_2100_HLG) ||
        CFEqual(tf, kCMFormatDescriptionTransferFunction_SMPTE_ST_2084_PQ))
     is_hdr_10bit = true;
   }
  }
  const int32_t pixel_format = is_hdr_10bit
   ? kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange
   : kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange;
  CFPtr<CFNumberRef> pixel(CFNumberCreate(kCFAllocatorDefault, kCFNumberSInt32Type, &pixel_format));
  if (!pixel) throw std::runtime_error("Could not allocate video format");
  const void *keys[]{kCVPixelBufferPixelFormatTypeKey};
  const void *values[]{pixel.get()};
  CFPtr<CFDictionaryRef> attributes(CFDictionaryCreate(kCFAllocatorDefault, keys, values, 1,
   &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks));
  if (!attributes) throw std::runtime_error("Could not allocate video attributes");
  const VTDecompressionOutputCallbackRecord callback{decoded, nullptr};
  VTDecompressionSessionRef session_ref = nullptr;
  check_status(VTDecompressionSessionCreate(kCFAllocatorDefault, format.get(), nullptr, attributes.get(),
   &callback, &session_ref), "VideoToolbox session");
  session.reset(session_ref);
  VTSessionSetProperty(session.get(), kVTDecompressionPropertyKey_RealTime, kCFBooleanTrue);
  active_codec = unit.codec;
  vps = unit.vps;
  sps = unit.sps;
  pps = unit.pps;
 }

 VideoCodec active_codec = VideoCodec::H264;
 CFPtr<CMVideoFormatDescriptionRef> format;
 CFPtr<VTDecompressionSessionRef> session;
 std::vector<uint8_t> vps, sps, pps;
};

struct Socket {
 int fd = -1;
 Socket() = default;
 explicit Socket(int handle) : fd(handle) {}
 Socket(const Socket &) = delete;
 Socket &operator=(const Socket &) = delete;
 Socket(Socket &&other) noexcept : fd(std::exchange(other.fd, -1)) {}
 Socket &operator=(Socket &&other) noexcept
 {
  if (this != &other) {
   if (fd >= 0) close(fd);
   fd = std::exchange(other.fd, -1);
  }
  return *this;
 }
 ~Socket() { if (fd >= 0) close(fd); }
};

std::string pc_name()
{
 CFPtr<CFStringRef> name(SCDynamicStoreCopyLocalHostName(nullptr));
 char hostname[256]{};
 if (name && CFStringGetCString(name.get(), hostname, sizeof(hostname), kCFStringEncodingUTF8))
  return hostname;
 return "Mac";
}

struct Advertisement {
 explicit Advertisement(std::string slot_id) : id(std::move(slot_id)), pc(pc_name()) {}
 ~Advertisement() { if (ref) DNSServiceRefDeallocate(ref); }

 void publish(uint16_t port, const std::string &name)
 {
  struct Record {
   explicit Record() { TXTRecordCreate(&record, uint16_t(sizeof(buffer)), buffer); }
   ~Record() { TXTRecordDeallocate(&record); }
   void set(const char *key, const std::string &value)
   {
    check_status(TXTRecordSetValue(&record, key, uint8_t(value.size()), value.data()), "Bonjour TXT");
   }
   uint8_t buffer[512];
   TXTRecordRef record;
  } txt;
  txt.set("version", "1");
  txt.set("protocol", "rtp-h264");
  txt.set("video", "hevc,h264");
  txt.set("transport", "udp");
  txt.set("slot", "1");
  txt.set("id", id);
  txt.set("name", name);
  txt.set("pc", pc);
  txt.set("audio", "opus,pcm");
  const auto length = TXTRecordGetLength(&txt.record);
  const auto data = TXTRecordGetBytesPtr(&txt.record);
  if (ref) {
   check_status(DNSServiceUpdateRecord(ref, nullptr, 0, length, data, 0), "Bonjour update");
  } else {
   const auto instance = "CamSure-" + id + "-" + std::to_string(port);
   check_status(DNSServiceRegister(&ref, 0, 0, instance.c_str(), "_camsure-rtp._udp", "local.",
    nullptr, htons(port), length, data, registered, this), "Bonjour registration");
  }
 }

 static void registered(DNSServiceRef, DNSServiceFlags, DNSServiceErrorType status,
  const char *, const char *, const char *, void *context)
 {
  auto &advertisement = *static_cast<Advertisement *>(context);
  advertisement.error = status;
  advertisement.ready = status == kDNSServiceErr_NoError;
 }

 std::string id, pc;
 DNSServiceRef ref = nullptr;
 DNSServiceErrorType error = kDNSServiceErr_NoError;
 bool ready = false;
};

enum class Status { stopped, starting, available, connecting, live, failed };
enum class MicrophoneStatus { off, waiting_video, waiting_phone, receiving };

LatencyProfile parse_latency_profile(const char *value)
{
 if (!value) return LatencyProfile::Balanced;
 if (std::strcmp(value, "ultra-low") == 0) return LatencyProfile::UltraLow;
 if (std::strcmp(value, "stable") == 0) return LatencyProfile::Stable;
 return LatencyProfile::Balanced;
}

const char *latency_profile_id(LatencyProfile profile)
{
 switch (profile) {
 case LatencyProfile::UltraLow: return "ultra-low";
 case LatencyProfile::Stable: return "stable";
 case LatencyProfile::Balanced:
 default: return "balanced";
 }
}

class MacOpusDecoder {
public:
 ~MacOpusDecoder()
 {
  if (converter) AudioConverterDispose(converter);
 }

 bool decode(const uint8_t *payload, size_t size, uint8_t channels, std::array<std::vector<float>, 2> &out)
 {
  if (!payload || size == 0 || (channels != 1 && channels != 2)) return false;
  if (!ensure_converter(channels)) return false;

  struct InputState {
   const uint8_t *data;
   UInt32 size;
   UInt32 channels;
   bool consumed;
   AudioStreamPacketDescription desc;
  } state{payload, UInt32(size), channels, false, {0, in_frames_per_packet == 0 ? UInt32(opus_frames) : 0, UInt32(size)}};

  auto input_proc = [](AudioConverterRef, UInt32 *ioNumberDataPackets, AudioBufferList *ioData,
   AudioStreamPacketDescription **outDataPacketDescription, void *inUserData) -> OSStatus {
   auto &st = *static_cast<InputState *>(inUserData);
   if (st.consumed || *ioNumberDataPackets == 0) {
    *ioNumberDataPackets = 0;
    if (outDataPacketDescription) *outDataPacketDescription = nullptr;
    return noErr;
   }
   st.consumed = true;
   ioData->mNumberBuffers = 1;
   ioData->mBuffers[0].mNumberChannels = st.channels;
   ioData->mBuffers[0].mDataByteSize = st.size;
   ioData->mBuffers[0].mData = const_cast<uint8_t *>(st.data);
   *ioNumberDataPackets = 1;
   if (outDataPacketDescription) *outDataPacketDescription = &st.desc;
   return noErr;
  };

  out[0].resize(opus_frames);
  if (channels == 2)
   out[1].resize(opus_frames);
  else
   out[1].clear();

  alignas(AudioBufferList) uint8_t abl_storage[sizeof(AudioBufferList) + sizeof(AudioBuffer)]{};
  auto *abl = reinterpret_cast<AudioBufferList *>(abl_storage);
  abl->mNumberBuffers = channels;
  for (uint8_t ch = 0; ch < channels; ++ch) {
   abl->mBuffers[ch].mNumberChannels = 1;
   abl->mBuffers[ch].mDataByteSize = UInt32(opus_frames * sizeof(float));
   abl->mBuffers[ch].mData = out[ch].data();
  }

  UInt32 out_packets = UInt32(opus_frames);
  const OSStatus st = AudioConverterFillComplexBuffer(converter, input_proc, &state, &out_packets, abl, nullptr);
  if (st != noErr || out_packets == 0) {
   AudioConverterReset(converter);
   return false;
  }
  if (out_packets < opus_frames) {
   out[0].resize(out_packets);
   if (channels == 2) out[1].resize(out_packets);
  }
  return true;
 }

private:
 bool ensure_converter(uint8_t channels)
 {
  if (converter && current_channels == channels) return true;
  if (converter) {
   AudioConverterDispose(converter);
   converter = nullptr;
   current_channels = 0;
  }
  AudioStreamBasicDescription in_fmt{};
  in_fmt.mSampleRate = double(pcm_rate);
  in_fmt.mFormatID = kAudioFormatOpus;
  in_fmt.mChannelsPerFrame = channels;
  in_fmt.mFramesPerPacket = UInt32(opus_frames);

  AudioStreamBasicDescription out_fmt{};
  out_fmt.mSampleRate = double(pcm_rate);
  out_fmt.mFormatID = kAudioFormatLinearPCM;
  out_fmt.mFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsNonInterleaved | kAudioFormatFlagIsPacked;
  out_fmt.mFramesPerPacket = 1;
  out_fmt.mChannelsPerFrame = channels;
  out_fmt.mBitsPerChannel = 32;
  out_fmt.mBytesPerFrame = sizeof(float);
  out_fmt.mBytesPerPacket = sizeof(float);

  in_frames_per_packet = in_fmt.mFramesPerPacket;
  if (AudioConverterNew(&in_fmt, &out_fmt, &converter) != noErr || !converter) {
   converter = nullptr;
   in_fmt.mFramesPerPacket = 0;
   in_frames_per_packet = 0;
   if (AudioConverterNew(&in_fmt, &out_fmt, &converter) != noErr || !converter) {
    converter = nullptr;
    return false;
   }
  }
  current_channels = channels;
  return true;
 }

 AudioConverterRef converter = nullptr;
 uint8_t current_channels = 0;
 UInt32 in_frames_per_packet = UInt32(opus_frames);
};

std::string source_name(obs_source_t *source)
{
 const char *name = obs_source_get_name(source);
 std::string text = name ? name : "Camera";
 if (text.size() > 192) {
  size_t end = 192;
  while (end && (static_cast<unsigned char>(text[end]) & 0xc0) == 0x80) --end;
  text.resize(end);
 }
 return text.empty() ? "Camera" : text;
}

struct PendingFrame {
 Image image;
 uint64_t timestamp = 0, generation = 0;
 Time available;
};

class Receiver {
public:
 Receiver(std::string id, std::string name, int initial_tally = -1,
  LatencyProfile initial_profile = LatencyProfile::Balanced)
  : advertised_name(std::move(name)), target_tally(std::clamp(initial_tally, -1, 2)),
    target_latency_profile(initial_profile)
 {
  microphone.set_latency_profile(initial_profile);
  microphone.set_opus_decoder([dec = opus_decoder](const uint8_t *payload, size_t size,
   uint8_t channels, std::array<std::vector<float>, 2> &out) {
   return dec->decode(payload, size, channels, out);
  });
  worker = std::thread([this, id = std::move(id)] { run(id); });
 }

 ~Receiver()
 {
  stop.store(true);
  worker.join();
 }

 Status status() const { return current.load(); }

 void set_microphone_enabled(bool enabled)
 {
  if (microphone_enabled.load() == enabled) return;
  std::lock_guard<std::mutex> lock(mutex);
  microphone_enabled.store(enabled);
  microphone.clear();
  ++audio_generation;
  last_audio_output.store(0);
 }

 bool microphone_live() const
 {
  const auto last = last_audio_output.load();
  return last && os_gettime_ns() - last < 2'000'000'000ULL;
 }

 void set_latency_profile(LatencyProfile profile)
 {
  if (target_latency_profile.exchange(profile) == profile) return;
  std::lock_guard<std::mutex> lock(mutex);
  microphone.set_latency_profile(profile);
 }

 void present_audio(obs_source_t *source)
 {
  if (!microphone_enabled.load()) return;
  for (size_t i = 0; i < pcm_queue_capacity; ++i) {
   std::optional<AudioOutput> output;
   uint64_t epoch;
   {
    std::lock_guard<std::mutex> lock(mutex);
    epoch = audio_generation.load();
    output = microphone.take_planar(Clock::now(), os_gettime_ns());
   }
   if (!output || epoch != audio_generation.load()) return;
   obs_source_audio audio{};
   audio.data[0] = reinterpret_cast<const uint8_t *>(output->planes[0].data());
   if (output->channels == 2) {
    audio.data[1] = reinterpret_cast<const uint8_t *>(output->planes[1].data());
    audio.speakers = SPEAKERS_STEREO;
    audio.format = AUDIO_FORMAT_FLOAT_PLANAR;
   } else {
    audio.speakers = SPEAKERS_MONO;
    audio.format = AUDIO_FORMAT_FLOAT;
   }
   audio.frames = uint32_t(output->planes[0].size());
   audio.samples_per_sec = pcm_rate;
   audio.timestamp = output->timestamp;
   obs_source_output_audio(source, &audio);
   if (const char *uuid = source ? obs_source_get_uuid(source) : nullptr; uuid && *uuid) {
    camsure::AudioFeedPacket feed_packet{};
    feed_packet.planes[0] = output->planes[0].data();
    feed_packet.planes[1] = output->channels == 2 ? output->planes[1].data() : nullptr;
    feed_packet.frames = audio.frames;
    feed_packet.sample_rate = pcm_rate;
    feed_packet.channels = output->channels;
    feed_packet.timestamp_ns = output->timestamp;
    camsure::AudioFeedBus::instance().publish(uuid, feed_packet);
   }
   if (epoch == audio_generation.load()) last_audio_output.store(os_gettime_ns());
   ++submitted_audio;
  }
 }

 void rename(std::string name)
 {
  std::lock_guard<std::mutex> lock(mutex);
  advertised_name = std::move(name);
 }

 void set_tally(int tally)
 {
  const int clamped = std::clamp(tally, -1, 2);
  target_tally.store(clamped);
 }

 void trigger_identify(std::string name)
 {
  std::lock_guard<std::mutex> lock(mutex);
  if (identify_seq < std::numeric_limits<uint32_t>::max()) ++identify_seq;
  identify_name = camsure::control::sanitize_value(name, 48);
 }

 std::string health_summary() const
 {
  std::lock_guard<std::mutex> lock(mutex);
  return current_health.format_summary();
 }

 bool send_zoom(double value, uint32_t expected_ssrc, uint64_t expected_nonce)
 {
  std::lock_guard<std::mutex> lock(mutex);
  if (!control_active || expected_ssrc == 0 || expected_nonce == 0 ||
      current_zoom.ssrc != expected_ssrc || current_zoom.nonce != expected_nonce ||
      !current_zoom.available()) {
   return false;
  }
  const float clamped = float(std::clamp(value, double(current_zoom.minimum), double(current_zoom.maximum)));
  for (auto &item : pending_cmds) {
   if (item.zoom_req.has_value() && item.ssrc == expected_ssrc && item.nonce == expected_nonce) {
    item.zoom_req = clamped;
    return true;
   }
  }
  if (pending_cmds.size() >= 16) return false;
  pending_cmds.push_back(PendingCmd{"", "", clamped, expected_ssrc, expected_nonce});
  return true;
 }

 bool send_command(const std::string &cmd, const std::string &val, uint32_t expected_ssrc, uint64_t expected_nonce)
 {
  const std::string clean_cmd = camsure::control::sanitize_value(cmd, 32);
  if (clean_cmd.empty()) return false;
  const std::string clean_val = camsure::control::sanitize_value(val, 64);
  std::lock_guard<std::mutex> lock(mutex);
  if (!control_active || expected_ssrc == 0 || expected_nonce == 0 ||
      current_zoom.ssrc != expected_ssrc || current_zoom.nonce != expected_nonce) {
   return false;
  }
  const bool coalesce = clean_cmd == "focus_dist" || clean_cmd == "wb_kelvin" ||
   clean_cmd == "ev" || clean_cmd == "iso" || clean_cmd == "shutter_ns";
  if (coalesce) {
   for (auto &item : pending_cmds) {
    if (!item.zoom_req.has_value() && item.cmd == clean_cmd &&
        item.ssrc == expected_ssrc && item.nonce == expected_nonce) {
     item.val = clean_val;
     return true;
    }
   }
  }
  if (pending_cmds.size() >= 16) return false;
  pending_cmds.push_back(PendingCmd{clean_cmd, clean_val, std::nullopt, expected_ssrc, expected_nonce});
  return true;
 }

 uint32_t set_cue(camsure::CueMode mode, const std::string &text, const camsure::ZoomState &expected)
 {
  std::lock_guard<std::mutex> lock(mutex);
  if (!control_active || !current_crew.supported || !expected.nonce ||
      current_zoom.ssrc != expected.ssrc || current_zoom.nonce != expected.nonce) return 0;
  return crew.set(mode, camsure::control::sanitize_value(text, 64), current_zoom.nonce);
 }

 void dock_snapshot(camsure::PhoneTelemetry &telemetry, camsure::ZoomState &zoom,
  camsure::RemoteCapabilities &caps, camsure::RemoteControlState &controls, camsure::CrewStatus &crew_status) const
 {
  std::lock_guard<std::mutex> lock(mutex);
  telemetry = current_health.to_telemetry();
  telemetry.kf_requests = current_kf_requests;
  zoom = current_zoom;
  caps = current_caps;
  controls = current_controls;
  crew_status = current_crew;
  crew_status.outgoing = crew.outgoing(current_zoom.nonce);
 }

 void present(obs_source_t *source)
 {
  PendingFrame pending;
  bool clear = false;
  {
   std::lock_guard<std::mutex> lock(mutex);
   clear = std::exchange(clear_output, false);
   pending = std::move(latest);
  }
  if (clear) obs_source_output_video2(source, nullptr);
  if (!pending.image || Clock::now() - pending.available >= 100ms) return;
  auto *image = pending.image.get();
  if (CVPixelBufferGetPlaneCount(image) != 2 ||
      CVPixelBufferLockBaseAddress(image, kCVPixelBufferLock_ReadOnly) != kCVReturnSuccess) return;
  obs_source_frame2 frame{};
  const OSType cv_fmt = CVPixelBufferGetPixelFormatType(image);
  const bool is_p010 = cv_fmt == kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange ||
   cv_fmt == kCVPixelFormatType_420YpCbCr10BiPlanarFullRange;
  frame.format = is_p010 ? VIDEO_FORMAT_P010 : VIDEO_FORMAT_NV12;
  frame.width = uint32_t(CVPixelBufferGetWidth(image));
  frame.height = uint32_t(CVPixelBufferGetHeight(image));
  for (size_t plane = 0; plane < 2; ++plane) {
   frame.data[plane] = static_cast<uint8_t *>(CVPixelBufferGetBaseAddressOfPlane(image, plane));
   frame.linesize[plane] = uint32_t(CVPixelBufferGetBytesPerRowOfPlane(image, plane));
  }
  frame.timestamp = pending.timestamp;
  const auto matrix = static_cast<CFStringRef>(CVBufferCopyAttachment(image, kCVImageBufferYCbCrMatrixKey, nullptr));
  const bool bt601 = matrix && CFEqual(matrix, kCVImageBufferYCbCrMatrix_ITU_R_601_4);
  if (matrix) CFRelease(matrix);
  const auto trc_key = static_cast<CFStringRef>(CVBufferCopyAttachment(image, kCVImageBufferTransferFunctionKey, nullptr));
  video_colorspace cs = bt601 ? VIDEO_CS_601 : VIDEO_CS_709;
  video_trc trc = VIDEO_TRC_SRGB;
  if (trc_key) {
   if (CFEqual(trc_key, kCVImageBufferTransferFunction_ITU_R_2100_HLG)) {
    cs = VIDEO_CS_2100_HLG;
    trc = VIDEO_TRC_HLG;
   } else if (CFEqual(trc_key, kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ)) {
    cs = VIDEO_CS_2100_PQ;
    trc = VIDEO_TRC_PQ;
   }
   CFRelease(trc_key);
  }
  const bool full_range = cv_fmt == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange ||
   cv_fmt == kCVPixelFormatType_420YpCbCr10BiPlanarFullRange;
  frame.range = full_range ? VIDEO_RANGE_FULL : VIDEO_RANGE_PARTIAL;
  frame.trc = static_cast<uint8_t>(trc);
  video_format_get_parameters_for_format(cs, frame.range, frame.format,
   frame.color_matrix, frame.color_range_min, frame.color_range_max);
  if (frame.data[0] && frame.data[1]) {
   obs_source_output_video2(source, &frame); // libobs copies the planes before returning.
   current_width.store(frame.width);
   current_height.store(frame.height);
   std::lock_guard<std::mutex> lock(mutex);
   if (pending.generation == generation) {
    last_presented = Clock::now();
    ++presented_frames;
   }
  }
  CVPixelBufferUnlockBaseAddress(image, kCVPixelBufferLock_ReadOnly);
 }

 uint32_t frame_width() const { return current_width.load(); }
 uint32_t frame_height() const { return current_height.load(); }

private:
 void flush(uint64_t lease)
 {
  current_width.store(0);
  current_height.store(0);
  std::lock_guard<std::mutex> lock(mutex);
  generation = lease;
  latest = {};
  clear_output = true;
  last_presented = {};
  microphone.reset_clock();
  ++audio_generation;
  last_audio_output.store(0);
 }

 void run(const std::string &id) noexcept
 {
  try {
   receive(id);
  } catch (const std::exception &error) {
   blog(LOG_ERROR, "[CamSure] Mac Wi-Fi receiver stopped: %s", error.what());
   flush(0);
   current.store(Status::failed);
  }
 }

 void receive(const std::string &id)
 {
  Slot slot(id);
  Socket media, tcp_listen;
  uint16_t port = 0;
  for (int attempt = 0; attempt < 8; ++attempt) {
   Socket udp{socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)};
   if (udp.fd < 0) throw std::runtime_error("Could not open a Wi-Fi UDP socket");
   const int buffer_size = 2 * 1024 * 1024;
   setsockopt(udp.fd, SOL_SOCKET, SO_RCVBUF, &buffer_size, sizeof(buffer_size));
   sockaddr_in address{};
   address.sin_family = AF_INET;
   address.sin_len = sizeof(address);
   if (bind(udp.fd, reinterpret_cast<sockaddr *>(&address), sizeof(address)) != 0)
    throw std::runtime_error("Could not bind the Wi-Fi receiver");
   socklen_t address_size = sizeof(address);
   if (getsockname(udp.fd, reinterpret_cast<sockaddr *>(&address), &address_size) != 0)
    throw std::runtime_error("Could not read the Wi-Fi receiver port");
   const uint16_t candidate_port = ntohs(address.sin_port);

   Socket tcp{socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)};
   if (tcp.fd >= 0) {
    const int yes = 1;
    setsockopt(tcp.fd, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    fcntl(tcp.fd, F_SETFL, O_NONBLOCK);
    sockaddr_in tcp_addr{};
    tcp_addr.sin_family = AF_INET;
    tcp_addr.sin_len = sizeof(tcp_addr);
    tcp_addr.sin_port = htons(candidate_port);
    if (bind(tcp.fd, reinterpret_cast<sockaddr *>(&tcp_addr), sizeof(tcp_addr)) == 0 &&
        listen(tcp.fd, 4) == 0) {
     media = std::move(udp);
     tcp_listen = std::move(tcp);
     port = candidate_port;
     break;
    }
   }
   if (attempt == 7) {
    media = std::move(udp);
    port = candidate_port;
    blog(LOG_WARNING, "[CamSure] Mac Wi-Fi control TCP bind failed on port %u; video remains active", unsigned(port));
   }
  }
  Socket tcp_client;
  sockaddr_in tcp_peer{};
  std::vector<uint8_t> tcp_rx, tcp_tx;
  size_t tcp_tx_offset = 0;
  camsure::control::ControlSession control_session;
  camsure::control::ControlHandshake control_handshake;
  Time tcp_connected_at{};
  bool awaiting_control_reply = false;
  auto last_control_tx = Clock::now();
  int sent_tally = 0;
  uint32_t sent_identify = 0;
  std::optional<std::string> sent_cue;
  uint32_t control_req_seq = 0;
  auto close_tcp_client = [&](const char *reason) {
   if (reason && control_session.active())
    blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 control closed (%s)", reason);
   tcp_client = Socket{};
   tcp_rx.clear();
   tcp_tx.clear();
   tcp_tx_offset = 0;
   control_session.reset();
   control_handshake.reset();
   tcp_connected_at = {};
   awaiting_control_reply = false;
   sent_cue.reset();
   {
    std::lock_guard<std::mutex> lock(mutex);
    control_active = false;
    current_health = {};
    current_zoom = {};
    current_caps = {};
    current_controls = {};
    current_crew = {};
    crew.clear();
    pending_cmds.clear();
   }
  };

  Advertisement discovery(id);
  std::string published_name;
  H264Reassembler reassembler;
  LatencyProfile active_profile = target_latency_profile.load();
  RtpReorderBuffer reorder(active_profile);
  Decoder decoder;
  auto last_report = Clock::now();
  uint64_t lease = 0, packet_count = 0, decoded_count = 0, decode_failures = 0, keyframe_requests = 0, nacks_sent = 0;
  sockaddr_in media_peer{};
  bool has_media_peer = false;
  uint32_t media_ssrc = 0;
  auto maybe_request_keyframe = [&](Time now, bool force_decode_error) {
   if (!has_media_peer) return;
   if (const auto request = reassembler.consume_keyframe_request(media_ssrc, now, force_decode_error)) {
    sendto(media.fd, request->data(), request->size(), MSG_DONTWAIT,
     reinterpret_cast<const sockaddr *>(&media_peer), sizeof(media_peer));
    ++keyframe_requests;
    std::lock_guard<std::mutex> lock(mutex);
    current_kf_requests = keyframe_requests;
   }
  };
  auto maybe_send_nack = [&](Time now) {
   if (!has_media_peer) return;
   if (const auto nack = reorder.consume_nack_or_telemetry(media_ssrc, now)) {
    sendto(media.fd, nack->data(), nack->size(), MSG_DONTWAIT,
     reinterpret_cast<const sockaddr *>(&media_peer), sizeof(media_peer));
    ++nacks_sent;
   }
  };
   uint64_t obs_origin = 0;
   int64_t pts_origin = 0;
   bool waiting = true;
   bool live = false;
   auto sync_lease = [&]() {
    if (lease == slot.generation()) return;
    lease = slot.generation();
    live = false;
    has_media_peer = false;
    media_ssrc = 0;
    if (tcp_client.fd >= 0) {
     bool keep_pending_client = false;
     if (!control_session.active() && slot.reserved()) {
      if (const auto ssrc = control_handshake.pending_ssrc())
       keep_pending_client = slot.owns_stream(tcp_peer.sin_addr.s_addr, *ssrc);
      else
       keep_pending_client = slot.owns_peer(tcp_peer.sin_addr.s_addr);
     }
     if (!keep_pending_client)
      close_tcp_client("lease changed");
    }
    reassembler = {};
    reorder.reset();
    decoder.reset();
    waiting = true;
    obs_origin = 0;
    flush(lease);
   };

  while (!stop.load()) {
   std::string name;
   {
    std::lock_guard<std::mutex> lock(mutex);
    name = advertised_name;
   }
   if (published_name != name) {
    discovery.publish(port, name);
    published_name = std::move(name);
   }
   std::vector<pollfd> descriptors{
    {media.fd, POLLIN, 0},
    {DNSServiceRefSockFD(discovery.ref), POLLIN, 0}
   };
   if (descriptors[1].fd < 0) throw std::runtime_error("Could not open Bonjour socket");
   const size_t tcp_listen_idx = tcp_listen.fd >= 0 ? descriptors.size() : size_t(-1);
   if (tcp_listen.fd >= 0) descriptors.push_back({tcp_listen.fd, POLLIN, 0});
   const size_t tcp_client_idx = tcp_client.fd >= 0 ? descriptors.size() : size_t(-1);
   if (tcp_client.fd >= 0) {
    short events = POLLIN;
    if (tcp_tx_offset < tcp_tx.size()) events |= POLLOUT;
    descriptors.push_back({tcp_client.fd, events, 0});
   }
   const auto desired_profile = target_latency_profile.load();
   if (desired_profile != active_profile) {
    active_profile = desired_profile;
    reorder.set_profile(active_profile);
   }
   if (poll(descriptors.data(), nfds_t(descriptors.size()), reorder.has_pending_gap() ? 2 : 20) < 0) {
    if (errno == EINTR) continue;
    throw std::runtime_error("Wi-Fi receiver poll failed");
   }
   if ((descriptors[0].revents | descriptors[1].revents) & (POLLERR | POLLHUP | POLLNVAL))
    throw std::runtime_error("Wi-Fi or Bonjour socket closed");
   if (descriptors[1].revents & POLLIN) {
    check_status(DNSServiceProcessResult(discovery.ref), "Bonjour");
    check_status(discovery.error, "Bonjour registration");
   }
   const auto now = Clock::now();
   slot.expire(now);
   sync_lease();
   reassembler.expire(now);
   Time presented;
   {
    std::lock_guard<std::mutex> lock(mutex);
    presented = last_presented;
   }
   live = lease == slot.generation() && presented != Time{} && now - presented < 2s;
   std::vector<AccessUnit> ready_units;
   if (descriptors[0].revents & POLLIN) {
    for (int burst = 0; burst < 64; ++burst) {
     uint8_t data[max_datagram + 1];
     sockaddr_in peer{};
     socklen_t peer_size = sizeof(peer);
     const auto received = recvfrom(media.fd, data, sizeof(data), MSG_DONTWAIT, reinterpret_cast<sockaddr *>(&peer), &peer_size);
     if (received < 0) {
      if (errno == EINTR) continue;
      if (errno == EAGAIN || errno == EWOULDBLOCK) break;
      throw std::runtime_error("Could not read the Wi-Fi camera datagram");
     }
     if (received == 0) break;
     const auto packet_now = Clock::now();
     const auto length = size_t(received);
     if (Slot::is_message(data, length)) {
      const auto previous_lease = lease;
      const auto response = slot.reply(data, length, peer.sin_addr.s_addr, packet_now, live);
      if (response)
       sendto(media.fd, response->data(), response->size(), MSG_DONTWAIT, reinterpret_cast<sockaddr *>(&peer), peer_size);
      sync_lease();
      if (lease != previous_lease) ready_units.clear();
     } else if (is_pcm(data, length)) {
      if (microphone_enabled.load() && lease == slot.generation()) {
       if (auto block = parse_pcm(data, length, peer.sin_addr.s_addr, slot, packet_now)) {
        std::lock_guard<std::mutex> lock(mutex);
        if (microphone_enabled.load()) microphone.push(std::move(*block));
       }
      }
     } else if (is_opus(data, length)) {
      if (microphone_enabled.load() && lease == slot.generation()) {
       if (auto datagram = parse_opus(data, length, peer.sin_addr.s_addr, slot, packet_now)) {
        std::lock_guard<std::mutex> lock(mutex);
        if (microphone_enabled.load()) microphone.push_opus(std::move(*datagram));
       }
      }
     } else if (slot.accepts(data, length, peer.sin_addr.s_addr)) {
      media_peer = peer;
      has_media_peer = true;
      media_ssrc = (uint32_t(data[8]) << 24) | (uint32_t(data[9]) << 16) | (uint32_t(data[10]) << 8) | data[11];
      ++packet_count;
      auto units = reorder.push(reassembler, data, length, packet_now);
      for (auto &unit : units) {
       if (!waiting || unit.keyframe)
        ready_units.push_back(std::move(unit));
      }
     }
    }
   }
   if (lease == slot.generation()) {
    auto expired_units = reorder.flush_due(reassembler, now);
    for (auto &unit : expired_units) {
     if (!waiting || unit.keyframe)
      ready_units.push_back(std::move(unit));
    }
   }
   for (const auto &unit : ready_units) {
    try {
     auto image = decoder.decode(unit);
     waiting = false;
     if (image) {
      const auto available = Clock::now();
      ++decoded_count;
      if (available - now < 100ms) {
       const auto host_now = os_gettime_ns();
       const auto offset = unit.pts_us - pts_origin;
       const auto host_elapsed_us = (host_now - obs_origin) / 1000;
       const bool initial_or_reset = !obs_origin || offset < 0;
       const bool reanchor = initial_or_reset || uint64_t(offset) > host_elapsed_us + 300000 ||
        uint64_t(offset) + 300000 < host_elapsed_us;
       std::lock_guard<std::mutex> lock(mutex);
       // Keep the same clock across a short decoder recovery. Rebase both
       // tracks after a lease change or a larger source/host clock jump.
       if (reanchor) {
        obs_origin = host_now;
        pts_origin = unit.pts_us;
        if (initial_or_reset) {
         microphone.anchor(pts_origin, obs_origin);
         ++audio_generation;
         last_audio_output.store(0);
        } else {
         microphone.reanchor_clock(pts_origin, obs_origin);
        }
       }
       const auto timestamp = obs_origin + uint64_t(unit.pts_us - pts_origin) * 1000;
       latest = PendingFrame{std::move(image), timestamp, lease, available};
      }
     }
    } catch (const std::exception &error) {
     if (++decode_failures < 5 || decode_failures % 100 == 0)
      blog(LOG_WARNING, "[CamSure] Mac Wi-Fi decode recovery: %s", error.what());
     decoder.reset();
     waiting = true;
     maybe_request_keyframe(now, true);
    }
   }
   maybe_send_nack(now);
   maybe_request_keyframe(now, false);

   auto publish_control_state = [&]() {
    std::lock_guard<std::mutex> lock(mutex);
    control_active = control_session.active();
    current_health = control_session.health();
    current_zoom = control_session.zoom();
    current_caps = control_session.capabilities();
    current_controls = control_session.controls();
    current_crew = control_session.crew_status();
   };
   auto start_control_poll = [&]() {
    const int t = target_tally.load();
    uint32_t id_seq = 0;
    std::string id_name;
    {
     std::lock_guard<std::mutex> lock(mutex);
     id_seq = identify_seq;
     id_name = identify_name;
    }
#ifdef CAMSURE_CAMERA_DOCK
    tcp_tx = control_session.make_poll(t, id_seq, id_name, std::string_view{});
    sent_cue = std::string{};
#else
    tcp_tx = control_session.make_poll(t, id_seq, id_name);
    sent_cue.reset();
#endif
    tcp_tx_offset = 0;
    awaiting_control_reply = true;
    last_control_tx = now;
    sent_tally = t;
    sent_identify = id_seq;
    blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 control connected (ssrc=%u, crew=%d)",
     unsigned(control_session.ssrc()), control_session.crew_status().supported ? 1 : 0);
   };

   if (tcp_listen_idx != size_t(-1) && (descriptors[tcp_listen_idx].revents & POLLIN)) {
    sockaddr_in peer{};
    socklen_t peer_size = sizeof(peer);
    const int accepted = accept(tcp_listen.fd, reinterpret_cast<sockaddr *>(&peer), &peer_size);
    if (accepted >= 0) {
     close_tcp_client("replaced by new connection");
     fcntl(accepted, F_SETFL, O_NONBLOCK);
     const int nodelay = 1;
     setsockopt(accepted, IPPROTO_TCP, TCP_NODELAY, &nodelay, sizeof(nodelay));
     const int nosigpipe = 1;
     setsockopt(accepted, SOL_SOCKET, SO_NOSIGPIPE, &nosigpipe, sizeof(nosigpipe));
     tcp_client = Socket{accepted};
     tcp_peer = peer;
     tcp_connected_at = now;
    }
   }
   if (tcp_client_idx != size_t(-1) && tcp_client.fd >= 0) {
    const short rev = descriptors[tcp_client_idx].revents;
    if (rev & (POLLERR | POLLNVAL)) {
     close_tcp_client("socket error");
    } else {
     if ((rev & POLLOUT) && tcp_tx_offset < tcp_tx.size()) {
      const auto sent = send(tcp_client.fd, tcp_tx.data() + tcp_tx_offset, tcp_tx.size() - tcp_tx_offset, MSG_DONTWAIT);
      if (sent > 0) {
       tcp_tx_offset += size_t(sent);
       if (tcp_tx_offset >= tcp_tx.size()) { tcp_tx.clear(); tcp_tx_offset = 0; }
      } else if (sent < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
       close_tcp_client("send error");
      }
     }
     if (tcp_client.fd >= 0 && (rev & POLLIN)) {
      uint8_t buf[2048];
      const auto n = recv(tcp_client.fd, buf, sizeof(buf), MSG_DONTWAIT);
      if (n == 0 || (n < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR)) {
       close_tcp_client(n == 0 ? "peer closed" : "recv error");
      } else if (n > 0) {
       if (tcp_rx.size() + size_t(n) > 4096) close_tcp_client("rx overflow");
       else tcp_rx.insert(tcp_rx.end(), buf, buf + n);
      }
      while (tcp_client.fd >= 0 && !tcp_rx.empty()) {
       camsure::control::FrameV2 frame;
       const auto consumed = camsure::control::try_parse_frame(tcp_rx.data(), tcp_rx.size(), frame);
       if (!consumed) {
        blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 rejected malformed or legacy frame");
        close_tcp_client("invalid frame");
        break;
       }
       if (*consumed == 0) break;
       tcp_rx.erase(tcp_rx.begin(), tcp_rx.begin() + ptrdiff_t(*consumed));
       const bool stream_owned = slot.owns_stream(tcp_peer.sin_addr.s_addr, frame.ssrc);
       const bool was_active = control_session.active();
       const auto action = control_handshake.receive(control_session, frame, stream_owned, now);
       if (action == camsure::control::HandshakeAction::rejected) {
        blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 rejected frame (type=%u, ssrc=%u, owned=%d)",
         unsigned(frame.type), unsigned(frame.ssrc), stream_owned ? 1 : 0);
        close_tcp_client("handshake or session rejected");
        break;
       }
       if (action == camsure::control::HandshakeAction::accepted) {
        if (was_active) awaiting_control_reply = false;
        publish_control_state();
        if (!was_active) start_control_poll();
       }
      }
     }
     if (tcp_client.fd >= 0 && (rev & POLLHUP)) {
      close_tcp_client("peer hangup");
     }
     if (tcp_client.fd >= 0 && control_handshake.has_pending()) {
      const auto pending_ssrc = *control_handshake.pending_ssrc();
      const auto pending_action = control_handshake.poll_pending(
       control_session, slot.owns_stream(tcp_peer.sin_addr.s_addr, pending_ssrc), now);
      if (pending_action == camsure::control::HandshakeAction::rejected) {
       blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 pending HELLO timed out without matching slot lease (ssrc=%u)",
        unsigned(pending_ssrc));
       close_tcp_client("pending HELLO timeout");
      } else if (pending_action == camsure::control::HandshakeAction::accepted) {
       publish_control_state();
       start_control_poll();
      }
     } else if (tcp_client.fd >= 0 && !control_session.active() && now - tcp_connected_at >= 2000ms) {
      blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 client timed out before HELLO");
      close_tcp_client("pre-HELLO timeout");
     } else if (tcp_client.fd >= 0 && control_session.active() && awaiting_control_reply &&
                tcp_tx.empty() && now - last_control_tx >= 2500ms) {
      blog(LOG_INFO, "[CamSure] Mac Wi-Fi CSC2 control reply timed out");
      close_tcp_client("reply timeout");
     }
     if (tcp_client.fd >= 0 && control_session.active() && !awaiting_control_reply && tcp_tx.empty()) {
      const int t = target_tally.load();
      uint32_t id_seq = 0;
      std::string id_name;
      std::optional<std::string> cue;
      std::optional<PendingCmd> next_cmd;
      {
       std::lock_guard<std::mutex> lock(mutex);
       id_seq = identify_seq;
       id_name = identify_name;
#ifdef CAMSURE_CAMERA_DOCK
       cue = std::string(crew.for_phone(control_session.nonce()));
#endif
       while (!pending_cmds.empty()) {
        auto candidate = std::move(pending_cmds.front());
        pending_cmds.erase(pending_cmds.begin());
        if (candidate.ssrc == control_session.ssrc() && candidate.nonce == control_session.nonce()) {
         next_cmd = std::move(candidate);
         break;
        }
       }
      }
      if (next_cmd) {
       ++control_req_seq;
       tcp_tx = control_session.make_command(t, id_seq, id_name, control_req_seq,
        next_cmd->cmd, next_cmd->val, next_cmd->zoom_req, cue);
       tcp_tx_offset = 0;
       awaiting_control_reply = true;
       last_control_tx = now;
       sent_tally = t;
       sent_identify = id_seq;
       sent_cue = cue;
      } else if (t != sent_tally || id_seq != sent_identify || cue != sent_cue || now - last_control_tx >= 100ms) {
       tcp_tx = control_session.make_poll(t, id_seq, id_name, cue);
       tcp_tx_offset = 0;
       awaiting_control_reply = true;
       last_control_tx = now;
       sent_tally = t;
       sent_identify = id_seq;
       sent_cue = cue;
      }
     }
    }
   }

   sync_lease();
   if (presented != Time{} && now - presented >= 2s) {
    std::lock_guard<std::mutex> lock(mutex);
    if (last_presented == presented) {
     clear_output = true;
     last_presented = {};
     obs_origin = 0;
     microphone.reset_clock();
     ++audio_generation;
     last_audio_output.store(0);
    }
   }
   current.store(!discovery.ready ? Status::starting : !slot.reserved() ? Status::available :
    live ? Status::live : Status::connecting);
   if (now - last_report >= 5s && (slot.reserved() || packet_count)) {
    uint64_t submitted;
    AudioStats astats;
    {
     std::lock_guard<std::mutex> lock(mutex);
     submitted = presented_frames;
     astats = microphone.stats();
    }
    blog(LOG_INFO, "[CamSure] Mac Wi-Fi slot=%s port=%u packets=%llu decoded=%llu submitted=%llu decode-errors=%llu kf-req=%llu nack=%llu audio-blocks=%llu audio-dup=%llu audio-exp=%llu audio-skew=%llu audio-concealed=%llu audio-fec=%llu",
     id.c_str(), unsigned(port), static_cast<unsigned long long>(packet_count), static_cast<unsigned long long>(decoded_count),
     static_cast<unsigned long long>(submitted), static_cast<unsigned long long>(decode_failures),
     static_cast<unsigned long long>(keyframe_requests), static_cast<unsigned long long>(nacks_sent),
     static_cast<unsigned long long>(submitted_audio.load()),
     static_cast<unsigned long long>(astats.duplicates), static_cast<unsigned long long>(astats.expired),
     static_cast<unsigned long long>(astats.skew_drops), static_cast<unsigned long long>(astats.concealed_samples),
     static_cast<unsigned long long>(astats.fec_recovered));
    last_report = now;
   }
  }
 }

 struct PendingCmd {
  std::string cmd;
  std::string val;
  std::optional<float> zoom_req;
  uint32_t ssrc = 0;
  uint64_t nonce = 0;
 };

 mutable std::mutex mutex;
 std::string advertised_name;
 PendingFrame latest;
 std::shared_ptr<MacOpusDecoder> opus_decoder = std::make_shared<MacOpusDecoder>();
 WirelessAudio microphone;
 std::atomic<bool> microphone_enabled{false};
 std::atomic<LatencyProfile> target_latency_profile{LatencyProfile::Balanced};
 std::atomic<uint32_t> current_width{0}, current_height{0};
 std::atomic<uint64_t> audio_generation{0}, last_audio_output{0}, submitted_audio{0};
 Time last_presented;
 uint64_t generation = 0, presented_frames = 0, current_kf_requests = 0;
 bool clear_output = false;
 std::atomic<int> target_tally{-1};
 uint32_t identify_seq = 0;
 std::string identify_name;
 bool control_active = false;
 camsure::control::PhoneHealth current_health;
 camsure::ZoomState current_zoom;
 camsure::RemoteCapabilities current_caps;
 camsure::RemoteControlState current_controls;
 camsure::CrewStatus current_crew;
 camsure::CrewChannel crew;
 std::vector<PendingCmd> pending_cmds;
 std::atomic<Status> current{Status::starting};
 std::atomic<bool> stop{false};
 std::thread worker;
};

struct Source;
#ifdef CAMSURE_CAMERA_DOCK
std::mutex sources_mutex;
std::unordered_map<obs_source_t *, Source *> live_sources;
#endif

struct Source {
 explicit Source(obs_source_t *source) : obs(source)
 {
#ifdef CAMSURE_CAMERA_DOCK
  std::lock_guard<std::mutex> lock(sources_mutex);
  live_sources[obs] = this;
#endif
 }
 ~Source()
 {
#ifdef CAMSURE_CAMERA_DOCK
  {
   std::lock_guard<std::mutex> lock(sources_mutex);
   live_sources.erase(obs);
  }
#endif
 }
 obs_source_t *obs;
 std::atomic<bool> enabled{true}, start_requested{true};
 std::atomic<bool> receive_microphone{false};
 std::atomic<LatencyProfile> latency_profile{LatencyProfile::Balanced};
 std::atomic<Status> status{Status::starting};
 std::atomic<MicrophoneStatus> microphone_status{MicrophoneStatus::off};
 // UI callbacks keep a receiver alive while the video tick can stop or replace it.
 std::shared_ptr<Receiver> receiver;
 std::shared_ptr<Receiver> current_receiver() const { return std::atomic_load(&receiver); }
 std::string name;
 mutable std::mutex role_mutex;
 std::string role_name;

 std::string current_role_name() const
 {
  std::lock_guard<std::mutex> lock(role_mutex);
  return role_name;
 }
 void set_role_name(std::string role)
 {
  std::lock_guard<std::mutex> lock(role_mutex);
  role_name = std::move(role);
 }
};

const char *label(Status status)
{
 switch (status) {
 case Status::stopped: return "Wi-Fi receiver stopped";
 case Status::starting: return "Starting Wi-Fi receiver…";
 case Status::available: return "Available. Select this camera slot on your phone.";
 case Status::connecting: return "Waiting for video from the phone…";
 case Status::live: return "Live in OBS";
 case Status::failed: return "Wi-Fi receiver failed. See the OBS log.";
 }
 return "";
}

const char *microphone_label(MicrophoneStatus status)
{
 switch (status) {
 case MicrophoneStatus::off: return "Microphone reception off";
 case MicrophoneStatus::waiting_video: return "Waiting for camera video";
 case MicrophoneStatus::waiting_phone: return "Waiting for phone microphone";
 case MicrophoneStatus::receiving: return "Receiving audio";
 }
 return "";
}

void tick(void *data, float) noexcept
{
 auto &source = *static_cast<Source *>(data);
 auto status = source.status.load();
 const bool receive_microphone = source.receive_microphone.load();
 auto mic_status = receive_microphone ? MicrophoneStatus::waiting_video : MicrophoneStatus::off;
 try {
  auto receiver = source.current_receiver();
  if (!source.enabled.load()) {
   if (receiver) {
    std::atomic_store(&source.receiver, std::shared_ptr<Receiver>{});
    obs_source_output_video(source.obs, nullptr);
   }
   status = Status::stopped;
  } else {
   if (source.start_requested.exchange(false) && (!receiver || receiver->status() == Status::failed)) {
    const char *uuid = obs_source_get_uuid(source.obs);
    std::string id = uuid ? uuid : "";
    id.erase(std::remove(id.begin(), id.end(), '-'), id.end());
    std::transform(id.begin(), id.end(), id.begin(), [](char c) {
     return c >= 'A' && c <= 'F' ? char(c - 'A' + 'a') : c;
    });
    source.name = camsure::effective_camera_label(source_name(source.obs), source.current_role_name());
    receiver = std::make_shared<Receiver>(std::move(id), source.name, int(camsure::obs_camera_tally(source.obs)),
     source.latency_profile.load());
    std::atomic_store(&source.receiver, receiver);
   }
   if (receiver) {
    auto name = camsure::effective_camera_label(source_name(source.obs), source.current_role_name());
    if (name != source.name) {
     source.name = std::move(name);
     receiver->rename(source.name);
    }
    receiver->set_tally(int(camsure::obs_camera_tally(source.obs)));
    receiver->set_microphone_enabled(receive_microphone);
    receiver->set_latency_profile(source.latency_profile.load());
    receiver->present(source.obs);
    receiver->present_audio(source.obs);
    status = receiver->status();
    if (receive_microphone && receiver->microphone_live())
     mic_status = MicrophoneStatus::receiving;
    else if (receive_microphone && status == Status::live)
     mic_status = MicrophoneStatus::waiting_phone;
   }
  }
 } catch (const std::exception &error) {
  blog(LOG_ERROR, "[CamSure] Mac Wi-Fi source failed: %s", error.what());
  status = Status::failed;
 }
 const bool status_changed = source.status.exchange(status) != status;
 const bool microphone_changed = source.microphone_status.exchange(mic_status) != mic_status;
 if (status_changed || microphone_changed) obs_source_update_properties(source.obs);
}

obs_properties_t *properties(void *data)
{
 auto *source = static_cast<Source *>(data);
 auto *props = obs_properties_create();
 const auto status = source ? source->status.load() : Status::starting;
 obs_properties_add_text(props, "status", label(status), OBS_TEXT_INFO);
 obs_properties_add_text(props, "role_name", "Camera role label (optional; blank = auto from source name)", OBS_TEXT_DEFAULT);
 obs_properties_add_bool(props, "audio_enabled", "Receive phone microphone");
 auto *profile = obs_properties_add_list(props, "latency_profile", "Wireless latency profile",
  OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
 obs_property_list_add_string(profile, "Ultra-Low (8 ms video / 30 ms audio)", "ultra-low");
 obs_property_list_add_string(profile, "Balanced (22 ms video / 60 ms audio)", "balanced");
 obs_property_list_add_string(profile, "Stable (45 ms video / 100 ms audio)", "stable");
 const auto mic_status = source ? source->microphone_status.load() : MicrophoneStatus::off;
 obs_properties_add_text(props, "audio_status", microphone_label(mic_status), OBS_TEXT_INFO);
#ifdef CAMSURE_CAMERA_DOCK
 obs_properties_add_text(props, "crew_cues_help",
  "Send and receive camera cues from Tools → CamSure Camera Cues.", OBS_TEXT_INFO);
#endif
 const auto receiver = source ? source->current_receiver() : nullptr;
 const std::string health = receiver ? receiver->health_summary() : "Phone health: stopped";
 obs_properties_add_text(props, "health", health.c_str(), OBS_TEXT_INFO);
 auto *identify = obs_properties_add_button2(props, "identify", "Identify camera",
  [](obs_properties_t *, obs_property_t *, void *context) {
   auto &source = *static_cast<Source *>(context);
   if (const auto receiver = source.current_receiver()) receiver->trigger_identify(source_name(source.obs));
   return false;
  }, source);
 obs_property_set_enabled(identify, receiver && status == Status::live);
 auto *start = obs_properties_add_button2(props, "start", "Start receiver",
  [](obs_properties_t *, obs_property_t *, void *context) {
   auto &source = *static_cast<Source *>(context);
   source.enabled.store(true);
   source.start_requested.store(true);
   return false;
  }, source);
 auto *stop = obs_properties_add_button2(props, "stop", "Stop receiver",
  [](obs_properties_t *, obs_property_t *, void *context) {
   static_cast<Source *>(context)->enabled.store(false);
   return false;
  }, source);
 obs_property_set_enabled(start, source && (status == Status::stopped || status == Status::failed));
 obs_property_set_enabled(stop, source && status != Status::stopped && status != Status::failed);
 return props;
}

#ifdef CAMSURE_CAMERA_DOCK
Source *find_source_locked(obs_source_t *source)
{
 if (!source) return nullptr;
 const auto it = live_sources.find(source);
 return it == live_sources.end() ? nullptr : it->second;
}
#endif
}

#ifdef CAMSURE_CAMERA_DOCK
namespace camsure {
CameraDockStatus camera_dock_status(obs_source_t *source)
{
 CameraDockStatus out;
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 if (!s) return out;
 const auto st = s->status.load();
 out.connection = label(st);
 out.microphone = microphone_label(s->microphone_status.load());
 out.role_name = s->current_role_name();
 out.transport = "Wi-Fi Auto";
 out.latency_profile = latency_profile_id(s->latency_profile.load());
 out.latency_profile_editable = true;
 out.receiver_running = s->enabled.load();
 out.can_toggle_receiver = true;
 out.audio_enabled = s->receive_microphone.load();
 out.video_live = (st == Status::live);
 out.tally = obs_camera_tally(source);
 if (const auto receiver = s->current_receiver()) {
  if (out.video_live) {
   out.video_width = receiver->frame_width();
   out.video_height = receiver->frame_height();
   out.decoder_backend = "VideoToolbox";
  }
  receiver->dock_snapshot(out.telemetry, out.zoom, out.capabilities, out.controls, out.crew);
  out.zoom_value = out.zoom.available() ? double(out.zoom.requested) : 1.0;
 }
 return out;
}

bool camera_dock_zoom(obs_source_t *source, double value, const ZoomState &expected)
{
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 const auto receiver = s ? s->current_receiver() : nullptr;
 return receiver && receiver->send_zoom(value, expected.ssrc, expected.nonce);
}

bool camera_dock_identify(obs_source_t *source)
{
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 const auto receiver = s ? s->current_receiver() : nullptr;
 if (!receiver || s->status.load() != Status::live) return false;
 receiver->trigger_identify(camsure::effective_camera_label(source_name(s->obs), s->current_role_name()));
 return true;
}

bool camera_dock_command(obs_source_t *source, const std::string &cmd, const std::string &value,
 uint32_t expected_ssrc, uint64_t expected_nonce)
{
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 const auto receiver = s ? s->current_receiver() : nullptr;
 return receiver && receiver->send_command(cmd, value, expected_ssrc, expected_nonce);
}

uint32_t camera_dock_cue(obs_source_t *source, CueMode mode, const std::string &text, const ZoomState &expected)
{
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 const auto receiver = s ? s->current_receiver() : nullptr;
 return receiver ? receiver->set_cue(mode, text, expected) : 0;
}

bool camera_dock_set_role_name(obs_source_t *source, const std::string &role_name)
{
 {
  std::lock_guard<std::mutex> lock(sources_mutex);
  if (!find_source_locked(source)) return false;
 }
 const std::string clean = camsure::sanitize_role_name(role_name);
 obs_data_t *settings = obs_source_get_settings(source);
 obs_data_set_string(settings, "role_name", clean.c_str());
 obs_source_update(source, settings);
 obs_data_release(settings);
 return true;
}

bool camera_dock_set_audio_enabled(obs_source_t *source, bool enabled)
{
 {
  std::lock_guard<std::mutex> lock(sources_mutex);
  if (!find_source_locked(source)) return false;
 }
 obs_data_t *settings = obs_source_get_settings(source);
 obs_data_set_bool(settings, "audio_enabled", enabled);
 obs_source_update(source, settings);
 obs_data_release(settings);
 return true;
}

bool camera_dock_set_latency_profile(obs_source_t *source, const std::string &profile)
{
 if (profile != "ultra-low" && profile != "balanced" && profile != "stable") return false;
 {
  std::lock_guard<std::mutex> lock(sources_mutex);
  if (!find_source_locked(source)) return false;
 }
 obs_data_t *settings = obs_source_get_settings(source);
 obs_data_set_string(settings, "latency_profile", profile.c_str());
 obs_source_update(source, settings);
 obs_data_release(settings);
 return true;
}

bool camera_dock_set_receiver_running(obs_source_t *source, bool running)
{
 std::lock_guard<std::mutex> lock(sources_mutex);
 Source *s = find_source_locked(source);
 if (!s) return false;
 if (running) {
  s->enabled.store(true);
  s->start_requested.store(true);
 } else {
  s->enabled.store(false);
 }
 return true;
}
}
#endif

bool obs_module_load(void)
{
 obs_source_info info{};
 info.id = "camsure_camera";
 info.type = OBS_SOURCE_TYPE_INPUT;
 info.output_flags = OBS_SOURCE_ASYNC_VIDEO | OBS_SOURCE_AUDIO;
 info.get_name = [](void *) { return "CamSure Camera"; };
 info.get_defaults = [](obs_data_t *data) {
  obs_data_set_default_bool(data, "audio_enabled", false);
  obs_data_set_default_string(data, "latency_profile", "balanced");
  obs_data_set_default_string(data, "role_name", "");
 };
 info.create = [](obs_data_t *data, obs_source_t *obs) -> void * {
  obs_source_set_async_unbuffered(obs, true);
  auto *source = new (std::nothrow) Source(obs);
  if (source) {
   source->receive_microphone.store(obs_data_get_bool(data, "audio_enabled"));
   source->latency_profile.store(parse_latency_profile(obs_data_get_string(data, "latency_profile")));
   source->set_role_name(camsure::sanitize_role_name(obs_data_get_string(data, "role_name")));
  }
  return source;
 };
 info.update = [](void *data, obs_data_t *settings) {
  auto *source = static_cast<Source *>(data);
  source->receive_microphone.store(obs_data_get_bool(settings, "audio_enabled"));
  source->latency_profile.store(parse_latency_profile(obs_data_get_string(settings, "latency_profile")));
  source->set_role_name(camsure::sanitize_role_name(obs_data_get_string(settings, "role_name")));
 };
 info.destroy = [](void *data) { delete static_cast<Source *>(data); };
 info.get_properties = properties;
 info.video_tick = tick;
 info.icon_type = OBS_ICON_TYPE_CAMERA;
 obs_register_source(&info);
 camsure::register_audio_feed_source([](void *) { return "CamSure Audio Feed"; });
#ifdef CAMSURE_CAMERA_DOCK
 camsure::register_camera_dock();
#endif
 blog(LOG_INFO, "[CamSure] macOS Wi-Fi plugin loaded (1.0.0)");
 return true;
}

void obs_module_unload(void)
{
#ifdef CAMSURE_CAMERA_DOCK
 camsure::unregister_camera_dock();
#endif
}
