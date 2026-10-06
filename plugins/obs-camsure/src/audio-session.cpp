// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-session.hpp"
#include "audio-converter.hpp"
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
bool io(HANDLE pipe, OVERLAPPED &ov, std::atomic<bool> &stop, DWORD &bytes, int64_t start, double timeout) {
 while (!stop.load()) {
  const auto result = WaitForSingleObject(ov.hEvent, 20);
  if (result == WAIT_OBJECT_0) return GetOverlappedResult(pipe, &ov, &bytes, FALSE) != FALSE;
  if (result == WAIT_FAILED || age_ms(start) > timeout) break;
 }
 CancelIoEx(pipe, &ov); GetOverlappedResult(pipe, &ov, &bytes, TRUE); return false;
}
bool read(HANDLE pipe, void *data, DWORD size, std::atomic<bool> &stop, double timeout) {
 Handle event{CreateEventW(nullptr, TRUE, FALSE, nullptr)}; if (!event.value) return false;
 auto *ptr = static_cast<uint8_t *>(data); const auto start = qpc();
 while (size && !stop.load()) {
  OVERLAPPED ov{}; ov.hEvent = event.value; ResetEvent(event.value); DWORD n = 0;
  if (!ReadFile(pipe, ptr, size, &n, &ov) && (GetLastError() != ERROR_IO_PENDING || !io(pipe, ov, stop, n, start, timeout))) return false;
  if (!n) return false;
  ptr += n; size -= n;
 }
 return size == 0;
}
template<class T> T field(const uint8_t *header, size_t offset) { T value{}; std::memcpy(&value, header + offset, sizeof(T)); return value; }
struct Block { uint64_t session; int64_t pts, received; uint32_t flags; std::array<int16_t, 480> samples; };
}
AudioSession::AudioSession(obs_source_t *s, const std::string &name, std::shared_ptr<StreamClock> c)
 : source(s), pipe_name(name + "-audio"), clock(std::move(c)) {
 worker = std::thread([this] { run(); });
}
AudioSession::~AudioSession() { stop.store(true); if (worker.joinable()) worker.join(); }
std::string AudioSession::status() const {
 if (failed.load()) return "Audio failed — see OBS log; video remains independent";
 const auto last = last_submitted.load();
 return last && os_gettime_ns() - last < 2000000000ULL ? "Receiving microphone" : "Waiting for microphone and qualified video clock";
}
void AudioSession::run() noexcept {
 uint64_t submitted = 0, dropped = 0, concealed = 0;
 try {
  while (!stop.load()) {
   const auto path = std::wstring(L"\\\\.\\pipe\\") + std::wstring(pipe_name.begin(), pipe_name.end());
   Handle pipe{CreateNamedPipeW(path.c_str(), PIPE_ACCESS_INBOUND | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE,
       PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT, 1, 0, 16 * 1024, 0, nullptr)};
   if (pipe.value == INVALID_HANDLE_VALUE) throw std::runtime_error("Audio pipe already in use or unavailable");
   Handle event{CreateEventW(nullptr, TRUE, FALSE, nullptr)}; if (!event.value) throw std::runtime_error("Audio pipe event failed");
   OVERLAPPED ov{}; ov.hEvent = event.value; DWORD n = 0;
   if (!ConnectNamedPipe(pipe.value, &ov)) {
    const auto error = GetLastError();
    if (error != ERROR_PIPE_CONNECTED && (error != ERROR_IO_PENDING || !io(pipe.value, ov, stop, n, qpc(), 1500))) continue;
   }
   std::optional<Block> pending;
   AudioConverter converter;
   uint64_t timeline_start = 0, timeline_frames = 0;
   uint64_t last_output = 0;
   auto report_at = os_gettime_ns();
   while (!stop.load()) {
    uint8_t header[48]{}; Block next{};
    if (!read(pipe.value, header, 48, stop, 1500)) break;
    if (field<uint32_t>(header, 0) != 0x50415343 || field<uint32_t>(header, 4) != 1 ||
        field<uint32_t>(header, 32) != 480 || field<uint32_t>(header, 36) > 1) break;
    next.session = field<uint64_t>(header, 8); next.pts = field<int64_t>(header, 16);
    next.received = field<int64_t>(header, 24); next.flags = field<uint32_t>(header, 36);
    if (!read(pipe.value, next.samples.data(), 960, stop, 100)) break;
    if (next.pts < 0 || age_ms(next.received) > 100 || age_ms(next.received) < 0) { ++dropped; pending.reset(); converter.reset(); timeline_start = 0; timeline_frames = 0; continue; }
    if (!pending || pending->session != next.session) { pending = next; converter.reset(); timeline_start = 0; timeline_frames = 0; last_output = 0; continue; }
    const auto delta = next.pts - pending->pts;
    auto timestamp = clock->map(pending->session, pending->pts);
    const auto now = os_gettime_ns();
    if (delta <= 0 || delta > 100000 || !timestamp || *timestamp <= last_output ||
        (now > *timestamp && now - *timestamp > 100000000ULL) || (*timestamp > now && *timestamp - now > 100000000ULL)) {
     ++dropped; pending = next; converter.reset(); timeline_start = 0; timeline_frames = 0; continue;
    }
    std::vector<float> pcm;
    if (delta < 15000) {
     pcm = converter.convert(pending->samples, next.samples, delta, pending->flags != 0, next.flags != 0);
     if (!timeline_start) { timeline_start = *timestamp; timeline_frames = 0; }
     const auto continuous = timeline_start + timeline_frames * 1000000000ULL / 48000;
     if ((continuous > *timestamp ? continuous - *timestamp : *timestamp - continuous) > 100000000ULL ||
         (now > continuous && now - continuous > 100000000ULL) ||
         (continuous > now && continuous - now > 100000000ULL) || continuous <= last_output) {
      ++dropped; pending = next; converter.reset(); timeline_start = 0; timeline_frames = 0; continue;
     }
     timestamp = continuous;
     timeline_frames += pcm.size();
    } else {
     converter.reset(); timeline_start = 0; timeline_frames = 0;
     const auto frames = static_cast<uint32_t>(delta * 48000 / 1000000);
     pcm.assign(frames, 0.0f);
     for (size_t i = 0; i < std::min(size_t(frames), size_t(480)); ++i)
      pcm[i] = pending->flags ? 0.0f : float(pending->samples[i]) / 32768.0f;
     concealed += frames > 480 ? frames - 480 : 0;
    }
    obs_source_audio audio{}; audio.data[0] = reinterpret_cast<const uint8_t *>(pcm.data());
    audio.frames = static_cast<uint32_t>(pcm.size()); audio.speakers = SPEAKERS_MONO; audio.format = AUDIO_FORMAT_FLOAT;
    audio.samples_per_sec = 48000; audio.timestamp = *timestamp;
    obs_source_output_audio(source, &audio); ++submitted;
    last_submitted.store(os_gettime_ns());
    last_output = *timestamp;
    pending = next;
    if (os_gettime_ns() - report_at >= 1000000000ULL) {
     blog(LOG_INFO, "[CamSure] Audio pipe=%s blocks=%llu dropped=%llu concealed-samples=%llu jitter=30ms age-limit=100ms",
        pipe_name.c_str(), (unsigned long long)submitted, (unsigned long long)dropped, (unsigned long long)concealed);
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
