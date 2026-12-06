// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <sstream>
#include <string>
#include <vector>

namespace camsure {

enum class TallyState : int { Unknown = -1, Idle = 0, Preview = 1, Program = 2 };

struct PhoneTelemetry {
 bool v2 = false;
 int battery_pct = -1;
 bool charging = false;
 float temp_c = -1.0f;
 int thermal = -1;
 float fps = 0.0f;
 int bitrate_kbps = 0;
 std::string lens;
 uint64_t packet_gaps = 0;
 uint64_t kf_requests = 0;

 std::string describe() const {
  if (!v2) return "";
  std::ostringstream text;
  if (battery_pct >= 0) {
   text << "Battery " << battery_pct << "%";
   if (charging) text << " (Charging)";
  } else {
   text << "Battery —";
  }
  const char *therm_label = nullptr;
  switch (thermal) {
  case 0: therm_label = "OK"; break;
  case 1: therm_label = "Warm-light"; break;
  case 2: therm_label = "Warm"; break;
  case 3: therm_label = "Hot"; break;
  case 4: therm_label = "Critical"; break;
  default: break;
  }
  if (therm_label) text << " · " << therm_label;
  if (temp_c > 0.0f) {
   text << " (" << std::fixed << std::setprecision(1) << temp_c << "°C)";
  }
  if (fps > 0.0f) {
   text << " · " << std::fixed << std::setprecision(1) << fps << " fps";
  }
  if (packet_gaps > 0) {
   text << " · " << packet_gaps << " drops";
  }
  return text.str();
 }
};

struct ZoomState {
 uint32_t ssrc = 0, status = 4;
 uint64_t nonce = 0;
 float minimum = 0, maximum = 0, requested = 1, submitted = 1, reported = 0;
 bool available() const { return nonce && status != 1 && status != 4 && maximum > minimum && minimum > 0; }

 std::string describe() const {
  if (status == 4) return "Zoom unavailable: start the updated phone stream and receiver. TCP uses the selected media port.";
  if (status == 1) return "Zoom unavailable for this camera route";
  std::ostringstream text;
  text << std::fixed << std::setprecision(2);
  text << "Phone requested " << requested << "x; camera request submitted " << submitted << "x";
  if (std::isfinite(reported)) text << "; camera reported " << reported << "x";
  if (status == 2) text << "; last zoom request rejected";
  if (status == 3) text << "; sending zoom...";
  return text.str();
 }
};

struct RemoteLensOption {
 std::string key;
 std::string label;
};

struct RemoteCapabilities {
 bool af = false;
 bool focus_lock = false;
 float focus_max = 0.0f;
 int ev_min = 0;
 int ev_max = 0;
 float ev_step = 0.0f;
 bool ae_lock = false;
 bool manual_exposure = false;
 int iso_min = 0;
 int iso_max = 0;
 int64_t time_min_ns = 0;
 int64_t time_max_ns = 0;
 bool awb_lock = false;
 std::vector<std::string> wb_modes;
 bool ois = false;
 bool eis = false;
 std::vector<std::string> anti_banding_modes;
 bool torch = false;
 bool smooth_zoom = false;
 std::vector<RemoteLensOption> lenses;

 bool has_focus() const { return af || focus_lock || focus_max > 0.0f; }
 bool has_exposure() const { return ev_max > ev_min || ae_lock || (manual_exposure && iso_max > iso_min && time_max_ns > time_min_ns); }
 bool has_color_optics() const {
  return wb_modes.size() > 1 || awb_lock || ois || eis || anti_banding_modes.size() > 1 || torch || lenses.size() > 1;
 }
 bool has_any() const { return has_focus() || has_exposure() || has_color_optics(); }
};

struct RemoteControlState {
 bool focus_locked = false;
 float focus_dist = -1.0f;
 int ev = 0;
 bool ae_lock = false;
 bool manual_exposure = false;
 int iso = 0;
 int64_t shutter_ns = 0;
 std::string wb_mode = "auto";
 int wb_kelvin = 4500;
 bool awb_lock = false;
 std::string ois = "default";
 std::string eis = "default";
 std::string anti_banding = "auto";
 bool torch = false;
 int screen_saver = 0;
 std::string current_lens_key;
};

}
