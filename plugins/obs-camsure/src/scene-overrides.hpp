// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "camera-dock-types.hpp"
#include "camera-dock-model.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <iomanip>
#include <locale>
#include <map>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace camsure {

enum class OverrideTrigger {
	Program = 0,
	PreviewIfOffAir = 1,
};

struct SceneOverrideRule {
	std::string scene_uuid;
	std::string camera_uuid;
	std::string scene_name_hint;
	OverrideTrigger trigger = OverrideTrigger::Program;
	int zoom_duration_ms = 1200;

	bool apply_zoom = false;
	double zoom = 1.0;

	bool apply_mic = false;
	bool mic_enabled = false;

	bool apply_exposure = false;
	bool manual_exposure = false;
	int ev = 0;
	bool ae_lock = false;
	int iso = 0;
	int64_t shutter_ns = 0;

	bool apply_wb = false;
	std::string wb_mode = "auto";
	int wb_kelvin = 4500;
	bool awb_lock = false;

	bool apply_focus = false;
	bool focus_locked = false;
	float focus_dist = -1.0f; // < 0 means AF trigger / unlocked auto focus

	bool apply_dim = false;
	int screen_saver = 0;

	bool apply_torch = false;
	bool torch = false;

	bool has_any_override() const
	{
		return apply_zoom || apply_mic || apply_exposure || apply_wb || apply_focus || apply_dim || apply_torch;
	}
};

inline std::string format_smooth_zoom_value(double ratio, int duration_ms)
{
	const double safe_ratio = (std::isfinite(ratio) && ratio > 0.0) ? ratio : 1.0;
	const int safe_ms = std::clamp(duration_ms, 0, 10000);
	std::ostringstream oss;
	oss.imbue(std::locale::classic());
	oss << std::fixed << std::setprecision(4) << safe_ratio << "|" << safe_ms;
	return oss.str();
}

inline std::string format_zoom_speed_label(int duration_ms)
{
	if (duration_ms <= 0) return "Instant";
	if (duration_ms <= 500) return "Fast";
	if (duration_ms <= 1600) return "Smooth";
	return "Slow";
}

inline std::string describe_rule_summary(const SceneOverrideRule &rule)
{
	std::vector<std::string> parts;
	if (rule.apply_zoom) {
		std::ostringstream oss;
		oss.imbue(std::locale::classic());
		oss << std::fixed << std::setprecision(2) << rule.zoom << "x (" << format_zoom_speed_label(rule.zoom_duration_ms) << ")";
		parts.push_back(oss.str());
	}
	if (rule.apply_mic) {
		parts.push_back(rule.mic_enabled ? "Mic On" : "Mic Off");
	}
	if (rule.apply_exposure) {
		if (rule.manual_exposure) {
			parts.push_back("Manual Exp");
		} else {
			parts.push_back("Auto Exp");
		}
	}
	if (rule.apply_wb) {
		if (rule.wb_mode == "manual")
			parts.push_back(std::to_string(std::clamp(rule.wb_kelvin, 2500, 8000)) + "K");
		else if (!rule.wb_mode.empty())
			parts.push_back("WB " + rule.wb_mode);
	}
	if (rule.apply_focus) {
		if (rule.focus_dist >= 0.0f) {
			std::ostringstream oss;
			oss.imbue(std::locale::classic());
			oss << std::fixed << std::setprecision(1) << rule.focus_dist << "D";
			parts.push_back(oss.str());
		} else {
			parts.push_back(rule.focus_locked ? "Focus Lock" : "AF");
		}
	}
	if (rule.apply_dim) {
		parts.push_back(rule.screen_saver == 2 ? "Black" : rule.screen_saver == 1 ? "Dim" : "Screen On");
	}
	if (rule.apply_torch) {
		parts.push_back(rule.torch ? "Torch On" : "Torch Off");
	}
	std::string out;
	for (size_t i = 0; i < parts.size(); ++i) {
		if (i > 0) out += " · ";
		out += parts[i];
	}
	return out;
}

struct RemoteCommandAction {
	std::string cmd;
	std::string val;
};

struct PlannedOverrideActions {
	std::optional<bool> set_audio_enabled;
	std::optional<double> instant_zoom;
	std::vector<RemoteCommandAction> commands;

	bool empty() const
	{
		return !set_audio_enabled.has_value() && !instant_zoom.has_value() && commands.empty();
	}
};

inline bool should_fire_override(
	const SceneOverrideRule &rule,
	bool is_preview_event,
	TallyState current_tally,
	bool master_enabled)
{
	if (!master_enabled || !rule.has_any_override())
		return false;
	if (is_preview_event) {
		return rule.trigger == OverrideTrigger::PreviewIfOffAir && current_tally != TallyState::Program;
	}
	return true;
}

inline PlannedOverrideActions plan_override_actions(
	const SceneOverrideRule &rule,
	const ZoomState &zoom,
	const RemoteCapabilities &caps,
	bool v2_connected)
{
	PlannedOverrideActions out;
	if (rule.apply_mic) {
		out.set_audio_enabled = rule.mic_enabled;
	}
	if (rule.apply_zoom && zoom.available() && std::isfinite(rule.zoom)) {
		const double clamped = std::clamp(rule.zoom, double(zoom.minimum), double(zoom.maximum));
		const int dur = std::clamp(rule.zoom_duration_ms, 0, 10000);
		if (v2_connected && caps.smooth_zoom && dur > 0) {
			out.commands.push_back({"zoom_smooth", format_smooth_zoom_value(clamped, dur)});
		} else {
			out.instant_zoom = clamped;
		}
	}
	if (!v2_connected) {
		return out;
	}

	if (rule.apply_exposure && caps.has_exposure()) {
		if (rule.manual_exposure && caps.manual_exposure && caps.iso_max > caps.iso_min && caps.time_max_ns > caps.time_min_ns) {
			out.commands.push_back({"exp_mode", "manual"});
			if (rule.iso > 0) {
				out.commands.push_back({"iso", std::to_string(std::clamp(rule.iso, caps.iso_min, caps.iso_max))});
			}
			if (rule.shutter_ns > 0) {
				out.commands.push_back({"shutter_ns", std::to_string(std::clamp(rule.shutter_ns, caps.time_min_ns, caps.time_max_ns))});
			}
		} else {
			if (caps.manual_exposure) {
				out.commands.push_back({"exp_mode", "auto"});
			}
			if (caps.ev_max > caps.ev_min) {
				out.commands.push_back({"ev", std::to_string(std::clamp(rule.ev, caps.ev_min, caps.ev_max))});
			}
			if (caps.ae_lock) {
				out.commands.push_back({"ae_lock", rule.ae_lock ? "1" : "0"});
			}
		}
	}

	if (rule.apply_wb) {
		const bool mode_supported = std::find(caps.wb_modes.begin(), caps.wb_modes.end(), rule.wb_mode) != caps.wb_modes.end();
		if (mode_supported) {
			out.commands.push_back({"wb_mode", rule.wb_mode});
			if (rule.wb_mode == "manual") {
				out.commands.push_back({"wb_kelvin", std::to_string(std::clamp(rule.wb_kelvin, 2500, 8000))});
			} else if (rule.wb_mode == "auto" && caps.awb_lock) {
				out.commands.push_back({"awb_lock", rule.awb_lock ? "1" : "0"});
			}
		} else if (caps.awb_lock && rule.wb_mode == "auto") {
			out.commands.push_back({"awb_lock", rule.awb_lock ? "1" : "0"});
		}
	}

	if (rule.apply_focus && caps.has_focus()) {
		if (rule.focus_dist >= 0.0f && caps.focus_max > 0.0f && std::isfinite(rule.focus_dist)) {
			const float clamped = std::clamp(rule.focus_dist, 0.0f, caps.focus_max);
			std::ostringstream oss;
			oss.imbue(std::locale::classic());
			oss << std::fixed << std::setprecision(2) << double(clamped);
			out.commands.push_back({"focus_dist", oss.str()});
		} else if (rule.focus_locked && caps.focus_lock) {
			out.commands.push_back({"focus_lock", "1"});
		} else {
			if (caps.focus_lock)
				out.commands.push_back({"focus_lock", "0"});
			if (caps.af)
				out.commands.push_back({"af_trigger", "1"});
		}
	}

	if (rule.apply_dim) {
		out.commands.push_back({"screen_saver", std::to_string(std::clamp(rule.screen_saver, 0, 2))});
	}

	if (rule.apply_torch && caps.torch) {
		out.commands.push_back({"torch", rule.torch ? "1" : "0"});
	}

	return out;
}

class SceneOverrideStore {
public:
	using Key = std::pair<std::string, std::string>; // (camera_uuid, scene_uuid)

	void upsert(SceneOverrideRule rule)
	{
		if (rule.camera_uuid.empty() || rule.scene_uuid.empty())
			return;
		if (!rule.has_any_override()) {
			remove(rule.camera_uuid, rule.scene_uuid);
			return;
		}
		rule.zoom_duration_ms = std::clamp(rule.zoom_duration_ms, 0, 10000);
		rule.screen_saver = std::clamp(rule.screen_saver, 0, 2);
		rule.scene_name_hint = sanitize_role_name(rule.scene_name_hint, 64);
		Key key{rule.camera_uuid, rule.scene_uuid};
		rules.insert_or_assign(std::move(key), std::move(rule));
	}

	bool remove(std::string_view camera_uuid, std::string_view scene_uuid)
	{
		return rules.erase(Key{std::string(camera_uuid), std::string(scene_uuid)}) > 0;
	}

	std::optional<SceneOverrideRule> find(std::string_view camera_uuid, std::string_view scene_uuid) const
	{
		const auto it = rules.find(Key{std::string(camera_uuid), std::string(scene_uuid)});
		if (it == rules.end())
			return std::nullopt;
		return it->second;
	}

	std::vector<SceneOverrideRule> for_camera(std::string_view camera_uuid) const
	{
		std::vector<SceneOverrideRule> out;
		for (const auto &[key, rule] : rules) {
			if (key.first == camera_uuid)
				out.push_back(rule);
		}
		return out;
	}

	std::vector<SceneOverrideRule> all() const
	{
		std::vector<SceneOverrideRule> out;
		out.reserve(rules.size());
		for (const auto &[_, rule] : rules)
			out.push_back(rule);
		return out;
	}

	size_t count_for_camera(std::string_view camera_uuid) const
	{
		size_t count = 0;
		for (const auto &[key, _] : rules) {
			if (key.first == camera_uuid)
				++count;
		}
		return count;
	}

	void clear() { rules.clear(); }

private:
	std::map<Key, SceneOverrideRule> rules;
};

} // namespace camsure
