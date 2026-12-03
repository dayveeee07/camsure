// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "camera-dock-types.hpp"
#include <obs.h>

namespace camsure {
inline constexpr char camera_source_id[] = "camsure_camera";

struct CameraDockStatus {
	std::string connection;
	std::string microphone;
	TallyState tally = TallyState::Idle;
	PhoneTelemetry telemetry;
	ZoomState zoom;
	double zoom_value = 1.0;
	RemoteCapabilities capabilities;
	RemoteControlState controls;
};

CameraDockStatus camera_dock_status(obs_source_t *source);
bool camera_dock_zoom(obs_source_t *source, double value, const ZoomState &expected);
bool camera_dock_identify(obs_source_t *source);
bool camera_dock_command(obs_source_t *source, const std::string &cmd, const std::string &value,
	uint32_t expected_ssrc, uint64_t expected_nonce);
void register_camera_dock();
void unregister_camera_dock();
}
