// SPDX-License-Identifier: GPL-2.0-or-later
#include "scene-overrides.hpp"

#include <iostream>
#include <stdexcept>
#include <string>

namespace {
void expect(bool ok, const char *message)
{
	if (!ok)
		throw std::runtime_error(message);
}
}

int main()
{
	try {
		using namespace camsure;

		expect(format_smooth_zoom_value(2.5, 1200) == "2.5000|1200", "Smooth zoom wire format");
		expect(format_smooth_zoom_value(3.0, 25000) == "3.0000|10000", "Duration clamp");
		expect(format_zoom_speed_label(0) == "Instant", "Instant label");
		expect(format_zoom_speed_label(400) == "Fast", "Fast label");
		expect(format_zoom_speed_label(1200) == "Smooth", "Smooth label");
		expect(format_zoom_speed_label(2500) == "Slow", "Slow label");

		SceneOverrideRule rule;
		rule.scene_uuid = "scene-pulpit";
		rule.camera_uuid = "cam-1";
		rule.scene_name_hint = "Pulpit Tight";
		rule.trigger = OverrideTrigger::PreviewIfOffAir;
		rule.zoom_duration_ms = 1200;
		rule.apply_zoom = true;
		rule.zoom = 10.0; // Should clamp to max 4.0
		rule.apply_mic = true;
		rule.mic_enabled = true;
		rule.apply_exposure = true;
		rule.manual_exposure = false;
		rule.ev = 20; // Should clamp to ev_max
		rule.ae_lock = true;
		rule.apply_wb = true;
		rule.wb_mode = "manual";
		rule.wb_kelvin = 5200;
		rule.apply_focus = true;
		rule.focus_dist = 1.5f;
		rule.apply_dim = true;
		rule.screen_saver = 1;
		rule.apply_torch = true;
		rule.torch = true;

		// Master pause & Preview On-Air safety interlock checks.
		expect(!should_fire_override(rule, false, TallyState::Idle, false), "Master paused blocks trigger");
		expect(!should_fire_override(rule, true, TallyState::Program, true), "Preview blocks rule when camera is ON AIR");
		expect(should_fire_override(rule, true, TallyState::Idle, true), "Preview allows rule when camera is OFF AIR");
		expect(should_fire_override(rule, false, TallyState::Program, true), "Program switch triggers rule");

		rule.trigger = OverrideTrigger::Program;
		expect(!should_fire_override(rule, true, TallyState::Idle, true), "Program-only rule skips preview event");

		// Mic override still plans even when phone control is disconnected.
		ZoomState unavailable;
		RemoteCapabilities empty_caps;
		const auto offline_plan = plan_override_actions(rule, unavailable, empty_caps, false);
		expect(offline_plan.set_audio_enabled == std::optional<bool>(true), "Mic applies before phone connects");
		expect(!offline_plan.instant_zoom.has_value() && offline_plan.commands.empty(), "Remote commands withheld when v2 offline");

		// V2 with smooth zoom capability emits zoom_smooth + clamped/capability-gated commands.
		ZoomState zoom;
		zoom.ssrc = 11;
		zoom.status = 0;
		zoom.nonce = 22;
		zoom.minimum = 1.0f;
		zoom.maximum = 4.0f;

		RemoteCapabilities caps;
		caps.smooth_zoom = true;
		caps.manual_exposure = true;
		caps.ev_min = -6;
		caps.ev_max = 6;
		caps.ae_lock = true;
		caps.wb_modes = {"auto", "manual"};
		caps.focus_max = 10.0f;
		caps.torch = true;

		const auto v2_plan = plan_override_actions(rule, zoom, caps, true);
		expect(!v2_plan.instant_zoom.has_value(), "Smooth zoom uses zoom_smooth command instead of instant zoom");
		auto has_cmd = [&](std::string_view c, std::string_view v) {
			for (const auto &action : v2_plan.commands) {
				if (action.cmd == c && action.val == v) return true;
			}
			return false;
		};
		expect(has_cmd("zoom_smooth", "4.0000|1200"), "Clamped zoom_smooth action");
		expect(has_cmd("exp_mode", "auto"), "Auto exposure mode");
		expect(has_cmd("ev", "6"), "Clamped EV");
		expect(has_cmd("ae_lock", "1"), "AE lock");
		expect(has_cmd("wb_mode", "manual"), "Manual WB");
		expect(has_cmd("wb_kelvin", "5200"), "WB Kelvin");
		expect(has_cmd("focus_dist", "1.50"), "Focus distance");
		expect(has_cmd("screen_saver", "1"), "Screen saver");
		expect(has_cmd("torch", "1"), "Torch");

		// Legacy / non-smooth phone falls back cleanly to instant_zoom.
		caps.smooth_zoom = false;
		const auto fallback_plan = plan_override_actions(rule, zoom, caps, true);
		expect(fallback_plan.instant_zoom == std::optional<double>(4.0), "Instant zoom fallback when czsm missing");

		// Store CRUD & summary.
		SceneOverrideStore store;
		store.upsert(rule);
		expect(store.count_for_camera("cam-1") == 1, "Store count");
		const auto found = store.find("cam-1", "scene-pulpit");
		expect(found.has_value() && describe_rule_summary(*found).find("10.00x (Smooth)") != std::string::npos,
			"Rule summary formatting");
		expect(store.remove("cam-1", "scene-pulpit") && store.count_for_camera("cam-1") == 0, "Rule removal");

		std::cout << "PASS: CamSure scene overrides trigger gating, On-Air interlock, smooth zoom fallback, and store CRUD\n";
		return 0;
	} catch (const std::exception &error) {
		std::cerr << error.what() << '\n';
		return 1;
	}
}
