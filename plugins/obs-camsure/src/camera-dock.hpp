// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include "camera-dock-types.hpp"
#include "crew-channel.hpp"
#include <obs.h>

namespace camsure {
inline constexpr char camera_source_id[] = "camsure_camera";
inline constexpr char audio_feed_source_id[] = "camsure_audio_feed";

struct CameraDockStatus {
	std::string connection;
	std::string microphone;
	std::string role_name;
	std::string transport;
	std::string latency_profile;
	bool latency_profile_editable = false;
	bool receiver_running = false;
	bool can_toggle_receiver = false;
	bool audio_enabled = false;
	bool video_live = false;
	uint32_t video_width = 0;
	uint32_t video_height = 0;
	std::string decoder_backend;
	TallyState tally = TallyState::Idle;
	PhoneTelemetry telemetry;
	ZoomState zoom;
	double zoom_value = 1.0;
	RemoteCapabilities capabilities;
	RemoteControlState controls;
	CrewStatus crew;
};

#ifdef CAMSURE_CAMERA_DOCK
TallyState obs_camera_tally(obs_source_t *source);
#else
inline TallyState obs_camera_tally(obs_source_t *source)
{
	return obs_source_active(source) ? TallyState::Program :
		obs_source_showing(source) ? TallyState::Preview : TallyState::Idle;
}
#endif

CameraDockStatus camera_dock_status(obs_source_t *source);
bool camera_dock_zoom(obs_source_t *source, double value, const ZoomState &expected);
bool camera_dock_identify(obs_source_t *source);
bool camera_dock_command(obs_source_t *source, const std::string &cmd, const std::string &value,
	uint32_t expected_ssrc, uint64_t expected_nonce);
uint32_t camera_dock_cue(obs_source_t *source, CueMode mode, const std::string &text, const ZoomState &expected);
bool camera_dock_set_role_name(obs_source_t *source, const std::string &role_name);
bool camera_dock_set_audio_enabled(obs_source_t *source, bool enabled);
bool camera_dock_set_latency_profile(obs_source_t *source, const std::string &profile);
bool camera_dock_set_receiver_running(obs_source_t *source, bool running);
void register_camera_dock();
void unregister_camera_dock();
}
