// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-session.hpp"
#include "audio-converter.hpp"
#include "audio-feed-bus.hpp"
#include "opus-decoder.hpp"
#include <windows.h>
#include <util/platform.h>
#include <array>
#include <vector>
#include <algorithm>
#include <cstring>
#include <cmath>
#include <stdexcept>

namespace camsure {
namespace {
struct Handle { HANDLE value; ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); } };
int64_t qpc() { LARGE_INTEGER n{}; QueryPerformanceCounter(&n); return n.QuadPart; }
double age_ms(int64_t start) { LARGE_INTEGER f{}; QueryPerformanceFrequency(&f); return double(qpc() - start) * 1000.0 / double(f.QuadPart); }
bool io(HANDLE pipe, OVERLAPPED &ov, std::atomic<bool> &stop, std::atomic<bool> &enabled, DWORD &bytes, int64_t start, double timeout) {
 while (!stop.load() && enabled.load()) {
  const auto result = WaitForSingleObject(ov.hEvent, 20);
  if (result == WAIT_OBJECT_0) return GetOverlappedResult(pipe, &ov, &bytes, FALSE) != FALSE;
  if (result == WAIT_FAILED || age_ms(start) > timeout) break;
 }
 CancelIoEx(pipe, &ov); GetOverlappedResult(pipe, &ov, &bytes, TRUE); return false;
}
bool read(HANDLE pipe, void *data, DWORD size, std::atomic<bool> &stop, std::atomic<bool> &enabled, double timeout) {
 Handle event{CreateEventW(nullptr, TRUE, FALSE, nullptr)}; if (!event.value) return false;
 auto *ptr = static_cast<uint8_t *>(data); const auto start = qpc();
 while (size && !stop.load() && enabled.load()) {
  OVERLAPPED ov{}; ov.hEvent = event.value; ResetEvent(event.value); DWORD n = 0;
  if (!ReadFile(pipe, ptr, size, &n, &ov) && (GetLastError() != ERROR_IO_PENDING || !io(pipe, ov, stop, enabled, n, start, timeout))) return false;
  if (!n) return false;
  ptr += n; size -= n;
 }
 return size == 0 && enabled.load() && !stop.load();
}
template<class T> T field(const uint8_t *header, size_t offset) { T value{}; std::memcpy(&value, header + offset, sizeof(T)); return value; }
struct Block {
 uint64_t session = 0;
 int64_t pts = 0;
 int64_t received = 0;
 uint32_t frame_samples = 480;
 uint8_t channels = 1;
 bool muted = false;
 std::array<std::vector<float>, 2> planes;
};
constexpr uint64_t kReanchorNominalDelayNs = 60000000ULL;
constexpr unsigned kReanchorStreakThreshold = 5;
}
AudioSession::AudioSession(obs_source_t *s, const std::string &name, std::shared_ptr<StreamClock> c, int profile)
 : source(s), pipe_name(name + "-audio"), clock(std::move(c)), latency_profile(profile) {
 const char *uuid = source ? obs_source_get_uuid(source) : nullptr;
 camera_uuid = uuid ? uuid : "";
 worker = std::thread([this] { run(); });
}
AudioSession::~AudioSession() {
 { std::lock_guard<std::mutex> lock(pause_mutex); stop.store(true); }
 wake.notify_all(); if (worker.joinable()) worker.join();
}
void AudioSession::set_enabled(bool value) {
 { std::lock_guard<std::mutex> lock(pause_mutex);
   if (enabled.exchange(value) != value) last_submitted.store(0);
 }
 wake.notify_all();
}
std::string AudioSession::status(bool video_ready) const {
 if (!enabled.load()) return "Microphone reception off";
 if (failed.load()) return "Microphone error — see OBS log";
 const auto last = last_submitted.load();
 if (last && os_gettime_ns() - last < 2'000'000'000ULL) return "Receiving audio";
 return video_ready ? "Waiting for phone microphone" : "Waiting for camera video";
}
void AudioSession::run() noexcept {
 const double max_block_age_ms = latency_profile == 0 ? 150.0 : latency_profile == 2 ? 350.0 : 250.0;
 const int64_t max_gap_us = latency_profile == 2 ? 350000 : 250000;
 const uint64_t max_skew_ns = latency_profile == 0 ? 250000000ULL : latency_profile == 2 ? 400000000ULL : 300000000ULL;
 uint64_t submitted = 0, dropped = 0, concealed = 0, reanchors = 0;
 try {
  OpusAudioDecoder opus_decoder;
  while (!stop.load()) {
   { std::unique_lock<std::mutex> lock(pause_mutex);
     wake.wait(lock, [this] { return stop.load() || enabled.load(); });
   }
   if (stop.load()) break;
   const auto path = std::wstring(L"\\\\.\\pipe\\") + std::wstring(pipe_name.begin(), pipe_name.end());
   Handle pipe{CreateNamedPipeW(path.c_str(), PIPE_ACCESS_INBOUND | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE,
       PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT, 1, 0, 16 * 1024, 0, nullptr)};
   if (pipe.value == INVALID_HANDLE_VALUE) throw std::runtime_error("Audio pipe already in use or unavailable");
   Handle event{CreateEventW(nullptr, TRUE, FALSE, nullptr)}; if (!event.value) throw std::runtime_error("Audio pipe event failed");
   OVERLAPPED ov{}; ov.hEvent = event.value; DWORD n = 0;
   if (!ConnectNamedPipe(pipe.value, &ov)) {
    const auto error = GetLastError();
    if (error != ERROR_PIPE_CONNECTED && (error != ERROR_IO_PENDING || !io(pipe.value, ov, stop, enabled, n, qpc(), 1500))) continue;
   }
   opus_decoder.reset();
   std::optional<Block> pending;
   PlanarAudioConverter converter;
   uint64_t timeline_start = 0, timeline_frames = 0;
   uint64_t last_output = 0;
   unsigned skew_streak = 0;
   auto report_at = os_gettime_ns();
   while (!stop.load() && enabled.load()) {
    uint8_t header[48]{}; Block next{};
    if (!read(pipe.value, header, 48, stop, enabled, 1500)) break;
    const uint32_t magic = field<uint32_t>(header, 0);
    const uint32_t version = field<uint32_t>(header, 4);
    next.session = field<uint64_t>(header, 8);
    next.pts = field<int64_t>(header, 16);
    next.received = field<int64_t>(header, 24);
    next.frame_samples = field<uint32_t>(header, 32);
    const uint32_t flags = field<uint32_t>(header, 36);
    if (magic == 0x50415343) { // CSAP v1 PCM
     if (version != 1 || next.frame_samples != 480 || flags > 1) break;
     next.channels = 1;
     next.muted = flags != 0;
     std::array<int16_t, 480> pcm{};
     if (!read(pipe.value, pcm.data(), 960, stop, enabled, 100)) break;
     next.planes[0].resize(480);
     for (size_t i = 0; i < 480; ++i) next.planes[0][i] = next.muted ? 0.0f : float(pcm[i]) / 32768.0f;
    } else if (magic == 0x4F415343) { // CSAO v1 Opus
     const uint32_t payload_len = field<uint32_t>(header, 40);
     const uint32_t reserved = field<uint32_t>(header, 44);
     if (version != 1 || next.frame_samples != 960 || (flags & ~3u) != 0 || reserved != 0) break;
     next.muted = (flags & 1u) != 0;
     next.channels = (flags & 2u) != 0 ? 2 : 1;
     if (next.muted ? payload_len != 0 : (payload_len == 0 || payload_len > 512)) break;
     std::vector<uint8_t> opus(payload_len);
     if (payload_len > 0 && !read(pipe.value, opus.data(), payload_len, stop, enabled, 100)) break;
     if (next.muted) {
      for (uint8_t ch = 0; ch < next.channels; ++ch) next.planes[ch].assign(960, 0.0f);
     } else if (!opus_decoder.decode(opus.data(), opus.size(), next.channels, next.planes, 960)) {
      ++dropped;
      for (uint8_t ch = 0; ch < next.channels; ++ch) next.planes[ch].assign(960, 0.0f);
      next.muted = true;
      converter.arm_fade_in();
     }
    } else {
     break;
    }

    if (next.pts < 0 || age_ms(next.received) > max_block_age_ms || age_ms(next.received) < 0) {
     ++dropped; pending.reset(); converter.reset(); timeline_start = 0; timeline_frames = 0; skew_streak = 0; continue;
    }
    if (!pending || pending->session != next.session || pending->channels != next.channels ||
        pending->frame_samples != next.frame_samples) {
     if (!pending || pending->session != next.session) last_output = 0;
     pending = std::move(next); converter.reset(); timeline_start = 0; timeline_frames = 0; skew_streak = 0; continue;
    }
    const auto delta = next.pts - pending->pts;
    auto timestamp = clock->map(pending->session, pending->pts);
    const auto now = os_gettime_ns();
    if (delta <= 0 || delta > max_gap_us || !timestamp || *timestamp <= last_output) {
     ++dropped; pending = std::move(next); converter.reset(); timeline_start = 0; timeline_frames = 0; skew_streak = 0; continue;
    }
    const uint64_t skew = now > *timestamp ? now - *timestamp : *timestamp - now;
    if (skew > max_skew_ns) {
     ++skew_streak;
     if (skew_streak >= kReanchorStreakThreshold) {
      uint64_t target = now > kReanchorNominalDelayNs ? now - kReanchorNominalDelayNs : now;
      if (target <= last_output) target = last_output + 1;
      clock->reanchor_drift(pending->session, pending->pts, target);
      timestamp = clock->map(pending->session, pending->pts);
      ++reanchors;
      skew_streak = 0;
      converter.reset();
      converter.arm_fade_in();
      timeline_start = 0;
      timeline_frames = 0;
      if (!timestamp || *timestamp <= last_output) { ++dropped; pending = std::move(next); continue; }
     } else {
      ++dropped; pending = std::move(next); converter.reset(); timeline_start = 0; timeline_frames = 0; continue;
     }
    } else {
     skew_streak = 0;
    }

    const int64_t interp_limit_us = pending->frame_samples == 960 ? 30000 : 15000;
    std::array<std::vector<float>, 2> out;
    if (delta < interp_limit_us) {
     out = converter.convert(pending->planes, next.planes, pending->channels, delta, pending->muted, next.muted);
     if (!timeline_start) { timeline_start = *timestamp; timeline_frames = 0; }
     const auto continuous = timeline_start + (timeline_frames / 48000) * 1000000000ULL + (timeline_frames % 48000) * 1000000000ULL / 48000;
     if ((continuous > *timestamp ? continuous - *timestamp : *timestamp - continuous) > max_skew_ns ||
         (now > continuous && now - continuous > max_skew_ns) ||
         (continuous > now && continuous - now > max_skew_ns) || continuous <= last_output) {
      ++dropped; pending = std::move(next); converter.reset(); timeline_start = 0; timeline_frames = 0; continue;
     }
     timestamp = continuous;
     timeline_frames += out[0].size();
    } else {
     converter.reset(); converter.arm_fade_in(); timeline_start = 0; timeline_frames = 0;
     const auto frames = static_cast<size_t>(delta * 48000 / 1000000);
     out = PlanarAudioConverter::conceal_gap(pending->planes, pending->channels, frames, pending->muted);
     concealed += frames > pending->frame_samples ? frames - pending->frame_samples : 0;
    }

    obs_source_audio audio{};
    audio.data[0] = reinterpret_cast<const uint8_t *>(out[0].data());
    if (pending->channels == 2) {
     audio.data[1] = reinterpret_cast<const uint8_t *>(out[1].data());
     audio.speakers = SPEAKERS_STEREO;
     audio.format = AUDIO_FORMAT_FLOAT_PLANAR;
    } else {
     audio.speakers = SPEAKERS_MONO;
     audio.format = AUDIO_FORMAT_FLOAT;
    }
    audio.frames = static_cast<uint32_t>(out[0].size());
    audio.samples_per_sec = 48000;
    audio.timestamp = *timestamp;
    if (!enabled.load() || stop.load()) break;
    obs_source_output_audio(source, &audio); ++submitted;
    if (!camera_uuid.empty()) {
     AudioFeedPacket feed_packet{};
     feed_packet.planes[0] = out[0].data();
     feed_packet.planes[1] = pending->channels == 2 ? out[1].data() : nullptr;
     feed_packet.frames = audio.frames;
     feed_packet.sample_rate = 48000;
     feed_packet.channels = pending->channels;
     feed_packet.timestamp_ns = *timestamp;
     AudioFeedBus::instance().publish(camera_uuid, feed_packet);
    }
    last_submitted.store(os_gettime_ns());
    last_output = *timestamp;
    pending = std::move(next);
    if (os_gettime_ns() - report_at >= 1000000000ULL) {
     blog(LOG_INFO, "[CamSure] Audio pipe=%s ch=%u blocks=%llu dropped=%llu concealed-samples=%llu age-limit=%.0fms skew-limit=%llums reanchors=%llu",
        pipe_name.c_str(), unsigned(pending->channels), (unsigned long long)submitted, (unsigned long long)dropped,
        (unsigned long long)concealed, max_block_age_ms, (unsigned long long)(max_skew_ns / 1000000ULL), (unsigned long long)reanchors);
     report_at = os_gettime_ns();
    }
   }
   DisconnectNamedPipe(pipe.value);
  }
 } catch (const std::exception &error) { failed.store(true); blog(LOG_ERROR, "[CamSure] Audio stopped pipe=%s: %s", pipe_name.c_str(), error.what()); }
 blog(LOG_INFO, "[CamSure] Audio stopped pipe=%s blocks=%llu dropped=%llu concealed-samples=%llu", pipe_name.c_str(),
    (unsigned long long)submitted, (unsigned long long)dropped, (unsigned long long)concealed);
}
}
