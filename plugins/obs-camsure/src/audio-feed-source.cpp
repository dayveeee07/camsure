// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-feed-source.hpp"
#include "audio-feed-bus.hpp"
#include "camera-dock.hpp"
#include "camera-dock-model.hpp"

#include <obs-module.h>
#include <util/platform.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace camsure {
namespace {

struct SourceRef {
	obs_source_t *ptr = nullptr;
	SourceRef() = default;
	explicit SourceRef(obs_source_t *s) : ptr(s) {}
	~SourceRef()
	{
		if (ptr)
			obs_source_release(ptr);
	}
	SourceRef(const SourceRef &) = delete;
	SourceRef &operator=(const SourceRef &) = delete;
	obs_source_t *get() const noexcept { return ptr; }
};

struct DataRef {
	obs_data_t *ptr = nullptr;
	DataRef() = default;
	explicit DataRef(obs_data_t *d) : ptr(d) {}
	~DataRef()
	{
		if (ptr)
			obs_data_release(ptr);
	}
	DataRef(const DataRef &) = delete;
	DataRef &operator=(const DataRef &) = delete;
	obs_data_t *get() const noexcept { return ptr; }
};

struct TargetInspection {
	bool found = false;
	bool audio_enabled = false;
	std::string label;
	std::string status_text;
};

struct CameraChoice {
	std::string uuid;
	std::string display_name;
};

struct AudioFeedSource {
	obs_source_t *obs = nullptr;
	std::mutex state_mutex;
	std::string camera_uuid;
	std::string last_status;
	uint64_t properties_updated = 0;
	std::atomic<uint64_t> last_audio_ns{0};
	AudioFeedSubscription subscription;

	~AudioFeedSource()
	{
		// Unsubscribe before destroying any members; emit_audio never acquires state_mutex.
		subscription.reset();
	}
};

void emit_audio(AudioFeedSource *feed, const AudioFeedPacket &packet)
{
	if (!feed || !feed->obs || packet.frames == 0 || !packet.planes[0])
		return;
	if (packet.channels != 1 && !(packet.channels == 2 && packet.planes[1]))
		return;

	obs_source_audio audio{};
	audio.data[0] = reinterpret_cast<const uint8_t *>(packet.planes[0]);
	if (packet.channels == 2) {
		audio.data[1] = reinterpret_cast<const uint8_t *>(packet.planes[1]);
		audio.speakers = SPEAKERS_STEREO;
		audio.format = AUDIO_FORMAT_FLOAT_PLANAR;
	} else {
		audio.speakers = SPEAKERS_MONO;
		audio.format = AUDIO_FORMAT_FLOAT;
	}
	audio.frames = packet.frames;
	audio.samples_per_sec = packet.sample_rate;
	audio.timestamp = packet.timestamp_ns;
	obs_source_output_audio(feed->obs, &audio);
	feed->last_audio_ns.store(os_gettime_ns(), std::memory_order_relaxed);
}

std::string format_camera_display(const char *obs_name, const char *role_name)
{
	const std::string clean_name = sanitize_role_name(obs_name ? obs_name : "", 128);
	const std::string display_base = clean_name.empty() ? std::string("Camera") : clean_name;
	const std::string clean_role = sanitize_role_name(role_name ? role_name : "");
	if (!clean_role.empty() && clean_role != display_base)
		return clean_role + " (" + display_base + ")";
	return display_base;
}

TargetInspection inspect_target(const std::string &uuid, uint64_t last_audio_ns)
{
	TargetInspection out;
	if (uuid.empty()) {
		out.status_text = "Select a CamSure Camera above.";
		return out;
	}
	SourceRef cam(obs_get_source_by_uuid(uuid.c_str()));
	if (!cam.get() || obs_source_removed(cam.get()) ||
	    std::strcmp(obs_source_get_id(cam.get()), camera_source_id) != 0) {
		out.status_text = "Selected camera was removed — choose another CamSure Camera.";
		return out;
	}
	out.found = true;
	const char *obs_name = obs_source_get_name(cam.get());
	std::string role_name;
	{
		DataRef cam_settings(obs_source_get_settings(cam.get()));
		if (cam_settings.get()) {
			out.audio_enabled = obs_data_get_bool(cam_settings.get(), "audio_enabled");
			const char *role = obs_data_get_string(cam_settings.get(), "role_name");
			if (role)
				role_name = role;
		}
	}
	out.label = effective_camera_label(obs_name ? obs_name : "", role_name);
	if (!out.audio_enabled) {
		out.status_text = "Microphone reception is off on " + out.label +
			" — enable it below or in the CamSure Dock.";
		return out;
	}
	if (last_audio_ns && os_gettime_ns() - last_audio_ns < 2'000'000'000ULL) {
		out.status_text = "Receiving audio from " + out.label;
		return out;
	}
	out.status_text = "Waiting for audio from " + out.label + " (start stream and enable mic on phone)";
	return out;
}

std::vector<CameraChoice> enumerate_cameras()
{
	std::vector<CameraChoice> cameras;
	obs_enum_sources(
		[](void *param, obs_source_t *source) {
			if (!source || obs_source_removed(source) ||
			    std::strcmp(obs_source_get_id(source), camera_source_id) != 0)
				return true;
			const char *uuid = obs_source_get_uuid(source);
			if (!uuid || !*uuid)
				return true;
			const char *obs_name = obs_source_get_name(source);
			const char *role = nullptr;
			DataRef cam_settings(obs_source_get_settings(source));
			if (cam_settings.get())
				role = obs_data_get_string(cam_settings.get(), "role_name");
			static_cast<std::vector<CameraChoice> *>(param)->push_back(
				CameraChoice{uuid, format_camera_display(obs_name, role)});
			return true;
		},
		&cameras);
	std::sort(cameras.begin(), cameras.end(), [](const CameraChoice &a, const CameraChoice &b) {
		if (a.display_name != b.display_name)
			return a.display_name < b.display_name;
		return a.uuid < b.uuid;
	});
	return cameras;
}

void feed_defaults(obs_data_t *data)
{
	obs_data_set_default_string(data, "camera_uuid", "");
}

void feed_update(void *data, obs_data_t *settings) noexcept
{
	auto *feed = static_cast<AudioFeedSource *>(data);
	if (!feed || !settings)
		return;
	try {
		const char *raw_uuid = obs_data_get_string(settings, "camera_uuid");
		const std::string target_uuid = raw_uuid ? raw_uuid : "";
		std::lock_guard<std::mutex> lock(feed->state_mutex);
		if (feed->camera_uuid == target_uuid)
			return;
		feed->subscription.reset();
		feed->camera_uuid = target_uuid;
		feed->last_audio_ns.store(0, std::memory_order_relaxed);
		if (!target_uuid.empty()) {
			feed->subscription = AudioFeedBus::instance().subscribe(
				target_uuid, [feed](const AudioFeedPacket &packet) { emit_audio(feed, packet); });
		}
	} catch (...) {
		blog(LOG_ERROR, "[CamSure] Audio Feed update failed");
	}
}

void *feed_create(obs_data_t *settings, obs_source_t *obs) noexcept
{
	try {
		auto feed = std::make_unique<AudioFeedSource>();
		feed->obs = obs;
		feed_update(feed.get(), settings);
		return feed.release();
	} catch (...) {
		blog(LOG_ERROR, "[CamSure] Audio Feed allocation failed");
		return nullptr;
	}
}

void feed_destroy(void *data)
{
	delete static_cast<AudioFeedSource *>(data);
}

void feed_tick(void *data, float) noexcept
{
	auto *feed = static_cast<AudioFeedSource *>(data);
	if (!feed || !feed->obs)
		return;
	try {
		const uint64_t now = os_gettime_ns();
		if (now - feed->properties_updated < 1'000'000'000ULL)
			return;
		feed->properties_updated = now;

		std::string target_uuid;
		{
			std::lock_guard<std::mutex> lock(feed->state_mutex);
			target_uuid = feed->camera_uuid;
		}
		const auto inspected = inspect_target(target_uuid, feed->last_audio_ns.load(std::memory_order_relaxed));
		bool changed = false;
		{
			std::lock_guard<std::mutex> lock(feed->state_mutex);
			if (inspected.status_text != feed->last_status) {
				feed->last_status = inspected.status_text;
				changed = true;
			}
		}
		if (changed)
			obs_source_update_properties(feed->obs);
	} catch (...) {
	}
}

bool on_camera_changed(void *data, obs_properties_t *props, obs_property_t *, obs_data_t *settings)
{
	auto *feed = static_cast<AudioFeedSource *>(data);
	if (!props || !settings)
		return false;
	const char *raw_uuid = obs_data_get_string(settings, "camera_uuid");
	const std::string selected_uuid = raw_uuid ? raw_uuid : "";

	std::string active_uuid;
	uint64_t last_audio = 0;
	if (feed) {
		std::lock_guard<std::mutex> lock(feed->state_mutex);
		active_uuid = feed->camera_uuid;
		if (selected_uuid == active_uuid)
			last_audio = feed->last_audio_ns.load(std::memory_order_relaxed);
	}
	const auto inspected = inspect_target(selected_uuid, last_audio);
	if (auto *status_prop = obs_properties_get(props, "audio_feed_status"))
		obs_property_set_description(status_prop, inspected.status_text.c_str());
	if (auto *enable_prop = obs_properties_get(props, "enable_camera_mic"))
		obs_property_set_enabled(
			enable_prop, feed && inspected.found && !inspected.audio_enabled && selected_uuid == active_uuid);
	return true;
}

bool on_enable_camera_mic(obs_properties_t *, obs_property_t *, void *data)
{
	auto *feed = static_cast<AudioFeedSource *>(data);
	if (!feed)
		return false;
	std::string target_uuid;
	{
		std::lock_guard<std::mutex> lock(feed->state_mutex);
		target_uuid = feed->camera_uuid;
	}
	if (target_uuid.empty())
		return false;
	SourceRef cam(obs_get_source_by_uuid(target_uuid.c_str()));
	if (!cam.get() || obs_source_removed(cam.get()) ||
	    std::strcmp(obs_source_get_id(cam.get()), camera_source_id) != 0)
		return false;
	DataRef cam_settings(obs_source_get_settings(cam.get()));
	if (!cam_settings.get())
		return false;
	obs_data_set_bool(cam_settings.get(), "audio_enabled", true);
	obs_source_update(cam.get(), cam_settings.get());
	obs_source_update_properties(feed->obs);
	return true;
}

bool on_refresh_cameras(obs_properties_t *, obs_property_t *, void *data)
{
	auto *feed = static_cast<AudioFeedSource *>(data);
	if (feed && feed->obs)
		obs_source_update_properties(feed->obs);
	return false;
}

obs_properties_t *feed_properties(void *data)
{
	auto *props = obs_properties_create();
	auto *camera_list = obs_properties_add_list(
		props, "camera_uuid", "Source camera", OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(camera_list, "(Select a CamSure Camera)", "");

	std::string current_uuid;
	uint64_t last_audio = 0;
	if (data) {
		auto *feed = static_cast<AudioFeedSource *>(data);
		std::lock_guard<std::mutex> lock(feed->state_mutex);
		current_uuid = feed->camera_uuid;
		last_audio = feed->last_audio_ns.load(std::memory_order_relaxed);
	}

	const auto cameras = enumerate_cameras();
	bool found_current = current_uuid.empty();
	for (const auto &cam : cameras) {
		obs_property_list_add_string(camera_list, cam.display_name.c_str(), cam.uuid.c_str());
		if (cam.uuid == current_uuid)
			found_current = true;
	}
	if (!found_current)
		obs_property_list_add_string(camera_list, "(Missing camera)", current_uuid.c_str());

	const auto inspected = inspect_target(current_uuid, last_audio);
	obs_properties_add_text(props, "audio_feed_status", inspected.status_text.c_str(), OBS_TEXT_INFO);
	auto *enable_btn = obs_properties_add_button2(
		props, "enable_camera_mic", "Enable microphone on selected camera", on_enable_camera_mic, data);
	obs_property_set_enabled(enable_btn, data && inspected.found && !inspected.audio_enabled);
	obs_properties_add_button2(props, "refresh_cameras", "Refresh camera list / status", on_refresh_cameras, data);
	obs_properties_add_text(props, "audio_feed_help",
		"Adds only this phone's microphone to the scene without adding its camera video or triggering LIVE tally. "
		"Tip: if this Audio Feed and its Camera are both in the same scene, mute the Camera in the OBS Audio Mixer so audio doesn't play twice.",
		OBS_TEXT_INFO);
	obs_property_set_modified_callback2(camera_list, on_camera_changed, data);
	return props;
}

} // namespace

void register_audio_feed_source(const char *(*get_name_fn)(void *))
{
	obs_source_info info{};
	info.id = audio_feed_source_id;
	info.type = OBS_SOURCE_TYPE_INPUT;
	info.output_flags = OBS_SOURCE_AUDIO;
	info.icon_type = OBS_ICON_TYPE_AUDIO_INPUT;
	info.get_name = get_name_fn;
	info.create = feed_create;
	info.destroy = feed_destroy;
	info.get_defaults = feed_defaults;
	info.get_properties = feed_properties;
	info.update = feed_update;
	info.video_tick = feed_tick;
	obs_register_source(&info);
}

} // namespace camsure
