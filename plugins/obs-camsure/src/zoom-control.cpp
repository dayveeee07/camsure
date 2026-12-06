// SPDX-License-Identifier: GPL-2.0-or-later
#include "zoom-control.hpp"
#include <windows.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <iomanip>
#include <limits>
#include <map>
#include <sstream>
#include <vector>

namespace camsure {
namespace {
constexpr uint32_t csz1_magic = 0x43535a31;
constexpr uint32_t csc2_magic = 0x43534332;
constexpr uint16_t csc2_version = 1;
constexpr size_t csc2_header_size = 16;
constexpr size_t csc2_max_payload = 1024;

struct Handle { HANDLE value; ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); } };
uint32_t get(const uint8_t *b, size_t offset) {
 return uint32_t(b[offset]) << 24 | uint32_t(b[offset + 1]) << 16 | uint32_t(b[offset + 2]) << 8 | b[offset + 3];
}
uint16_t get16(const uint8_t *b, size_t offset) {
 return uint16_t((uint16_t(b[offset]) << 8) | b[offset + 1]);
}
void put(uint8_t *b, size_t offset, uint32_t n) {
 for (int i = 3; i >= 0; --i) { b[offset + size_t(i)] = uint8_t(n); n >>= 8; }
}
void put16(uint8_t *b, size_t offset, uint16_t n) {
 b[offset] = uint8_t(n >> 8);
 b[offset + 1] = uint8_t(n);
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

std::string sanitize_v2_value(const std::string &raw, size_t max_bytes) {
 std::string out;
 out.reserve(std::min(raw.size(), max_bytes));
 for (unsigned char ch : raw) {
  if (ch == '\r' || ch == '\n' || ch == '=' || ch < 0x20 || ch == 0x7f) continue;
  out.push_back(char(ch));
 }
 while (!out.empty() && out.front() == ' ') out.erase(out.begin());
 while (!out.empty() && out.back() == ' ') out.pop_back();
 if (out.size() > max_bytes) {
  size_t end = max_bytes;
  while (end && (static_cast<unsigned char>(out[end]) & 0xc0) == 0x80) --end;
  out.resize(end);
 }
 return out;
}

std::vector<std::string> split_char(const std::string &s, char delim) {
 std::vector<std::string> parts;
 size_t start = 0;
 while (start < s.size()) {
  const size_t pos = s.find(delim, start);
  const size_t end = pos == std::string::npos ? s.size() : pos;
  if (end > start) parts.push_back(s.substr(start, end - start));
  if (pos == std::string::npos) break;
  start = pos + 1;
 }
 return parts;
}

bool decode(const std::array<uint8_t, 64> &b, ZoomState &s) {
 if (get(b.data(), 0) != csz1_magic || get(b.data(), 4) != 2 || get(b.data(), 44) > 4 ||
     !std::all_of(b.begin() + 48, b.end(), [](uint8_t v) { return v == 0; })) return false;
 s.ssrc = get(b.data(), 8); s.nonce = uint64_t(get(b.data(), 16)) << 32 | get(b.data(), 20);
 s.minimum = real(b.data(), 24); s.maximum = real(b.data(), 28); s.requested = real(b.data(), 32);
 s.submitted = real(b.data(), 36); s.reported = real(b.data(), 40); s.status = get(b.data(), 44);
 return std::isfinite(s.minimum) && std::isfinite(s.maximum) && std::isfinite(s.requested) &&
     std::isfinite(s.submitted) && !std::isinf(s.reported) && (s.status == 4 || s.status == 1 ||
     (s.minimum > 0 && s.maximum > s.minimum && s.requested >= s.minimum && s.requested <= s.maximum));
}

bool parse_float(const std::string &text, float &out) {
 if (text == "nan" || text == "NaN") { out = std::numeric_limits<float>::quiet_NaN(); return true; }
 char *end = nullptr;
 const float v = std::strtof(text.c_str(), &end);
 if (end == text.c_str() || *end != '\0' || std::isinf(v)) return false;
 out = v;
 return true;
}

bool parse_u64(const std::string &text, uint64_t &out) {
 if (text.empty()) return false;
 char *end = nullptr;
 const unsigned long long v = std::strtoull(text.c_str(), &end, 10);
 if (end == text.c_str() || *end != '\0') return false;
 out = uint64_t(v);
 return true;
}

bool parse_i64(const std::string &text, int64_t &out) {
 if (text.empty()) return false;
 char *end = nullptr;
 const long long v = std::strtoll(text.c_str(), &end, 10);
 if (end == text.c_str() || *end != '\0') return false;
 out = int64_t(v);
 return true;
}

bool parse_i32(const std::string &text, int &out) {
 if (text.empty()) return false;
 char *end = nullptr;
 const long v = std::strtol(text.c_str(), &end, 10);
 if (end == text.c_str() || *end != '\0') return false;
 out = int(v);
 return true;
}

bool decode_v2_payload(const std::string &payload, uint32_t ssrc, ZoomState &z, PhoneTelemetry &t,
                       RemoteCapabilities &caps, RemoteControlState &ctrl, CrewStatus &crew_status) {
 std::map<std::string, std::string> fields;
 size_t start = 0;
 while (start < payload.size()) {
  const size_t nl = payload.find('\n', start);
  const size_t end = nl == std::string::npos ? payload.size() : nl;
  if (end > start) {
   const size_t eq = payload.find('=', start);
   if (eq == std::string::npos || eq == start || eq >= end) return false;
   fields[payload.substr(start, eq - start)] = payload.substr(eq + 1, end - eq - 1);
  }
  start = nl == std::string::npos ? payload.size() : nl + 1;
 }
 auto get_str = [&](const char *k) -> const std::string * {
  auto it = fields.find(k);
  return it == fields.end() ? nullptr : &it->second;
 };
 crew_status = read_crew_status(get_str);
 z = ZoomState{};
 z.ssrc = ssrc;
 if (const auto *n = get_str("nonce")) { if (!parse_u64(*n, z.nonce)) return false; }
 if (const auto *v = get_str("zmin")) { if (!parse_float(*v, z.minimum) || !std::isfinite(z.minimum)) return false; }
 if (const auto *v = get_str("zmax")) { if (!parse_float(*v, z.maximum) || !std::isfinite(z.maximum)) return false; }
 if (const auto *v = get_str("zreq")) { if (!parse_float(*v, z.requested) || !std::isfinite(z.requested)) return false; }
 if (const auto *v = get_str("zsub")) { if (!parse_float(*v, z.submitted) || !std::isfinite(z.submitted)) return false; }
 if (const auto *v = get_str("zrep")) { if (!parse_float(*v, z.reported)) return false; }
 else z.reported = std::numeric_limits<float>::quiet_NaN();
 if (const auto *v = get_str("zst")) {
  int st = 4;
  if (!parse_i32(*v, st) || st < 0 || st > 4) return false;
  z.status = uint32_t(st);
 }
 if (!(z.status == 4 || z.status == 1 ||
       (z.minimum > 0 && z.maximum > z.minimum && z.requested >= z.minimum && z.requested <= z.maximum))) {
  return false;
 }
 t = PhoneTelemetry{};
 if (const auto *v = get_str("v2")) t.v2 = (*v == "1");
 if (const auto *v = get_str("bat")) { int b = -1; if (parse_i32(*v, b)) t.battery_pct = b; }
 if (const auto *v = get_str("chg")) t.charging = (*v == "1");
 if (const auto *v = get_str("temp")) { float c = -1.0f; if (parse_float(*v, c) && std::isfinite(c)) t.temp_c = c; }
 if (const auto *v = get_str("therm")) { int th = -1; if (parse_i32(*v, th)) t.thermal = th; }
 if (const auto *v = get_str("fps")) { float f = 0.0f; if (parse_float(*v, f) && std::isfinite(f)) t.fps = f; }
 if (const auto *v = get_str("kbps")) { int k = 0; if (parse_i32(*v, k)) t.bitrate_kbps = k; }
 if (const auto *v = get_str("lens")) t.lens = *v;
 if (const auto *v = get_str("gaps")) { uint64_t g = 0; if (parse_u64(*v, g)) t.packet_gaps = g; }
 if (const auto *v = get_str("kfreq")) { uint64_t k = 0; if (parse_u64(*v, k)) t.kf_requests = k; }

 caps = RemoteCapabilities{};
 if (const auto *v = get_str("caf")) caps.af = (*v == "1");
 if (const auto *v = get_str("cflock")) caps.focus_lock = (*v == "1");
 if (const auto *v = get_str("cfmax")) { float f = 0.0f; if (parse_float(*v, f) && std::isfinite(f) && f > 0.0f) caps.focus_max = f; }
 if (const auto *v = get_str("cevmin")) parse_i32(*v, caps.ev_min);
 if (const auto *v = get_str("cevmax")) parse_i32(*v, caps.ev_max);
 if (const auto *v = get_str("cevstep")) { float f = 0.0f; if (parse_float(*v, f) && std::isfinite(f)) caps.ev_step = f; }
 if (const auto *v = get_str("caelock")) caps.ae_lock = (*v == "1");
 if (const auto *v = get_str("cme")) caps.manual_exposure = (*v == "1");
 if (const auto *v = get_str("cisomin")) parse_i32(*v, caps.iso_min);
 if (const auto *v = get_str("cisomax")) parse_i32(*v, caps.iso_max);
 if (const auto *v = get_str("ctmin")) parse_i64(*v, caps.time_min_ns);
 if (const auto *v = get_str("ctmax")) parse_i64(*v, caps.time_max_ns);
 if (const auto *v = get_str("cawblock")) caps.awb_lock = (*v == "1");
 if (const auto *v = get_str("cwbm")) caps.wb_modes = split_char(*v, ',');
 if (const auto *v = get_str("cois")) caps.ois = (*v == "1");
 if (const auto *v = get_str("ceis")) caps.eis = (*v == "1");
 if (const auto *v = get_str("cab")) caps.anti_banding_modes = split_char(*v, ',');
 if (const auto *v = get_str("ctorch")) caps.torch = (*v == "1");
 if (const auto *v = get_str("czsm")) caps.smooth_zoom = (*v == "1");
 if (const auto *v = get_str("clens")) {
  for (const auto &entry : split_char(*v, ';')) {
   const size_t sep = entry.find('|');
   if (sep != std::string::npos && sep > 0) {
    caps.lenses.push_back({entry.substr(0, sep), entry.substr(sep + 1)});
   }
  }
 }

 ctrl = RemoteControlState{};
 if (const auto *v = get_str("flk")) ctrl.focus_locked = (*v == "1");
 if (const auto *v = get_str("fdist")) { float f = -1.0f; if (parse_float(*v, f) && std::isfinite(f)) ctrl.focus_dist = f; }
 if (const auto *v = get_str("ev")) parse_i32(*v, ctrl.ev);
 if (const auto *v = get_str("ael")) ctrl.ae_lock = (*v == "1");
 if (const auto *v = get_str("em")) ctrl.manual_exposure = (*v == "1");
 if (const auto *v = get_str("iso")) parse_i32(*v, ctrl.iso);
 if (const auto *v = get_str("sh")) parse_i64(*v, ctrl.shutter_ns);
 if (const auto *v = get_str("wbm")) ctrl.wb_mode = *v;
 if (const auto *v = get_str("wbk")) parse_i32(*v, ctrl.wb_kelvin);
 if (const auto *v = get_str("awbl")) ctrl.awb_lock = (*v == "1");
 if (const auto *v = get_str("ois")) ctrl.ois = *v;
 if (const auto *v = get_str("eis")) ctrl.eis = *v;
 if (const auto *v = get_str("ab")) ctrl.anti_banding = *v;
 if (const auto *v = get_str("torch")) ctrl.torch = (*v == "1");
 if (const auto *v = get_str("dim")) parse_i32(*v, ctrl.screen_saver);
 if (const auto *v = get_str("clkey")) ctrl.current_lens_key = *v;

 return true;
}

std::vector<uint8_t> encode_v2_frame(uint16_t type, uint32_t ssrc, const std::string &payload) {
 std::vector<uint8_t> frame(csc2_header_size + payload.size());
 put(frame.data(), 0, csc2_magic);
 put16(frame.data(), 4, csc2_version);
 put16(frame.data(), 6, type);
 put(frame.data(), 8, ssrc);
 put(frame.data(), 12, uint32_t(payload.size()));
 if (!payload.empty()) std::memcpy(frame.data() + csc2_header_size, payload.data(), payload.size());
 return frame;
}
} // namespace

ZoomControl::ZoomControl(std::string pipe) { worker = std::thread([this, pipe = std::move(pipe)] { run(pipe); }); }
ZoomControl::~ZoomControl() { stop.store(true); if (worker.joinable()) worker.join(); }

ZoomState ZoomControl::state() const {
 std::lock_guard<std::mutex> lock(mutex);
 return sampled_at && GetTickCount64() - sampled_at < 1500 ? current : ZoomState{};
}

PhoneTelemetry ZoomControl::telemetry() const {
 std::lock_guard<std::mutex> lock(mutex);
 return sampled_at && GetTickCount64() - sampled_at < 1500 ? current_telemetry : PhoneTelemetry{};
}

RemoteCapabilities ZoomControl::capabilities() const {
 std::lock_guard<std::mutex> lock(mutex);
 return sampled_at && GetTickCount64() - sampled_at < 1500 ? current_caps : RemoteCapabilities{};
}

RemoteControlState ZoomControl::controls() const {
 std::lock_guard<std::mutex> lock(mutex);
 return sampled_at && GetTickCount64() - sampled_at < 1500 ? current_controls : RemoteControlState{};
}

CrewStatus ZoomControl::crew_status(const ZoomState &expected) const {
 std::lock_guard<std::mutex> lock(mutex);
 if (!sampled_at || GetTickCount64() - sampled_at >= 1500 ||
     current.nonce != expected.nonce || current.ssrc != expected.ssrc) return {};
 auto status = current_crew;
 status.outgoing = crew.outgoing(current.nonce);
 return status;
}

uint32_t ZoomControl::set_cue(CueMode mode, const std::string &text, const ZoomState &expected) {
 std::lock_guard<std::mutex> lock(mutex);
 if (!sampled_at || GetTickCount64() - sampled_at >= 1500 || !current_crew.supported ||
     !expected.nonce || current.nonce != expected.nonce || current.ssrc != expected.ssrc) return 0;
 return crew.set(mode, sanitize_v2_value(text, 64), current.nonce);
}

void ZoomControl::set_tally(TallyState tally) {
 std::lock_guard<std::mutex> lock(mutex);
 target_tally = tally;
}

void ZoomControl::trigger_identify(std::string slot_name) {
 std::lock_guard<std::mutex> lock(mutex);
 if (identify_seq < std::numeric_limits<uint32_t>::max()) ++identify_seq;
 identify_name = sanitize_v2_value(slot_name, 48);
}

bool ZoomControl::set_zoom(float value, const ZoomState *expected) {
 std::lock_guard<std::mutex> lock(mutex);
 if (!sampled_at || GetTickCount64() - sampled_at >= 1500 || !current.available() ||
     (expected && (current.nonce != expected->nonce || current.ssrc != expected->ssrc)) ||
     !std::isfinite(value) || value < current.minimum || value > current.maximum) return false;
 std::array<uint8_t, 64> b{};
 put(b.data(), 0, csz1_magic); put(b.data(), 4, 3); put(b.data(), 8, current.ssrc);
 put(b.data(), 16, uint32_t(current.nonce >> 32)); put(b.data(), 20, uint32_t(current.nonce));
 put_real(b.data(), 32, value); put_real(b.data(), 36, current.submitted);
 pending = b; pending_at = GetTickCount64();
 pending_zoom_value = value;
 pending_zoom_ssrc = current.ssrc;
 pending_zoom_nonce = current.nonce;
 return true;
}

bool ZoomControl::send_command(std::string cmd, std::string value, uint32_t expected_ssrc, uint64_t expected_nonce) {
 std::lock_guard<std::mutex> lock(mutex);
 if (!sampled_at || GetTickCount64() - sampled_at >= 1500 || !current_telemetry.v2 ||
     expected_nonce == 0 || current.ssrc != expected_ssrc || current.nonce != expected_nonce) return false;
 const auto clean_cmd = sanitize_v2_value(cmd, 32);
 if (clean_cmd.empty()) return false;
 const auto clean_val = sanitize_v2_value(value, 64);
 const uint64_t now = GetTickCount64();
 for (auto &item : pending_cmds) {
  if (item.cmd == clean_cmd && item.ssrc == expected_ssrc && item.nonce == expected_nonce) {
   item.val = clean_val;
   item.queued_at = now;
   return true;
  }
 }
 if (pending_cmds.size() >= 16) pending_cmds.erase(pending_cmds.begin());
 pending_cmds.push_back(PendingCmd{clean_cmd, clean_val, expected_ssrc, expected_nonce, now});
 return true;
}

void ZoomControl::run(std::string pipe) noexcept {
 try {
  if (pipe.empty() || pipe.size() > 64 || pipe.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_") != std::string::npos) return;
  const auto name = std::wstring(L"\\\\.\\pipe\\") + std::wstring(pipe.begin(), pipe.end()) + L"-zoom";
  bool prefer_v2 = true;
  while (!stop.load()) {
   Handle connection{CreateFileW(name.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
       FILE_FLAG_OVERLAPPED | SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION, nullptr)};
   if (connection.value != INVALID_HANDLE_VALUE) {
    bool use_v2 = prefer_v2;
    bool established_v2 = false;
    TallyState sent_tally = TallyState::Idle;
    uint32_t sent_identify = 0;
    while (!stop.load()) {
     if (use_v2) {
      TallyState tally_now;
      uint32_t id_seq_now;
      std::string id_name_now;
      std::optional<float> zoom_val;
      uint32_t zoom_ssrc = 0;
      uint64_t zoom_nonce = 0;
      std::optional<PendingCmd> cmd_now;
#ifdef CAMSURE_CAMERA_DOCK
      uint64_t cue_nonce;
      std::string cue_wire;
#endif
      {
       std::lock_guard<std::mutex> lock(mutex);
       tally_now = target_tally;
       id_seq_now = identify_seq;
       id_name_now = identify_name;
#ifdef CAMSURE_CAMERA_DOCK
       cue_nonce = current.nonce;
       cue_wire = crew.for_phone(cue_nonce);
#endif
       const uint64_t now_tick = GetTickCount64();
       const bool fresh = (now_tick - pending_at < 500);
       pending_cmds.erase(std::remove_if(pending_cmds.begin(), pending_cmds.end(), [&](const PendingCmd &item) {
        return now_tick - item.queued_at >= 1500;
       }), pending_cmds.end());
       if (pending_zoom_value && fresh) {
        zoom_val = pending_zoom_value;
        zoom_ssrc = pending_zoom_ssrc;
        zoom_nonce = pending_zoom_nonce;
        pending.reset();
        pending_zoom_value.reset();
       } else if (!pending_cmds.empty()) {
        cmd_now = pending_cmds.front();
        pending_cmds.erase(pending_cmds.begin());
       } else {
        pending.reset();
        pending_zoom_value.reset();
       }
      }
      std::ostringstream body;
      body << "tally=" << int(tally_now) << "\nidseq=" << id_seq_now << "\n";
#ifdef CAMSURE_CAMERA_DOCK
      body << "crew_ui=1\n";
      if (!cue_wire.empty()) body << "cue_nonce=" << cue_nonce << "\ncue=" << cue_wire << "\n";
#endif
      if (!id_name_now.empty()) body << "idname=" << id_name_now << "\n";
      uint16_t frame_type = 5;
      uint32_t frame_ssrc = 0;
      if (zoom_val) {
       frame_type = 3;
       frame_ssrc = zoom_ssrc;
       body << "nonce=" << zoom_nonce << "\n";
       body << "zreq=" << std::fixed << std::setprecision(4) << *zoom_val << "\n";
      } else if (cmd_now) {
       frame_type = 3;
       frame_ssrc = cmd_now->ssrc;
       body << "nonce=" << cmd_now->nonce << "\n";
       body << "cmd=" << cmd_now->cmd << "\n";
       body << "val=" << cmd_now->val << "\n";
      }
      auto frame = encode_v2_frame(frame_type, frame_ssrc, body.str());
      if (!transfer(connection.value, frame.data(), DWORD(frame.size()), true, stop)) {
       if (!established_v2) prefer_v2 = false;
       break;
      }
      std::array<uint8_t, 4> magic_buf{};
      if (!transfer(connection.value, magic_buf.data(), 4, false, stop)) {
       if (!established_v2) prefer_v2 = false;
       break;
      }
      const uint32_t magic = get(magic_buf.data(), 0);
      if (magic == csz1_magic) {
       std::array<uint8_t, 64> reply{};
       std::memcpy(reply.data(), magic_buf.data(), 4);
       if (!transfer(connection.value, reply.data() + 4, 60, false, stop)) break;
       ZoomState value;
       if (!decode(reply, value)) break;
       {
        std::lock_guard<std::mutex> lock(mutex);
        current = value; current_telemetry = {}; current_caps = {}; current_controls = {}; current_crew = {}; sampled_at = GetTickCount64();
       }
       use_v2 = false;
       prefer_v2 = false;
      } else if (magic == csc2_magic) {
       std::array<uint8_t, csc2_header_size - 4> rest{};
       if (!transfer(connection.value, rest.data(), DWORD(rest.size()), false, stop)) break;
       const uint16_t version = get16(rest.data(), 0);
       const uint16_t type = get16(rest.data(), 2);
       const uint32_t ssrc = get(rest.data(), 4);
       const uint32_t payload_len = get(rest.data(), 8);
       if (version != csc2_version || type != 2 || payload_len > csc2_max_payload) break;
       std::string payload(payload_len, '\0');
       if (payload_len && !transfer(connection.value, reinterpret_cast<uint8_t *>(payload.data()), payload_len, false, stop)) break;
       ZoomState value; PhoneTelemetry tel; RemoteCapabilities caps; RemoteControlState ctrl;
       CrewStatus crew_status;
       if (!decode_v2_payload(payload, ssrc, value, tel, caps, ctrl, crew_status)) break;
       established_v2 = true;
       sent_tally = tally_now;
       sent_identify = id_seq_now;
       {
        std::lock_guard<std::mutex> lock(mutex);
        current = value;
        current_telemetry = std::move(tel);
        current_caps = std::move(caps);
        current_controls = std::move(ctrl);
        current_crew = std::move(crew_status);
        sampled_at = GetTickCount64();
       }
      } else {
       break;
      }
     } else {
      std::array<uint8_t, 64> query{};
      put(query.data(), 0, csz1_magic); put(query.data(), 4, 5);
      { std::lock_guard<std::mutex> lock(mutex);
        if (pending && GetTickCount64() - pending_at < 500) query = *pending;
        pending.reset(); pending_zoom_value.reset(); pending_cmds.clear(); }
      if (!transfer(connection.value, query.data(), 64, true, stop)) break;
      std::array<uint8_t, 64> reply{}; ZoomState value;
      if (!transfer(connection.value, reply.data(), 64, false, stop) || !decode(reply, value)) break;
      { std::lock_guard<std::mutex> lock(mutex); current = value; current_telemetry = {}; current_caps = {}; current_controls = {}; current_crew = {}; sampled_at = GetTickCount64(); }
     }
     bool wait_more = true;
     {
      std::lock_guard<std::mutex> lock(mutex);
      wait_more = !(pending || pending_zoom_value || !pending_cmds.empty() ||
       target_tally != sent_tally || identify_seq != sent_identify);
     }
     for (unsigned i = 0; wait_more && i < 5 && !stop.load(); ++i) {
      Sleep(20);
      std::lock_guard<std::mutex> lock(mutex);
      if (pending || pending_zoom_value || !pending_cmds.empty() ||
          target_tally != sent_tally || identify_seq != sent_identify)
       break;
     }
    }
   }
   { std::lock_guard<std::mutex> lock(mutex); current = {}; current_telemetry = {}; current_caps = {}; current_controls = {}; current_crew = {}; crew.clear(); sampled_at = 0; pending.reset(); pending_zoom_value.reset(); pending_cmds.clear(); }
   for (unsigned i = 0; i < 10 && !stop.load(); ++i) Sleep(20);
  }
 } catch (...) { std::lock_guard<std::mutex> lock(mutex); current = {}; current_telemetry = {}; current_caps = {}; current_controls = {}; current_crew = {}; crew.clear(); sampled_at = 0; pending.reset(); pending_zoom_value.reset(); pending_cmds.clear(); }
}
}
