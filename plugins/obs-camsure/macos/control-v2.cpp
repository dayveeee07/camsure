// SPDX-License-Identifier: GPL-2.0-or-later
#include "control-v2.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <iomanip>
#include <limits>
#include <sstream>

namespace camsure::control {
namespace {
uint16_t be16(const uint8_t *p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }
uint32_t be32(const uint8_t *p) { return (uint32_t(be16(p)) << 16) | be16(p + 2); }
void put16(uint8_t *p, uint16_t v) { p[0] = uint8_t(v >> 8); p[1] = uint8_t(v); }
void put32(uint8_t *p, uint32_t v) { put16(p, uint16_t(v >> 16)); put16(p + 2, uint16_t(v)); }

bool valid_key(const std::string &key)
{
 if (key.empty()) return false;
 for (char ch : key) {
  if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_')) return false;
 }
 return true;
}

bool parse_u64(const std::string &s, uint64_t &out)
{
 if (s.empty()) return false;
 char *end = nullptr;
 const unsigned long long v = std::strtoull(s.c_str(), &end, 10);
 if (end == s.c_str() || *end != '\0') return false;
 out = uint64_t(v);
 return true;
}

bool parse_i64(const std::string &s, int64_t &out)
{
 if (s.empty()) return false;
 char *end = nullptr;
 const long long v = std::strtoll(s.c_str(), &end, 10);
 if (end == s.c_str() || *end != '\0') return false;
 out = int64_t(v);
 return true;
}

bool parse_i32(const std::string &s, int &out)
{
 if (s.empty()) return false;
 char *end = nullptr;
 const long v = std::strtol(s.c_str(), &end, 10);
 if (end == s.c_str() || *end != '\0') return false;
 out = int(v);
 return true;
}

bool parse_float(const std::string &s, float &out)
{
 if (s == "nan" || s == "NaN") { out = std::numeric_limits<float>::quiet_NaN(); return true; }
 if (s.empty()) return false;
 char *end = nullptr;
 const float v = std::strtof(s.c_str(), &end);
 if (end == s.c_str() || *end != '\0' || std::isinf(v)) return false;
 out = v;
 return true;
}

std::vector<std::string> split_char(const std::string &s, char delim)
{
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
} // namespace

camsure::PhoneTelemetry PhoneHealth::to_telemetry() const
{
 camsure::PhoneTelemetry t;
 t.v2 = connected;
 t.battery_pct = battery_pct;
 t.charging = charging;
 t.temp_c = temp_c;
 t.thermal = thermal;
 t.fps = fps;
 t.bitrate_kbps = bitrate_kbps;
 t.lens = lens;
 return t;
}

std::string PhoneHealth::format_summary() const
{
 if (!connected) return "Phone health: waiting for CSC2 phone telemetry";
 return to_telemetry().describe();
}

std::string sanitize_value(const std::string &raw, size_t max_bytes)
{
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

std::vector<uint8_t> encode_frame(uint16_t type, uint32_t ssrc, const std::map<std::string, std::string> &fields)
{
 std::string payload;
 for (const auto &[key, value] : fields) {
  if (!valid_key(key)) continue;
  payload += key;
  payload.push_back('=');
  payload += sanitize_value(value, csc2_max_payload);
  payload.push_back('\n');
 }
 if (payload.size() > csc2_max_payload) payload.resize(csc2_max_payload);
 std::vector<uint8_t> out(csc2_header_size + payload.size());
 put32(out.data(), csc2_magic);
 put16(out.data() + 4, csc2_version);
 put16(out.data() + 6, type);
 put32(out.data() + 8, ssrc);
 put32(out.data() + 12, uint32_t(payload.size()));
 if (!payload.empty()) std::memcpy(out.data() + csc2_header_size, payload.data(), payload.size());
 return out;
}

std::optional<size_t> try_parse_frame(const uint8_t *data, size_t size, FrameV2 &out)
{
 if (size < csc2_header_size) return 0;
 if (be32(data) != csc2_magic) return std::nullopt;
 const uint16_t version = be16(data + 4);
 const uint16_t type = be16(data + 6);
 const uint32_t ssrc = be32(data + 8);
 const uint32_t length = be32(data + 12);
 if (version != csc2_version || type < type_hello || type > type_poll || length > csc2_max_payload)
  return std::nullopt;
 const size_t total = csc2_header_size + size_t(length);
 if (size < total) return 0;
 out = FrameV2{type, ssrc, {}};
 const std::string payload(reinterpret_cast<const char *>(data + csc2_header_size), size_t(length));
 size_t start = 0;
 while (start < payload.size()) {
  const size_t nl = payload.find('\n', start);
  const size_t end = nl == std::string::npos ? payload.size() : nl;
  if (end > start) {
   const size_t eq = payload.find('=', start);
   if (eq == std::string::npos || eq == start || eq >= end) return std::nullopt;
   const std::string key = payload.substr(start, eq - start);
   if (!valid_key(key)) return std::nullopt;
   out.fields[key] = payload.substr(eq + 1, end - eq - 1);
  }
  start = nl == std::string::npos ? payload.size() : nl + 1;
 }
 return total;
}

void ControlSession::reset()
{
 established = false;
 stream_ssrc = 0;
 session_nonce = 0;
 current_health = {};
 current_zoom = {};
 current_caps = {};
 current_controls = {};
 current_crew = {};
}

bool ControlSession::on_phone_frame(const FrameV2 &frame)
{
 auto get_str = [&](const char *k) -> const std::string * {
  auto it = frame.fields.find(k);
  return it == frame.fields.end() ? nullptr : &it->second;
 };
 const auto *nonce_str = get_str("nonce");
 if (!nonce_str) return false;
 uint64_t n = 0;
 if (!parse_u64(*nonce_str, n) || n == 0) return false;
 if (!established) {
  if (frame.type != type_hello) return false;
  established = true;
  stream_ssrc = frame.ssrc;
  session_nonce = n;
 } else {
  if ((frame.type != type_status && frame.type != type_ack) ||
      frame.ssrc != stream_ssrc || n != session_nonce)
   return false;
 }

 current_health.connected = true;
 current_crew = read_crew_status(get_str);
 if (const auto *v = get_str("bat")) parse_i32(*v, current_health.battery_pct);
 if (const auto *v = get_str("chg")) current_health.charging = (*v == "1");
 if (const auto *v = get_str("temp")) parse_float(*v, current_health.temp_c);
 if (const auto *v = get_str("therm")) parse_i32(*v, current_health.thermal);
 if (const auto *v = get_str("fps")) parse_float(*v, current_health.fps);
 if (const auto *v = get_str("kbps")) parse_i32(*v, current_health.bitrate_kbps);
 if (const auto *v = get_str("lens")) current_health.lens = sanitize_value(*v, 32);

 current_zoom.ssrc = stream_ssrc;
 current_zoom.nonce = session_nonce;
 if (const auto *v = get_str("zmin")) { float f = 0; if (parse_float(*v, f) && std::isfinite(f)) current_zoom.minimum = f; }
 if (const auto *v = get_str("zmax")) { float f = 0; if (parse_float(*v, f) && std::isfinite(f)) current_zoom.maximum = f; }
 if (const auto *v = get_str("zreq")) { float f = 1; if (parse_float(*v, f) && std::isfinite(f)) current_zoom.requested = f; }
 if (const auto *v = get_str("zsub")) { float f = 1; if (parse_float(*v, f) && std::isfinite(f)) current_zoom.submitted = f; }
 if (const auto *v = get_str("zrep")) { float f = 0; if (parse_float(*v, f)) current_zoom.reported = f; }
 if (const auto *v = get_str("zst")) { int st = 4; if (parse_i32(*v, st) && st >= 0 && st <= 4) current_zoom.status = uint32_t(st); }

 current_caps = {};
 if (const auto *v = get_str("caf")) current_caps.af = (*v == "1");
 if (const auto *v = get_str("cflock")) current_caps.focus_lock = (*v == "1");
 if (const auto *v = get_str("cfmax")) { float f = 0; if (parse_float(*v, f) && std::isfinite(f) && f > 0.0f) current_caps.focus_max = f; }
 if (const auto *v = get_str("cevmin")) parse_i32(*v, current_caps.ev_min);
 if (const auto *v = get_str("cevmax")) parse_i32(*v, current_caps.ev_max);
 if (const auto *v = get_str("cevstep")) { float f = 0; if (parse_float(*v, f) && std::isfinite(f)) current_caps.ev_step = f; }
 if (const auto *v = get_str("caelock")) current_caps.ae_lock = (*v == "1");
 if (const auto *v = get_str("cme")) current_caps.manual_exposure = (*v == "1");
 if (const auto *v = get_str("cisomin")) parse_i32(*v, current_caps.iso_min);
 if (const auto *v = get_str("cisomax")) parse_i32(*v, current_caps.iso_max);
 if (const auto *v = get_str("ctmin")) parse_i64(*v, current_caps.time_min_ns);
 if (const auto *v = get_str("ctmax")) parse_i64(*v, current_caps.time_max_ns);
 if (const auto *v = get_str("cawblock")) current_caps.awb_lock = (*v == "1");
 if (const auto *v = get_str("cwbm")) current_caps.wb_modes = split_char(*v, ',');
 if (const auto *v = get_str("cois")) current_caps.ois = (*v == "1");
 if (const auto *v = get_str("ceis")) current_caps.eis = (*v == "1");
 if (const auto *v = get_str("cab")) current_caps.anti_banding_modes = split_char(*v, ',');
 if (const auto *v = get_str("ctorch")) current_caps.torch = (*v == "1");
 if (const auto *v = get_str("czsm")) current_caps.smooth_zoom = (*v == "1");
 if (const auto *v = get_str("clens")) {
  for (const auto &entry : split_char(*v, ';')) {
   const size_t sep = entry.find('|');
   if (sep != std::string::npos && sep > 0) {
    current_caps.lenses.push_back({entry.substr(0, sep), entry.substr(sep + 1)});
   }
  }
 }

 current_controls = {};
 if (const auto *v = get_str("flk")) current_controls.focus_locked = (*v == "1");
 if (const auto *v = get_str("fdist")) { float f = -1.0f; if (parse_float(*v, f) && std::isfinite(f)) current_controls.focus_dist = f; }
 if (const auto *v = get_str("ev")) parse_i32(*v, current_controls.ev);
 if (const auto *v = get_str("ael")) current_controls.ae_lock = (*v == "1");
 if (const auto *v = get_str("em")) current_controls.manual_exposure = (*v == "1");
 if (const auto *v = get_str("iso")) parse_i32(*v, current_controls.iso);
 if (const auto *v = get_str("sh")) parse_i64(*v, current_controls.shutter_ns);
 if (const auto *v = get_str("wbm")) current_controls.wb_mode = *v;
 if (const auto *v = get_str("wbk")) parse_i32(*v, current_controls.wb_kelvin);
 if (const auto *v = get_str("awbl")) current_controls.awb_lock = (*v == "1");
 if (const auto *v = get_str("ois")) current_controls.ois = *v;
 if (const auto *v = get_str("eis")) current_controls.eis = *v;
 if (const auto *v = get_str("ab")) current_controls.anti_banding = *v;
 if (const auto *v = get_str("torch")) current_controls.torch = (*v == "1");
 if (const auto *v = get_str("dim")) parse_i32(*v, current_controls.screen_saver);
 if (const auto *v = get_str("clkey")) current_controls.current_lens_key = *v;
 return true;
}

std::map<std::string, std::string> ControlSession::tally_fields(
 int tally, uint32_t identify_seq, const std::string &identify_name, std::optional<std::string_view> cue) const
{
 std::map<std::string, std::string> fields;
 fields["nonce"] = std::to_string(session_nonce);
 fields["tally"] = std::to_string(std::clamp(tally, -1, 2));
 fields["idseq"] = std::to_string(identify_seq);
 const auto clean_name = sanitize_value(identify_name, 48);
 if (!clean_name.empty()) fields["idname"] = clean_name;
 if (cue && tally >= 0) {
  fields["crew_ui"] = "1";
  if (!cue->empty()) fields["cue"] = *cue;
 }
 return fields;
}

std::vector<uint8_t> ControlSession::make_poll(int tally, uint32_t identify_seq, const std::string &identify_name,
 std::optional<std::string_view> cue)
{
 auto fields = tally_fields(tally, identify_seq, identify_name, cue);
 fields["req"] = "0";
 return encode_frame(type_poll, stream_ssrc, fields);
}

std::vector<uint8_t> ControlSession::make_command(int tally, uint32_t identify_seq, const std::string &identify_name,
 uint32_t req_id, const std::string &cmd, const std::string &val, std::optional<float> zoom_req,
 std::optional<std::string_view> cue)
{
 auto fields = tally_fields(tally, identify_seq, identify_name, cue);
 fields["req"] = std::to_string(req_id);
 if (zoom_req) {
  std::ostringstream z;
  z << std::fixed << std::setprecision(4) << *zoom_req;
  fields["zreq"] = z.str();
 } else {
  fields["cmd"] = sanitize_value(cmd, 32);
  fields["val"] = sanitize_value(val, 64);
 }
 return encode_frame(type_command, stream_ssrc, fields);
}

void ControlHandshake::reset()
{
 pending_hello.reset();
 pending_since = {};
}

HandshakeAction ControlHandshake::receive(
 ControlSession &session, const FrameV2 &frame, bool stream_owned, Clock::time_point now)
{
 if (session.active()) {
  if (!stream_owned) return HandshakeAction::rejected;
  return session.on_phone_frame(frame) ? HandshakeAction::accepted : HandshakeAction::rejected;
 }
 if (frame.type != type_hello || pending_hello) return HandshakeAction::rejected;
 const auto nonce_it = frame.fields.find("nonce");
 uint64_t nonce = 0;
 if (nonce_it == frame.fields.end() || !parse_u64(nonce_it->second, nonce) || nonce == 0)
  return HandshakeAction::rejected;
 if (stream_owned) {
  return session.on_phone_frame(frame) ? HandshakeAction::accepted : HandshakeAction::rejected;
 }
 pending_hello = frame;
 pending_since = now;
 return HandshakeAction::pending;
}

HandshakeAction ControlHandshake::poll_pending(
 ControlSession &session, bool stream_owned, Clock::time_point now)
{
 if (session.active()) return HandshakeAction::accepted;
 if (!pending_hello) return HandshakeAction::pending;
 if (stream_owned) {
  FrameV2 hello = std::move(*pending_hello);
  pending_hello.reset();
  pending_since = {};
  return session.on_phone_frame(hello) ? HandshakeAction::accepted : HandshakeAction::rejected;
 }
 if (now - pending_since >= hello_wait_limit) {
  pending_hello.reset();
  pending_since = {};
  return HandshakeAction::rejected;
 }
 return HandshakeAction::pending;
}

}
