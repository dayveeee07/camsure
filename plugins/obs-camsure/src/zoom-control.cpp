// SPDX-License-Identifier: GPL-2.0-or-later
#include "zoom-control.hpp"
#include <windows.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <sstream>
#include <iomanip>

namespace camsure {
namespace {
struct Handle { HANDLE value; ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); } };
uint32_t get(const uint8_t *b, size_t offset) {
 return uint32_t(b[offset]) << 24 | uint32_t(b[offset + 1]) << 16 | uint32_t(b[offset + 2]) << 8 | b[offset + 3];
}
void put(uint8_t *b, size_t offset, uint32_t n) {
 for (int i = 3; i >= 0; --i) { b[offset + size_t(i)] = uint8_t(n); n >>= 8; }
}
float real(const uint8_t *b, size_t offset) { const auto n = get(b, offset); float v; std::memcpy(&v, &n, 4); return v; }
void put_real(uint8_t *b, size_t offset, float v) { uint32_t n; std::memcpy(&n, &v, 4); put(b, offset, n); }
bool transfer(HANDLE pipe, uint8_t *data, DWORD size, bool writing, std::atomic<bool> &stop) {
 Handle event{CreateEventW(nullptr, TRUE, FALSE, nullptr)};
 if (!event.value) return false;
 const auto start = GetTickCount64();
 while (size && !stop.load()) {
  OVERLAPPED ov{}; ov.hEvent = event.value; ResetEvent(event.value); DWORD bytes = 0;
  const bool complete = (writing ? WriteFile(pipe, data, size, &bytes, &ov) : ReadFile(pipe, data, size, &bytes, &ov)) != FALSE;
  if (!complete) {
   if (GetLastError() != ERROR_IO_PENDING) return false;
   bool ready = false;
   while (!stop.load() && GetTickCount64() - start < 500) {
    const auto wait = WaitForSingleObject(event.value, 20);
    if (wait == WAIT_OBJECT_0) { ready = GetOverlappedResult(pipe, &ov, &bytes, FALSE) != FALSE; break; }
    if (wait == WAIT_FAILED) break;
   }
   if (!ready) { CancelIoEx(pipe, &ov); GetOverlappedResult(pipe, &ov, &bytes, TRUE); return false; }
  }
  if (!bytes) return false;
  data += bytes; size -= bytes;
 }
 return size == 0;
}
bool decode(const std::array<uint8_t, 64> &b, ZoomState &s) {
 if (get(b.data(), 0) != 0x43535a31 || get(b.data(), 4) != 2 || get(b.data(), 44) > 4 ||
     !std::all_of(b.begin() + 48, b.end(), [](uint8_t v) { return v == 0; })) return false;
 s.ssrc = get(b.data(), 8); s.nonce = uint64_t(get(b.data(), 16)) << 32 | get(b.data(), 20);
 s.minimum = real(b.data(), 24); s.maximum = real(b.data(), 28); s.requested = real(b.data(), 32);
 s.submitted = real(b.data(), 36); s.reported = real(b.data(), 40); s.status = get(b.data(), 44);
 return std::isfinite(s.minimum) && std::isfinite(s.maximum) && std::isfinite(s.requested) &&
     std::isfinite(s.submitted) && !std::isinf(s.reported) && (s.status == 4 || s.status == 1 ||
     (s.minimum > 0 && s.maximum > s.minimum && s.requested >= s.minimum && s.requested <= s.maximum));
}
}
std::string ZoomState::describe() const {
 if (status == 4) return "Zoom unavailable: start the updated phone stream and receiver. TCP uses the selected media port.";
 if (status == 1) return "Zoom unavailable for this camera route";
 std::ostringstream text; text << std::fixed << std::setprecision(2);
 text << "Phone requested " << requested << "x; camera request submitted " << submitted << "x";
 if (std::isfinite(reported)) text << "; camera reported " << reported << "x";
 if (status == 2) text << "; last zoom request rejected";
 if (status == 3) text << "; sending zoom...";
 return text.str();
}
ZoomControl::ZoomControl(std::string pipe) { worker = std::thread([this, pipe = std::move(pipe)] { run(pipe); }); }
ZoomControl::~ZoomControl() { stop.store(true); if (worker.joinable()) worker.join(); }
ZoomState ZoomControl::state() const {
 std::lock_guard<std::mutex> lock(mutex);
 return sampled_at && GetTickCount64() - sampled_at < 1500 ? current : ZoomState{};
}
bool ZoomControl::set_zoom(float value) {
 std::lock_guard<std::mutex> lock(mutex);
 if (!sampled_at || GetTickCount64() - sampled_at >= 1500 || !current.available() ||
     !std::isfinite(value) || value < current.minimum || value > current.maximum) return false;
 std::array<uint8_t, 64> b{};
 put(b.data(), 0, 0x43535a31); put(b.data(), 4, 3); put(b.data(), 8, current.ssrc);
 put(b.data(), 16, uint32_t(current.nonce >> 32)); put(b.data(), 20, uint32_t(current.nonce));
 put_real(b.data(), 32, value); put_real(b.data(), 36, current.submitted);
 pending = b; pending_at = GetTickCount64(); return true;
}
void ZoomControl::run(std::string pipe) noexcept {
 try {
  if (pipe.empty() || pipe.size() > 64 || pipe.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_") != std::string::npos) return;
  const auto name = std::wstring(L"\\\\.\\pipe\\") + std::wstring(pipe.begin(), pipe.end()) + L"-zoom";
  while (!stop.load()) {
   Handle connection{CreateFileW(name.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
       FILE_FLAG_OVERLAPPED | SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION, nullptr)};
   if (connection.value != INVALID_HANDLE_VALUE) {
    while (!stop.load()) {
     std::array<uint8_t, 64> query{};
     put(query.data(), 0, 0x43535a31); put(query.data(), 4, 5);
     { std::lock_guard<std::mutex> lock(mutex);
       if (pending && GetTickCount64() - pending_at < 500) query = *pending;
       pending.reset(); }
     if (!transfer(connection.value, query.data(), 64, true, stop)) break;
     std::array<uint8_t, 64> reply{}; ZoomState value;
     if (!transfer(connection.value, reply.data(), 64, false, stop) || !decode(reply, value)) break;
     { std::lock_guard<std::mutex> lock(mutex); current = value; sampled_at = GetTickCount64(); }
     for (unsigned i = 0; i < 5 && !stop.load(); ++i) Sleep(20);
    }
   }
   { std::lock_guard<std::mutex> lock(mutex); current = {}; sampled_at = 0; pending.reset(); }
   for (unsigned i = 0; i < 10 && !stop.load(); ++i) Sleep(20);
  }
 } catch (...) { std::lock_guard<std::mutex> lock(mutex); current = {}; sampled_at = 0; pending.reset(); }
}
}
