// SPDX-License-Identifier: GPL-2.0-or-later
#include "camera-dock-model.hpp"

#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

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

		expect(sanitize_role_name("  Pulpit   Main \n\t ") == "Pulpit Main", "Role whitespace normalization");
		expect(sanitize_role_name(std::string(64, 'a')).size() == 48, "Role truncation to 48 bytes");
		expect(sanitize_role_name("\t \n") == "", "Blank role trims to empty");

		// UTF-8 safe truncation check (2-byte UTF-8 char 'é' repeated 30 times = 60 bytes).
		std::string utf8_role;
		for (int i = 0; i < 30; ++i)
			utf8_role += "\xC3\xA9";
		const std::string trimmed_utf8 = sanitize_role_name(utf8_role, 5);
		expect(trimmed_utf8.size() == 4 && trimmed_utf8 == "\xC3\xA9\xC3\xA9", "UTF-8 boundary truncation");

		// Auto-assigned connection fallback vs optional explicit role label.
		expect(effective_camera_label("CamSure 1", "") == "CamSure 1", "Blank role preserves auto-assigned OBS source name");
		expect(effective_camera_label("CamSure 1", "   \t ") == "CamSure 1", "Whitespace role falls back to OBS source name");
		expect(effective_camera_label("CamSure 1", "Stage Left") == "Stage Left", "Explicit role overrides display name");
		expect(effective_camera_label("", "") == "Camera", "Empty fallback");

		// Parameter chips formatting.
		expect(format_resolution_tag(3840, 2160) == "4K", "4K tag");
		expect(format_resolution_tag(2560, 1440) == "1440p", "1440p tag");
		expect(format_resolution_tag(1920, 1080) == "1080p", "1080p tag");
		expect(format_resolution_tag(1280, 720) == "720p", "720p tag");
		expect(format_resolution_tag(854, 480) == "854x480", "Generic WxH tag");
		expect(format_resolution_tag(0, 1080).empty(), "Zero dimension produces empty tag");

		expect(format_bitrate_tag(0).empty(), "Zero bitrate hidden");
		expect(format_bitrate_tag(850) == "850 kbps", "kbps formatting");
		expect(format_bitrate_tag(6200) == "6.2 Mbps", "Mbps formatting");

		expect(format_latency_profile_label("ultra-low") == "Ultra-Low", "Ultra-Low label");
		expect(format_latency_profile_label("balanced") == "Balanced", "Balanced label");
		expect(format_latency_profile_label("stable") == "Stable", "Stable label");
		expect(format_latency_profile_label("other").empty(), "Unknown profile empty");

		std::vector<FleetCameraSnapshot> fleet{
			{"u3", "Cam 3", "", TallyState::Idle, false, true, false},
			{"u1", "Cam 1", "Wide", TallyState::Preview, true, false, false},
			{"u2", "Cam 2", "Pulpit", TallyState::Program, true, false, true},
			{"u4", "Cam 4", "Choir", TallyState::Idle, true, false, false},
		};
		const FleetSummary summary = summarize_fleet(fleet);
		expect(summary.total == 4 && summary.live == 3 && summary.on_air == 1 &&
			summary.preview == 1 && summary.warnings == 1 && summary.urgent_replies == 1,
			"Fleet summary counts match");

		std::vector<FleetCameraSnapshot> by_tally = fleet;
		std::sort(by_tally.begin(), by_tally.end(), [](const auto &a, const auto &b) {
			return compare_fleet_cameras(a, b, DockSortMode::TallyFirst);
		});
		expect(by_tally[0].uuid == "u2" && by_tally[1].uuid == "u1" &&
			by_tally[2].uuid == "u4" && by_tally[3].uuid == "u3",
			"TallyFirst ordering puts Program, Preview, Live, then Offline");

		std::vector<FleetCameraSnapshot> by_name = fleet;
		std::sort(by_name.begin(), by_name.end(), [](const auto &a, const auto &b) {
			return compare_fleet_cameras(a, b, DockSortMode::NameAsc);
		});
		// Effective labels: Cam 3 ("u3"), Choir ("u4"), Pulpit ("u2"), Wide ("u1")
		expect(by_name[0].uuid == "u3" && by_name[1].uuid == "u4" &&
			by_name[2].uuid == "u2" && by_name[3].uuid == "u1",
			"NameAsc ordering sorts by effective camera role/name");

		std::cout << "PASS: CamSure dock model role sanitization, parameter tags, fleet summary, and sort order\n";
		return 0;
	} catch (const std::exception &error) {
		std::cerr << error.what() << '\n';
		return 1;
	}
}
