// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "camera-dock-types.hpp"

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <iomanip>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>

namespace camsure {

enum class DockSortMode { TallyFirst = 0, NameAsc = 1 };

inline std::string sanitize_role_name(std::string_view raw, size_t max_bytes = 48)
{
	std::string out;
	out.reserve(std::min(raw.size(), max_bytes));
	bool prev_space = true;
	for (unsigned char ch : raw) {
		const bool is_space = ch < 0x20 || ch == 0x7f || ch == ' ';
		if (is_space) {
			if (!prev_space) {
				out.push_back(' ');
				prev_space = true;
			}
		} else {
			out.push_back(char(ch));
			prev_space = false;
		}
	}
	while (!out.empty() && out.back() == ' ')
		out.pop_back();
	if (out.size() > max_bytes) {
		size_t end = max_bytes;
		while (end > 0 && (static_cast<unsigned char>(out[end]) & 0xc0) == 0x80)
			--end;
		out.resize(end);
		while (!out.empty() && out.back() == ' ')
			out.pop_back();
	}
	return out;
}

inline std::string effective_camera_label(std::string_view obs_source_name, std::string_view role_name)
{
	std::string clean_role = sanitize_role_name(role_name);
	if (!clean_role.empty())
		return clean_role;
	std::string clean_source = sanitize_role_name(obs_source_name, 128);
	return clean_source.empty() ? std::string("Camera") : clean_source;
}

inline std::string format_resolution_tag(uint32_t width, uint32_t height)
{
	if (!width || !height)
		return {};
	if (width == 3840 && height == 2160)
		return "4K";
	if (width == 2560 && height == 1440)
		return "1440p";
	if (width == 1920 && height == 1080)
		return "1080p";
	if (width == 1280 && height == 720)
		return "720p";
	return std::to_string(width) + "x" + std::to_string(height);
}

inline std::string format_bitrate_tag(int bitrate_kbps)
{
	if (bitrate_kbps <= 0)
		return {};
	if (bitrate_kbps >= 1000) {
		std::ostringstream oss;
		oss << std::fixed << std::setprecision(1) << (double(bitrate_kbps) / 1000.0) << " Mbps";
		return oss.str();
	}
	return std::to_string(bitrate_kbps) + " kbps";
}

inline std::string format_latency_profile_label(std::string_view id)
{
	if (id == "ultra-low")
		return "Ultra-Low";
	if (id == "stable")
		return "Stable";
	if (id == "balanced")
		return "Balanced";
	return {};
}

struct FleetSummary {
	size_t total = 0;
	size_t live = 0;
	size_t on_air = 0;
	size_t preview = 0;
	size_t warnings = 0;
	size_t urgent_replies = 0;
};

struct FleetCameraSnapshot {
	std::string uuid;
	std::string source_name;
	std::string role_name;
	TallyState tally = TallyState::Idle;
	bool video_live = false;
	bool warning = false;
	bool urgent_reply = false;
};

inline FleetSummary summarize_fleet(const std::vector<FleetCameraSnapshot> &cameras)
{
	FleetSummary summary;
	summary.total = cameras.size();
	for (const auto &cam : cameras) {
		if (cam.video_live)
			++summary.live;
		if (cam.tally == TallyState::Program)
			++summary.on_air;
		else if (cam.tally == TallyState::Preview)
			++summary.preview;
		if (cam.warning)
			++summary.warnings;
		if (cam.urgent_reply)
			++summary.urgent_replies;
	}
	return summary;
}

inline int tally_sort_rank(TallyState tally, bool video_live)
{
	if (tally == TallyState::Program)
		return 0;
	if (tally == TallyState::Preview)
		return 1;
	if (video_live)
		return 2;
	return 3;
}

inline bool compare_ascii_ci(std::string_view a, std::string_view b, int &result)
{
	const size_t n = std::min(a.size(), b.size());
	for (size_t i = 0; i < n; ++i) {
		const unsigned char ca = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(a[i])));
		const unsigned char cb = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(b[i])));
		if (ca != cb) {
			result = ca < cb ? -1 : 1;
			return true;
		}
	}
	if (a.size() != b.size()) {
		result = a.size() < b.size() ? -1 : 1;
		return true;
	}
	result = 0;
	return false;
}

inline bool compare_fleet_cameras(const FleetCameraSnapshot &a, const FleetCameraSnapshot &b, DockSortMode mode)
{
	if (mode == DockSortMode::TallyFirst) {
		const int ra = tally_sort_rank(a.tally, a.video_live);
		const int rb = tally_sort_rank(b.tally, b.video_live);
		if (ra != rb)
			return ra < rb;
	}
	const std::string la = effective_camera_label(a.source_name, a.role_name);
	const std::string lb = effective_camera_label(b.source_name, b.role_name);
	int cmp = 0;
	if (compare_ascii_ci(la, lb, cmp))
		return cmp < 0;
	if (la != lb)
		return la < lb;
	return a.uuid < b.uuid;
}

} // namespace camsure
