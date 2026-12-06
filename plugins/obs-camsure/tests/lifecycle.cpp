// SPDX-License-Identifier: GPL-2.0-or-later
// Runs against real libobs and D3D11; does not substitute for OBS frontend acceptance.
#include <obs-module.h>
#include <util/platform.h>
#include <graphics/vec4.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include <windows.h>

struct AudioProbe {
 std::atomic<unsigned> blocks{0}, tone{0}, silence{0}, adjusted{0};
 std::atomic<uint64_t> timestamp{0};
};
static void capture_audio(void *param, obs_source_t *, const audio_data *data, bool) {
 auto &probe = *static_cast<AudioProbe *>(param);
 const auto *samples = reinterpret_cast<const float *>(data->data[0]);
 float peak = 0;
 for (uint32_t i = 0; i < data->frames; ++i) peak = (std::max)(peak, std::abs(samples[i]));
 ++probe.blocks; if (peak > 0.1f) ++probe.tone; if (peak == 0) ++probe.silence;
 if (data->frames > 480 && data->frames <= 485) ++probe.adjusted;
 probe.timestamp.store(data->timestamp);
}

static void require(bool ok, const char *message)
{
	if (!ok)
		throw std::runtime_error(message);
}

static void verify_obs_frame_pixels(const obs_source_frame *frame, uint32_t expected_w, uint32_t expected_h)
{
	require(frame && frame->width == expected_w && frame->height == expected_h, "Decoded OBS dimensions");
	require(frame->format == VIDEO_FORMAT_NV12 || frame->format == VIDEO_FORMAT_I420, "Decoded OBS format");
	require(frame->data[0] != nullptr && frame->linesize[0] >= expected_w, "Decoded OBS luma plane");
	const uint8_t y = frame->data[0][size_t(frame->linesize[0]) * 10 + 10];
	require(y >= 70 && y <= 95, "Decoded OBS luma");
	if (frame->format == VIDEO_FORMAT_NV12) {
		require(frame->data[1] != nullptr && frame->linesize[1] >= expected_w, "Decoded OBS NV12 chroma plane");
		const uint8_t u = frame->data[1][size_t(frame->linesize[1]) * 5 + 10];
		const uint8_t v = frame->data[1][size_t(frame->linesize[1]) * 5 + 11];
		require(u >= 82 && u <= 98, "Decoded OBS NV12 U chroma");
		require(v >= 172 && v <= 188, "Decoded OBS NV12 V chroma");
	} else {
		require(frame->data[1] != nullptr && frame->data[2] != nullptr &&
			frame->linesize[1] >= expected_w / 2 && frame->linesize[2] >= expected_w / 2,
			"Decoded OBS I420 chroma planes");
		const uint8_t u = frame->data[1][size_t(frame->linesize[1]) * 5 + 5];
		const uint8_t v = frame->data[2][size_t(frame->linesize[2]) * 5 + 5];
		require(u >= 82 && u <= 98, "Decoded OBS I420 U chroma");
		require(v >= 172 && v <= 188, "Decoded OBS I420 V chroma");
	}
}

static void drain_destruction()
{
	// No audio is initialized by this video-only probe, so use explicit task barriers.
	obs_queue_task(OBS_TASK_GRAPHICS, [](void *) {}, nullptr, true);
	obs_queue_task(OBS_TASK_DESTROY, [](void *) {}, nullptr, true);
}

static uint64_t fingerprint(obs_source_t *source, unsigned delay_ms = 100)
{
    os_sleep_ms(delay_ms); // Async upload/timing now requires OBS video ticks.
	obs_enter_graphics();
	auto *target = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
	auto *stage = gs_stagesurface_create(640, 360, GS_RGBA);
	uint64_t hash = 1469598103934665603ULL;
	bool mapped = false;
	if (target && stage && gs_texrender_begin(target, 640, 360)) {
		vec4 clear;
		vec4_zero(&clear);
		gs_clear(GS_CLEAR_COLOR, &clear, 0.0f, 0);
		gs_ortho(0.0f, float(obs_source_get_width(source)), 0.0f, float(obs_source_get_height(source)), -100.0f,
			 100.0f);
		obs_source_video_render(source);
		gs_texrender_end(target);
		gs_stage_texture(stage, gs_texrender_get_texture(target));
		uint8_t *bytes = nullptr;
		uint32_t stride = 0;
		mapped = gs_stagesurface_map(stage, &bytes, &stride);
		if (mapped) {
			// Exclude the animated marker, but include diagnostic text and pattern.
			for (uint32_t y = 0; y < 320; ++y)
				for (uint32_t x = 0; x < 640 * 4; ++x) {
					hash ^= bytes[y * stride + x];
					hash *= 1099511628211ULL;
				}
			gs_stagesurface_unmap(stage);
		}
	}
	gs_stagesurface_destroy(stage);
	gs_texrender_destroy(target);
	obs_leave_graphics();
	require(mapped, "GPU readback failed");
	return hash;
}

int main(int argc, char **argv)
{
	if (argc != 3 && argc != 4 && !(argc == 5 && std::string(argv[3]) == "--video-4cam") &&
	    !(argc == 6 && std::string(argv[3]) == "--zoom")) {
		std::fprintf(
			stderr,
			"Usage: camsure-lifecycle-test plugin.dll plugin-data-directory\nRun from OBS bin/64bit with that directory on PATH.\n");
		return 2;
	}
	bool started = false;
	std::array<obs_source_t *, 4> sources{};
	obs_source_t *duplicate = nullptr;
	obs_source_t *feed0 = nullptr, *feed1 = nullptr;
	obs_data_array_t *saved = nullptr;
	try {
#ifdef CAMSURE_CAMERA_DOCK
		// OBS preloads these libraries in the desktop app. Load them from the
		// same OBS runtime when this standalone executable opens the plugin.
		const auto obs_bin = std::filesystem::current_path();
		for (const auto *library : {L"Qt6Widgets.dll", L"obs-frontend-api.dll"}) {
			require(LoadLibraryExW((obs_bin / library).c_str(), nullptr,
					       LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS) != nullptr,
				"Could not load the OBS frontend runtime. Run from OBS bin/64bit.");
		}
#endif
		started = obs_startup("en-US", nullptr, nullptr);
		require(started, "obs_startup failed");
        const bool hot_audio = argc == 4 && std::string(argv[3]) == "--video-audio-hot";
        const bool test_audio = hot_audio || (argc == 4 && std::string(argv[3]) == "--video-audio");
        AudioProbe audio_probe, isolated_audio_probe, feed0_probe, feed1_probe;
        if (test_audio) {
            obs_audio_info audio{}; audio.samples_per_sec = 48000; audio.speakers = SPEAKERS_STEREO;
            require(obs_reset_audio(&audio), "OBS audio initialization failed");
        }
		obs_video_info video{};
		const auto graphics_path = (std::filesystem::current_path() / "libobs-d3d11.dll").u8string();
		video.graphics_module = graphics_path.c_str();
		video.fps_num = 60;
		video.fps_den = 1;
		video.base_width = video.output_width = 1920;
		video.base_height = video.output_height = 1080;
		video.output_format = VIDEO_FORMAT_RGBA;
		video.colorspace = VIDEO_CS_709;
		video.range = VIDEO_RANGE_FULL;
		video.scale_type = OBS_SCALE_BILINEAR;
		require(obs_reset_video(&video) == OBS_VIDEO_SUCCESS, "D3D11 video initialization failed");
		obs_module_t *module = nullptr;
		require(obs_open_module(&module, argv[1], argv[2]) == MODULE_SUCCESS, "Plugin load failed");
        require(obs_init_module(module), "Plugin initialization failed");
        if (argc == 4 && std::string(argv[3]) == "--wireless-feedback") {
            sources[0] = obs_source_create("camsure_camera", "Feedback probe", nullptr, nullptr);
            require(sources[0] != nullptr, "Feedback source create");
            auto wait_state = [&](const char *expected) {
                for (unsigned i = 0; i < 480; ++i) {
                    auto *props = obs_source_properties(sources[0]);
                    const std::string status = obs_property_description(obs_properties_get(props, "receiver_status"));
                    obs_properties_destroy(props);
                    if (status.find(expected) != std::string::npos) return;
                    os_sleep_ms(50);
                }
                throw std::runtime_error(std::string("Wireless feedback timeout: ") + expected);
            };
            wait_state("camera video received by OBS");
            wait_state("restarting the receiver");
            wait_state("camera video received by OBS");
            os_sleep_ms(10'000); // Allow the sender to verify a second epoch before clicking Stop.
            auto *props = obs_source_properties(sources[0]);
            obs_property_button_clicked(obs_properties_get(props, "stop_receiver"), sources[0]);
            obs_properties_destroy(props);
            wait_state("Stopped");
            os_sleep_ms(1200);
            wait_state("Stopped");
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            std::puts("PASS: managed OBS source received video, recovered its exited helper, and honored explicit Stop.");
            obs_shutdown(); return 0;
        }
        if (argc == 4 && std::string(argv[3]) == "--wireless-auto") {
            auto state = [](obs_source_t *source) {
                auto *props = obs_source_properties(source);
                std::string result = obs_property_description(obs_properties_get(props, "receiver_status"));
                obs_properties_destroy(props); return result;
            };
            auto wait_state = [&](obs_source_t *source, const char *expected) {
                for (unsigned i = 0; i < 180; ++i) {
                    if (state(source).find(expected) != std::string::npos) return;
                    os_sleep_ms(50);
                }
                throw std::runtime_error("Automatic source timeout: " + state(source));
            };
            auto click = [](obs_source_t *source, const char *button) {
                auto *props = obs_source_properties(source);
                obs_property_button_clicked(obs_properties_get(props, button), source);
                obs_properties_destroy(props);
            };
            auto pipe = [](obs_source_t *source) {
                auto *settings = obs_source_get_settings(source);
                std::string value = obs_data_get_string(settings, "au_pipe"); obs_data_release(settings); return value;
            };
            sources[0] = obs_source_create("camsure_camera", "Cam A", nullptr, nullptr);
            sources[1] = obs_source_create("camsure_camera", "Cam B", nullptr, nullptr);
            auto *legacy_settings = obs_data_create();
            obs_data_set_bool(legacy_settings, "live_video", true);
            obs_data_set_string(legacy_settings, "au_pipe", "camsure-legacy-external");
            auto *legacy = obs_source_create("camsure_camera", "Legacy external", legacy_settings, nullptr);
            obs_data_release(legacy_settings);
            legacy_settings = obs_source_get_settings(legacy);
            require(!obs_data_get_bool(legacy_settings, "managed_receiver"), "Implicit legacy external source stays unmanaged");
            require(std::string(obs_data_get_string(legacy_settings, "au_pipe")) == "camsure-legacy-external", "Legacy pipe preserved");
            obs_data_release(legacy_settings); obs_source_release(legacy); drain_destruction();
            for (unsigned i = 0; i < 2; ++i) {
                require(sources[i] != nullptr, "Automatic source create");
                wait_state(sources[i], i ? "select Cam B" : "select Cam A");
                auto *props = obs_source_properties(sources[i]);
                auto *settings = obs_source_get_settings(sources[i]);
                obs_properties_apply_settings(props, settings);
                require(!*obs_data_get_string(settings, "pc_adapter"), "Automatic source needs no saved adapter");
                require(!obs_property_visible(obs_properties_get(props, "pc_adapter")) &&
                    !obs_property_visible(obs_properties_get(props, "media_port")), "Automatic setup hides adapter/port");
                obs_data_release(settings); obs_properties_destroy(props);
            }
            const auto first = pipe(sources[0]), second = pipe(sources[1]);
            require(first != second, "Automatic source pipe isolation");
            duplicate = obs_source_duplicate(sources[0], "Cam A copy", false);
            wait_state(duplicate, "select Cam A copy");
            require(pipe(duplicate) != first && pipe(duplicate) != second, "Automatic duplicate gets own UUID");
            obs_source_release(duplicate); duplicate = nullptr; drain_destruction();
            click(sources[0], "stop_receiver"); wait_state(sources[0], "Stopped");
            os_sleep_ms(500);
            require(state(sources[0]).find("Stopped") != std::string::npos, "Explicit Stop stays stopped");
            require(state(sources[1]).find("select Cam B") != std::string::npos, "A Stop preserves B");
            obs_source_set_name(sources[0], "Pulpit");
            click(sources[0], "start_receiver"); wait_state(sources[0], "select Pulpit");
            require(pipe(sources[0]) == first, "Rename preserves assignment UUID");
            auto *saved = obs_save_source(sources[0]);
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            sources[0] = obs_load_source(saved); obs_data_release(saved);
            wait_state(sources[0], "select Pulpit");
            require(pipe(sources[0]) == first, "Saved slot automatically restarts with same identity");
            for (auto *&source : sources) { if (source) obs_source_release(source); source = nullptr; }
            drain_destruction();
            std::puts("PASS: automatic named wireless sources without adapters/ports, concurrent receivers, hidden Advanced fields, duplicate identity, explicit Stop, rename/restart, save/load autostart and cleanup. Host only.");
            obs_shutdown(); return 0;
        }
        if (argc == 6 && std::string(argv[3]) == "--zoom") {
            for (unsigned i = 0; i < 2; ++i) {
                auto *settings = obs_data_create();
            obs_data_set_bool(settings, "managed_receiver", false);
                obs_data_set_bool(settings, "live_video", true);
                obs_data_set_string(settings, "au_pipe", argv[4 + i]);
                obs_data_set_double(settings, "zoom_ratio", 7.0); // scene value must never replay
                sources[i] = obs_source_create("camsure_camera", i ? "Zoom B" : "Zoom A", settings, nullptr);
                obs_data_release(settings); require(sources[i] != nullptr, "Zoom source creation");
            }
            auto wait_zoom = [](obs_source_t *source, const char *text) {
                for (unsigned i = 0; i < 150; ++i) {
                    auto *props = obs_source_properties(source);
                    const auto *status = obs_property_description(obs_properties_get(props, "zoom_status"));
                    const bool ok = status && std::string(status).find(text) != std::string::npos;
                    obs_properties_destroy(props); if (ok) return;
                    os_sleep_ms(20);
                }
                throw std::runtime_error("Zoom status timeout");
            };
            wait_zoom(sources[0], "Phone requested 1.00x"); wait_zoom(sources[1], "Phone requested 1.00x");
            auto *props = obs_source_properties(sources[0]);
            auto *zoom = obs_properties_get(props, "zoom_ratio");
            require(obs_property_enabled(zoom) && obs_property_float_min(zoom) == .5 && obs_property_float_max(zoom) == 8,
                "Capability-derived OBS slider range");
            auto *settings = obs_source_get_settings(sources[0]);
            obs_properties_apply_settings(props, settings); // normal frontend initialization
            obs_data_set_double(settings, "zoom_ratio", 3.25);
            obs_property_modified(zoom, settings);
            obs_source_update(sources[0], settings); obs_data_release(settings); obs_properties_destroy(props);
            wait_zoom(sources[0], "camera request submitted 3.25x");
            wait_zoom(sources[1], "camera request submitted 1.00x");
            // Destroy A while B keeps its independent control pipe alive.
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            wait_zoom(sources[1], "camera request submitted 1.00x");
            obs_source_release(sources[1]); sources[1] = nullptr; drain_destruction();
            std::puts("PASS: real libobs capability-derived zoom slider, frontend initialization without scene replay, command ACK, two-source isolation and source destruction. Synthetic phones; physical Camera2/OBS framing untested.");
            obs_shutdown(); return 0;
        }
        if (argc == 4 && std::string(argv[3]) == "--managed-pair") {
            auto state = [](obs_source_t *source) {
                auto *props = obs_source_properties(source);
                const std::string result = obs_property_description(obs_properties_get(props, "receiver_status"));
                obs_properties_destroy(props); return result;
            };
            auto wait_state = [&](obs_source_t *source, const char *expected) {
                for (unsigned i = 0; i < 150; ++i) {
                    if (state(source).find(expected) != std::string::npos) return;
                    os_sleep_ms(50);
                }
                throw std::runtime_error("Pair source state timeout: " + state(source));
            };
            auto click = [](obs_source_t *source, const char *button) {
                auto *props = obs_source_properties(source);
                obs_property_button_clicked(obs_properties_get(props, button), source);
                obs_properties_destroy(props);
            };
            std::string adapter;
            for (unsigned i = 0; i < 2; ++i) {
                auto *settings = obs_data_create();
            obs_data_set_bool(settings, "managed_receiver", false);
                obs_data_set_bool(settings, "managed_receiver", true);
                obs_data_set_bool(settings, "wireless_auto", false);
                obs_data_set_int(settings, "media_port", 5021 + i);
                if (i) obs_data_set_string(settings, "pc_adapter", adapter.c_str());
                sources[i] = obs_source_create("camsure_camera", i ? "Receiver B" : "Receiver A", settings, nullptr);
                obs_data_release(settings); require(sources[i] != nullptr, "Pair source creation");
                if (!i) {
                    auto *props = obs_source_properties(sources[0]);
                    auto *list = obs_properties_get(props, "pc_adapter");
                    require(obs_property_list_item_count(list) > 1, "Pair adapter inventory");
                    adapter = obs_property_list_item_string(list, 1); obs_properties_destroy(props);
                    settings = obs_source_get_settings(sources[0]);
                    obs_data_set_string(settings, "pc_adapter", adapter.c_str());
                    obs_source_update(sources[0], settings); obs_data_release(settings);
                }
                os_sleep_ms(150); click(sources[i], "start_receiver"); wait_state(sources[i], "Waiting for phone");
            }
            auto pipe_name = [](obs_source_t *source) {
                auto *settings = obs_source_get_settings(source);
                std::string pipe = obs_data_get_string(settings, "au_pipe"); obs_data_release(settings); return pipe;
            };
            const auto first_pipe = pipe_name(sources[0]), second_pipe = pipe_name(sources[1]);
            require(first_pipe != second_pipe && first_pipe.rfind("camsure-auto-", 0) == 0, "Managed defaults must use separate saved pipes");
            click(sources[1], "stop_receiver"); wait_state(sources[1], "Stopped");
            require(state(sources[0]).find("Waiting for phone") != std::string::npos, "Stopping B must preserve A");
            click(sources[1], "start_receiver"); wait_state(sources[1], "Waiting for phone");
            require(pipe_name(sources[1]) == second_pipe, "B restart must retain its pipe identity");
            duplicate = obs_source_duplicate(sources[0], "Receiver duplicate", false);
            require(duplicate != nullptr, "Duplicate managed source");
            auto *settings = obs_source_get_settings(duplicate);
            obs_data_set_int(settings, "media_port", 5023); obs_source_update(duplicate, settings); obs_data_release(settings);
            os_sleep_ms(150); click(duplicate, "start_receiver"); wait_state(duplicate, "Waiting for phone");
            require(pipe_name(duplicate) != first_pipe && pipe_name(duplicate) != second_pipe, "Duplicate must get its own automatic pipe");
            obs_source_release(duplicate); duplicate = nullptr; drain_destruction();
            click(sources[0], "stop_receiver"); wait_state(sources[0], "Stopped");
            require(state(sources[1]).find("Waiting for phone") != std::string::npos, "Stopping A must preserve B");
            auto *saved = obs_save_source(sources[0]);
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            sources[0] = obs_load_source(saved); obs_data_release(saved);
            os_sleep_ms(150); click(sources[0], "start_receiver"); wait_state(sources[0], "Waiting for phone");
            require(pipe_name(sources[0]) == first_pipe, "Save/load must retain automatic pipe identity");
            for (unsigned i = 0; i < 2; ++i) { obs_source_release(sources[i]); sources[i] = nullptr; }
            drain_destruction();
            std::puts("PASS: concurrent managed receivers, automatic unique pipes, independent Stop/restart, duplicate isolation, saved identity and cleanup. Host-only; no two-phone video claim.");
            obs_shutdown(); return 0;
        }
        if (argc == 4 && std::string(argv[3]) == "--managed") {
            auto *settings = obs_data_create();
            obs_data_set_bool(settings, "managed_receiver", false);
            obs_data_set_bool(settings, "managed_receiver", true);
                obs_data_set_bool(settings, "wireless_auto", false);
            obs_data_set_string(settings, "au_pipe", "camsure-source-owner-test");
            obs_data_set_int(settings, "media_port", 5019);
            sources[0] = obs_source_create("camsure_camera", "Managed source probe", settings, nullptr);
            obs_data_release(settings);
            require(sources[0] != nullptr, "Managed source creation");
            auto *props = obs_source_properties(sources[0]);
            auto *adapters = obs_properties_get(props, "pc_adapter");
            require(obs_property_list_item_count(adapters) > 1, "Managed adapter inventory");
            const std::string key = obs_property_list_item_string(adapters, 1);
            settings = obs_source_get_settings(sources[0]);
            obs_data_set_string(settings, "pc_adapter", key.c_str());
            obs_source_update(sources[0], settings); obs_data_release(settings);
            obs_properties_destroy(props); os_sleep_ms(150);
            auto state = [&] {
                auto *p = obs_source_properties(sources[0]);
                const std::string text = obs_property_description(obs_properties_get(p, "receiver_status"));
                obs_properties_destroy(p); return text;
            };
            auto mic_state = [&] {
                auto *p = obs_source_properties(sources[0]);
                const std::string text = obs_property_description(obs_properties_get(p, "audio_status"));
                obs_properties_destroy(p); return text;
            };
            auto wait_state = [&](const char *expected) {
                for (unsigned i = 0; i < 150; ++i) {
                    if (state().find(expected) != std::string::npos) return;
                    os_sleep_ms(50);
                }
                throw std::runtime_error("Managed source state timeout: " + state());
            };
            for (unsigned cycle = 0; cycle < 3; ++cycle) {
                props = obs_source_properties(sources[0]);
                obs_property_button_clicked(obs_properties_get(props, "start_receiver"), sources[0]);
                obs_properties_destroy(props); wait_state("Waiting for phone");
                props = obs_source_properties(sources[0]);
                require(!obs_property_enabled(obs_properties_get(props, "pc_adapter")), "Connection changes locked while running");
                require(obs_property_enabled(obs_properties_get(props, "audio_enabled")), "Microphone remains configurable while managed receiver runs");
                require(mic_state() == "Microphone reception off", "Disabled microphone status");
                settings = obs_source_get_settings(sources[0]);
                obs_data_set_bool(settings, "audio_enabled", true); obs_source_update(sources[0], settings);
                obs_data_release(settings); os_sleep_ms(100);
                require(state().find("Waiting for phone") != std::string::npos, "Audio enable preserves running receiver");
                require(mic_state() == "Waiting for camera video", "Idle source names the missing video before microphone audio");
                settings = obs_source_get_settings(sources[0]);
                obs_data_set_bool(settings, "audio_enabled", false); obs_source_update(sources[0], settings);
                obs_data_release(settings); os_sleep_ms(100);
                obs_property_button_clicked(obs_properties_get(props, "stop_receiver"), sources[0]);
                obs_properties_destroy(props); wait_state("Stopped");
                props = obs_source_properties(sources[0]);
                require(obs_property_enabled(obs_properties_get(props, "pc_adapter")), "Connection changes unlocked after Stop");
                obs_properties_destroy(props);
            }
            settings = obs_source_get_settings(sources[0]);
            obs_data_set_string(settings, "connection_mode", "usb");
            props = obs_source_properties(sources[0]); obs_properties_apply_settings(props, settings);
            require(!obs_property_visible(obs_properties_get(props, "phone_ipv4")), "Automatic USB hides peer entry");
            require(!obs_property_visible(obs_properties_get(props, "media_port")), "Automatic USB hides media port");
            require(obs_property_visible(obs_properties_get(props, "usb_manual")), "USB offers Advanced setup");
            obs_data_set_bool(settings, "usb_manual", true); obs_properties_apply_settings(props, settings);
            require(obs_property_visible(obs_properties_get(props, "phone_ipv4")), "Advanced USB exposes manual peer");
            require(obs_property_visible(obs_properties_get(props, "media_port")), "Advanced USB exposes media port");
            obs_data_set_string(settings, "connection_mode", "lan"); obs_properties_apply_settings(props, settings);
            require(!obs_property_visible(obs_properties_get(props, "phone_ipv4")), "LAN hides USB peer field");
            obs_properties_destroy(props);
            require(std::string(obs_data_get_string(settings, "pc_adapter")) == key, "Exact adapter identity persists in OBS settings");
            auto *saved_source = obs_save_source(sources[0]);
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            sources[0] = obs_load_source(saved_source); obs_data_release(saved_source);
            obs_data_release(settings); os_sleep_ms(150); wait_state("Stopped");
            settings = obs_source_get_settings(sources[0]);
            require(std::string(obs_data_get_string(settings, "pc_adapter")) == key, "Adapter setting survives source save/load");
            obs_data_release(settings);
            props = obs_source_properties(sources[0]);
            obs_property_button_clicked(obs_properties_get(props, "start_receiver"), sources[0]);
            obs_properties_destroy(props); wait_state("Waiting for phone");
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            std::puts("PASS: managed OBS source adapter inventory, three Start/Stop cycles, field locks, USB/LAN visibility, saved settings, explicit restart after load and removal cleanup.");
            obs_shutdown(); return 0;
        }
        if (argc == 4 && (std::string(argv[3]) == "--video" || std::string(argv[3]) == "--video-4k" || test_audio)) {
            const bool uhd = std::string(argv[3]) == "--video-4k";
            auto *settings = obs_data_create();
            obs_data_set_bool(settings, "managed_receiver", false);
            obs_data_set_bool(settings, "live_video", true);
            obs_data_set_bool(settings, "audio_enabled", test_audio && !hot_audio);
            obs_data_set_string(settings, "au_pipe", "camsure-test-video");
            sources[0] = obs_source_create("camsure_camera", "Synthetic video probe", settings, nullptr);
            obs_data_release(settings);
            require(sources[0] != nullptr, "Video source creation");
            if (test_audio) obs_source_add_audio_capture_callback(sources[0], capture_audio, &audio_probe);
            if (test_audio) {
                settings = obs_data_create(); obs_data_set_bool(settings, "managed_receiver", false); obs_data_set_bool(settings, "live_video", true);
                obs_data_set_bool(settings, "audio_enabled", true);
                obs_data_set_string(settings, "au_pipe", "camsure-test-isolated-audio");
                sources[1] = obs_source_create("camsure_camera", "Isolated microphone source", settings, nullptr);
                obs_data_release(settings); require(sources[1] != nullptr, "Isolated audio source creation");
                obs_source_add_audio_capture_callback(sources[1], capture_audio, &isolated_audio_probe);

                settings = obs_data_create();
                obs_data_set_string(settings, "camera_uuid", obs_source_get_uuid(sources[0]));
                feed0 = obs_source_create("camsure_audio_feed", "Audio Feed Cam 0", settings, nullptr);
                obs_data_release(settings);
                require(feed0 != nullptr, "Audio feed 0 creation");
                require(obs_source_get_output_flags(feed0) == OBS_SOURCE_AUDIO, "Audio feed must be audio-only");
                require(obs_source_get_width(feed0) == 0 && obs_source_get_height(feed0) == 0, "Audio feed must have zero video dimensions");
                {
                    auto *feed_props = obs_source_properties(feed0);
                    auto *cam_list = obs_properties_get(feed_props, "camera_uuid");
                    require(cam_list != nullptr && obs_property_list_item_count(cam_list) >= 3, "Audio feed properties list available cameras");
                    obs_properties_destroy(feed_props);
                }
                obs_source_add_audio_capture_callback(feed0, capture_audio, &feed0_probe);

                settings = obs_data_create();
                obs_data_set_string(settings, "camera_uuid", obs_source_get_uuid(sources[1]));
                feed1 = obs_source_create("camsure_audio_feed", "Audio Feed Cam 1", settings, nullptr);
                obs_data_release(settings);
                require(feed1 != nullptr, "Audio feed 1 creation");
                obs_source_add_audio_capture_callback(feed1, capture_audio, &feed1_probe);
            }
            const uint64_t blank = fingerprint(sources[0]);
            uint64_t last_pts = 0; unsigned frames = 0, empty_after_video = 0;
            bool rendered_video = false;
            bool resumed = false;
            bool seen_nv12 = false;
            unsigned sync_samples = 0;
            unsigned hot_phase = 0, off_blocks = 0, off_frames = 0, resumed_blocks = 0;
            unsigned feed0_off_blocks = 0, feed0_resumed_blocks = 0;
            bool checked_feed_live_status = false;
            auto set_audio = [&](bool enabled) {
                auto *props = obs_source_properties(sources[0]);
                require(obs_property_enabled(obs_properties_get(props, "audio_enabled")), "Live microphone checkbox is enabled");
                obs_properties_destroy(props);
                auto *current = obs_source_get_settings(sources[0]);
                obs_data_set_bool(current, "audio_enabled", enabled);
                obs_source_update(sources[0], current); obs_data_release(current);
            };
            auto mic_state = [&] {
                auto *props = obs_source_properties(sources[0]);
                const std::string status = obs_property_description(obs_properties_get(props, "audio_status"));
                obs_properties_destroy(props); return status;
            };
            auto feed_state = [&](obs_source_t *feed) {
                auto *props = obs_source_properties(feed);
                const std::string status = obs_property_description(obs_properties_get(props, "audio_feed_status"));
                obs_properties_destroy(props); return status;
            };
            const uint64_t began = os_gettime_ns();
            while (os_gettime_ns() - began < 14'000'000'000ULL) {
                const auto elapsed = double(os_gettime_ns() - began) / 1e9;
                if (test_audio && !hot_audio && !checked_feed_live_status && audio_probe.blocks > 20) {
                    require(feed_state(feed0) == "Receiving audio from Synthetic video probe", "Audio feed live status mismatch");
                    checked_feed_live_status = true;
                }
                if (hot_audio) {
                    if (hot_phase == 0 && elapsed > 1.2) { require(audio_probe.blocks == 0 && feed0_probe.blocks == 0, "Disabled startup emits no microphone"); set_audio(true); ++hot_phase; }
                    else if (hot_phase == 1 && elapsed > 2.2) {
                        require(audio_probe.blocks > 20 && feed0_probe.blocks > 20, "Late audio enable receives microphone");
                        require(mic_state() == "Receiving audio", "Live microphone status follows submitted audio");
                        require(feed_state(feed0) == "Receiving audio from Synthetic video probe", "Audio feed status tracks live reception");
                        checked_feed_live_status = true;
                        set_audio(false); ++hot_phase;
                    }
                    else if (hot_phase == 2 && elapsed > 2.5) { off_blocks = audio_probe.blocks; feed0_off_blocks = feed0_probe.blocks; off_frames = frames; ++hot_phase; }
                    else if (hot_phase == 3 && elapsed > 2.9) {
                        require(audio_probe.blocks == off_blocks && feed0_probe.blocks == feed0_off_blocks, "Disabled reception emits no new audio after in-flight tail");
                        require(mic_state() == "Microphone reception off", "Microphone status clears after disabling reception");
                        require(frames > off_frames + 3, "Video continues while microphone is off");
                        resumed_blocks = audio_probe.blocks; feed0_resumed_blocks = feed0_probe.blocks; set_audio(true); ++hot_phase;
                    } else if (hot_phase == 4 && elapsed > 3.8) {
                        require(audio_probe.blocks > resumed_blocks + 10 && feed0_probe.blocks > feed0_resumed_blocks + 10, "Microphone resumes without restarting video"); ++hot_phase;
                    } else if (hot_phase == 5 && elapsed > 6.5) { set_audio(false); ++hot_phase; }
                    else if (hot_phase == 6 && elapsed > 6.8) { off_blocks = audio_probe.blocks; off_frames = frames; ++hot_phase; }
                    else if (hot_phase == 7 && elapsed > 7.2) {
                        require(audio_probe.blocks == off_blocks && frames > off_frames + 3, "Second microphone pause isolates video");
                        resumed_blocks = audio_probe.blocks; set_audio(true); ++hot_phase;
                    } else if (hot_phase == 8 && elapsed > 8.2) {
                        require(audio_probe.blocks > resumed_blocks + 10, "Second microphone resume"); ++hot_phase;
                    }
                }
                auto *frame = obs_source_get_frame(sources[0]);
                if (frame) {
                    if (empty_after_video) resumed = true;
                    verify_obs_frame_pixels(frame, uhd ? 3840u : 1920u, uhd ? 2160u : 1080u);
                    if (frame->format == VIDEO_FORMAT_NV12) seen_nv12 = true;
                    if (frame->timestamp != last_pts) {
                        if (hot_audio && last_pts && elapsed < 4.0) require(frame->timestamp > last_pts, "Microphone toggle preserves monotonic video clock");
                        last_pts = frame->timestamp; ++frames;
                    }
                    const auto audio_timestamp = audio_probe.timestamp.load();
                    const auto timestamp_distance = audio_timestamp > frame->timestamp ? audio_timestamp - frame->timestamp : frame->timestamp - audio_timestamp;
                    if (test_audio && audio_timestamp && timestamp_distance < 120000000ULL) ++sync_samples;
                    obs_source_release_frame(sources[0], frame);
                    if (!rendered_video) {
                        // get_frame consumes libobs's current frame. Let subsequent
                        // ticks upload a new frame before testing actual GPU pixels.
                        for (unsigned attempt = 0; attempt < 80 && !rendered_video; ++attempt) {
                            rendered_video = fingerprint(sources[0], 0) != blank;
                            os_sleep_ms(5);
                        }
                        require(rendered_video, "Decoded GPU render/readback must differ from blank");
                    }
                } else if (frames && obs_source_get_width(sources[0]) == 0) ++empty_after_video;
                os_sleep_ms(16);
            }
            require(frames >= 100, "Too few actual decoded frames reached OBS");
            require(empty_after_video > 0, "Stopped stream did not clear OBS output");
            require(resumed, "Video did not resume after stop");
            if (hot_audio) {
                require(hot_phase == 9, "All live audio transitions completed");
                for (unsigned i = 0; i < 20; ++i) { set_audio((i & 1) == 0); os_sleep_ms(20); }
                std::puts("PASS: disabled startup, late enable, two audio pause/resume cycles, silent off intervals, continuous monotonic video and rapid toggles.");
            }
            if (test_audio) {
                require(checked_feed_live_status, "Audio feed live status was not observed");
                require(audio_probe.blocks > 300 && audio_probe.tone > 200 && audio_probe.silence > 20, "Audio PCM/mute output missing");
                require(feed0_probe.blocks > 300 && feed0_probe.tone > 200 && feed0_probe.silence > 20, "Audio feed mirrored PCM/mute output missing");
                require(feed1_probe.blocks == 0, "Audio leaked into an unrelated audio feed");
                require(sync_samples > 50, "Too few audio/video timestamps share the playback timeline");
                // Hot toggles intentionally reset the audio converter before its
                // slow rate estimator settles. The uninterrupted A/V run owns
                // drift qualification; both runs still require shared timestamps.
                if (!hot_audio) require(audio_probe.adjusted > 1, "Capture sample-clock drift was not corrected");
                require(isolated_audio_probe.blocks == 0, "Audio leaked into an unrelated source");
                std::printf("PASS: OBS captured audio blocks=%u tone=%u silence=%u drift-adjusted=%u shared-timeline-samples=%u isolated-source-blocks=%u feed-blocks=%u feed-isolated-blocks=%u\n",
                    audio_probe.blocks.load(), audio_probe.tone.load(), audio_probe.silence.load(), audio_probe.adjusted.load(),
                    sync_samples, isolated_audio_probe.blocks.load(), feed0_probe.blocks.load(), feed1_probe.blocks.load());
                obs_source_remove_audio_capture_callback(feed0, capture_audio, &feed0_probe);
                obs_source_remove_audio_capture_callback(feed1, capture_audio, &feed1_probe);
                obs_source_release(feed0); feed0 = nullptr; drain_destruction();
                settings = obs_data_create();
                obs_data_set_string(settings, "camera_uuid", "");
                feed0 = obs_source_create("camsure_audio_feed", "Audio Feed Retarget", settings, nullptr);
                require(feed0 != nullptr, "Audio feed recreate failed");
                obs_data_set_string(settings, "camera_uuid", obs_source_get_uuid(sources[0]));
                obs_source_update(feed0, settings);
                obs_data_release(settings);
                obs_source_release(feed0); feed0 = nullptr;
                obs_source_release(feed1); feed1 = nullptr; drain_destruction();
                obs_source_remove_audio_capture_callback(sources[0], capture_audio, &audio_probe);
                obs_source_remove_audio_capture_callback(sources[1], capture_audio, &isolated_audio_probe);
                obs_source_release(sources[1]); sources[1] = nullptr; drain_destruction();
            }
            obs_source_release(sources[0]); sources[0] = nullptr; drain_destruction();
            for (unsigned i = 0; i < 10; ++i) {
                settings = obs_data_create(); obs_data_set_bool(settings, "managed_receiver", false); obs_data_set_bool(settings, "live_video", true);
                obs_data_set_bool(settings, "audio_enabled", test_audio);
                obs_data_set_string(settings, "au_pipe", "camsure-test-idle");
                auto *idle = obs_source_create("camsure_camera", "Idle video", settings, nullptr);
                obs_data_release(settings); os_sleep_ms(25);
                if (hot_audio && !(i & 1)) {
                    settings = obs_source_get_settings(idle); obs_data_set_bool(settings, "audio_enabled", false);
                    obs_source_update(idle, settings); obs_data_release(settings); os_sleep_ms(50);
                }
                HANDLE partial = INVALID_HANDLE_VALUE;
                HANDLE partial_audio = INVALID_HANDLE_VALUE;
                if (i & 1) {
                    partial = CreateFileA("\\\\.\\pipe\\camsure-test-idle", GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
                    require(partial != INVALID_HANDLE_VALUE, "Partial reader test pipe connection");
                    DWORD written = 0; const char header[] = "CSAU";
                    require(WriteFile(partial, header, 4, &written, nullptr) != FALSE, "Partial header write");
                    os_sleep_ms(25);
                    if (test_audio) {
                        partial_audio = CreateFileA("\\\\.\\pipe\\camsure-test-idle-audio", GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
                        require(partial_audio != INVALID_HANDLE_VALUE, "Partial audio pipe connection");
                        const char pcm_header[] = "CSAP";
                        require(WriteFile(partial_audio, pcm_header, 4, &written, nullptr) != FALSE, "Partial audio header write");
                        os_sleep_ms(25);
                    }
                }
                obs_source_release(idle); drain_destruction();
                if (partial != INVALID_HANDLE_VALUE) CloseHandle(partial);
                if (partial_audio != INVALID_HANDLE_VALUE) CloseHandle(partial_audio);
            }
            std::printf("PASS: synthetic RTP -> AU pipe -> native decoder -> OBS %s/GPU, %u distinct frames; stop cleared output, restart, idle/partial-read removal x10, shutdown\n", seen_nv12 ? "NV12" : "I420", frames);
            obs_shutdown(); return 0;
        }
        if (argc == 5 && std::string(argv[3]) == "--video-4cam") {
            struct AuRecord { uint32_t flags = 0; int64_t pts = 0; std::vector<uint8_t> cfg, ann; };
            std::ifstream in(argv[4], std::ios::binary);
            require(in.good(), "Could not open 4cam fixture file");
            std::vector<AuRecord> records;
            while (in.peek() != std::char_traits<char>::eof()) {
                uint8_t hdr[48]{};
                if (!in.read(reinterpret_cast<char *>(hdr), sizeof(hdr))) break;
                uint32_t magic = 0, ver = 0, sz = 0, cfg_sz = 0, flags = 0;
                int64_t pts = 0;
                std::memcpy(&magic, hdr + 0, 4); std::memcpy(&ver, hdr + 4, 4);
                std::memcpy(&sz, hdr + 8, 4); std::memcpy(&cfg_sz, hdr + 12, 4);
                std::memcpy(&flags, hdr + 16, 4); std::memcpy(&pts, hdr + 32, 8);
                require(magic == 0x55415343u && ver == 1 && sz > 0 && sz <= 2 * 1024 * 1024 && cfg_sz <= 65536, "Invalid 4cam fixture record");
                AuRecord rec; rec.flags = flags; rec.pts = pts;
                rec.cfg.resize(cfg_sz); rec.ann.resize(sz);
                require(in.read(reinterpret_cast<char *>(rec.cfg.data()), static_cast<std::streamsize>(cfg_sz)) &&
                        in.read(reinterpret_cast<char *>(rec.ann.data()), static_cast<std::streamsize>(sz)), "Truncated 4cam fixture");
                records.push_back(std::move(rec));
            }
            require(records.size() >= 30, "Fixture has too few AUs for 4cam test");
            for (size_t i = 0; i < 4; ++i) {
                auto *settings = obs_data_create();
                obs_data_set_bool(settings, "managed_receiver", false);
                obs_data_set_bool(settings, "live_video", true);
                obs_data_set_bool(settings, "audio_enabled", false);
                obs_data_set_string(settings, "au_pipe", ("camsure-4cam-" + std::to_string(i)).c_str());
                sources[i] = obs_source_create("camsure_camera", ("Cam4-" + std::to_string(i)).c_str(), settings, nullptr);
                obs_data_release(settings);
                require(sources[i] != nullptr, "4cam source creation failed");
            }
            auto write_all = [](HANDLE pipe, const void *data, size_t size) {
                const auto *p = static_cast<const uint8_t *>(data);
                size_t sent = 0;
                while (sent < size) {
                    DWORD chunk = 0;
                    if (!WriteFile(pipe, p + sent, static_cast<DWORD>(size - sent), &chunk, nullptr) || chunk == 0) return false;
                    sent += chunk;
                }
                return true;
            };
            std::array<std::string, 4> feeder_errors;
            std::vector<std::thread> feeders;
            for (size_t i = 0; i < 4; ++i) {
                feeders.emplace_back([&, i] {
                    try {
                        HANDLE pipe = INVALID_HANDLE_VALUE;
                        const std::string pipe_path = "\\\\.\\pipe\\camsure-4cam-" + std::to_string(i);
                        for (int attempt = 0; attempt < 250; ++attempt) {
                            pipe = CreateFileA(pipe_path.c_str(), GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
                            if (pipe != INVALID_HANDLE_VALUE) break;
                            os_sleep_ms(10);
                        }
                        if (pipe == INVALID_HANDLE_VALUE) throw std::runtime_error("4cam pipe connect timeout");
                        for (unsigned pass = 0; pass < 3; ++pass) {
                            const uint64_t sid = 100 + i * 10 + pass;
                            for (size_t idx = 0; idx < records.size(); ++idx) {
                                const auto &rec = records[idx];
                                LARGE_INTEGER now{}; QueryPerformanceCounter(&now);
                                uint8_t hdr[48]{};
                                const uint32_t magic = 0x55415343u, ver = 1, sz = static_cast<uint32_t>(rec.ann.size()), cfg_sz = static_cast<uint32_t>(rec.cfg.size());
                                const uint32_t fl = (rec.flags & 1u) | (idx == 0 ? 2u : 0u);
                                const int64_t pts = rec.pts + static_cast<int64_t>(pass) * 2'000'000;
                                const int64_t qpc_val = now.QuadPart;
                                std::memcpy(hdr + 0, &magic, 4); std::memcpy(hdr + 4, &ver, 4);
                                std::memcpy(hdr + 8, &sz, 4); std::memcpy(hdr + 12, &cfg_sz, 4);
                                std::memcpy(hdr + 16, &fl, 4);
                                std::memcpy(hdr + 24, &sid, 8); std::memcpy(hdr + 32, &pts, 8); std::memcpy(hdr + 40, &qpc_val, 8);
                                if (!write_all(pipe, hdr, sizeof(hdr)) ||
                                    !write_all(pipe, rec.cfg.data(), rec.cfg.size()) ||
                                    !write_all(pipe, rec.ann.data(), rec.ann.size())) {
                                    CloseHandle(pipe);
                                    throw std::runtime_error("4cam pipe write failed");
                                }
                                os_sleep_ms(12);
                            }
                        }
                        CloseHandle(pipe);
                    } catch (const std::exception &err) {
                        feeder_errors[i] = err.what();
                    }
                });
            }
            std::array<unsigned, 4> counts{};
            std::array<uint64_t, 4> last_ts{};
            bool saw_nv12 = false;
            const auto start_4cam = GetTickCount64();
            while (GetTickCount64() - start_4cam < 15000) {
                bool got_any = false;
                for (size_t i = 0; i < 4; ++i) {
                    if (auto *frame = obs_source_get_frame(sources[i])) {
                        got_any = true;
                        verify_obs_frame_pixels(frame, 1920u, 1080u);
                        if (frame->format == VIDEO_FORMAT_NV12) saw_nv12 = true;
                        if (frame->timestamp != last_ts[i]) { last_ts[i] = frame->timestamp; ++counts[i]; }
                        obs_source_release_frame(sources[i], frame);
                    }
                }
                if (counts[0] >= 40 && counts[1] >= 40 && counts[2] >= 40 && counts[3] >= 40) break;
                if (!got_any) os_sleep_ms(5);
            }
            for (auto &t : feeders) t.join();
            for (size_t i = 0; i < 4; ++i) {
                if (!feeder_errors[i].empty()) throw std::runtime_error("4cam feeder " + std::to_string(i) + ": " + feeder_errors[i]);
                if (counts[i] < 30) throw std::runtime_error("4cam source " + std::to_string(i) + " received only " + std::to_string(counts[i]) + " frames");
            }
            for (auto *&source : sources) { obs_source_release(source); source = nullptr; }
            drain_destruction();
            obs_shutdown(); started = false;
            std::printf("PASS: 4 concurrent 1080p live OBS sources (%s) frames=[%u,%u,%u,%u] and clean shutdown\n",
                saw_nv12 ? "NV12" : "I420", counts[0], counts[1], counts[2], counts[3]);
            return 0;
        }
		const char *names[] = {"Pulpit", "Wide", "Keyboard", "Drums"};
		for (size_t i = 0; i < sources.size(); ++i) {
			auto *settings = obs_data_create();
            obs_data_set_bool(settings, "managed_receiver", false);
			obs_data_set_string(settings, "friendly_name", names[i]);
			sources[i] = obs_source_create("camsure_camera", names[i], settings, nullptr);
			obs_data_release(settings);
			os_sleep_ms(100);
			require(sources[i] && obs_source_get_width(sources[i]) == 1920, "Source creation failed");
		}
		std::array<uint64_t, 4> before{};
		for (size_t i = 0; i < 4; ++i)
			before[i] = fingerprint(sources[i]);
		for (size_t i = 0; i < 4; ++i)
			for (size_t j = i + 1; j < 4; ++j)
				require(before[i] != before[j], "Instances rendered identical diagnostics");
		auto *edit = obs_data_create();
		obs_data_set_string(edit, "friendly_name", "Wide Changed");
		obs_source_update(sources[1], edit);
		obs_data_release(edit);
		os_sleep_ms(150); // OBS applies video-source updates on its video tick.
		require(fingerprint(sources[1]) != before[1], "CAM 2 name did not reach rendered output");
		const auto edited_wide = fingerprint(sources[1]);
		for (size_t i : {size_t(0), size_t(2), size_t(3)})
			require(fingerprint(sources[i]) == before[i], "CAM 2 update changed another source");
		edit = obs_data_create();
		obs_data_set_int(edit, "resolution", 720);
		obs_data_set_int(edit, "fps", 60);
		obs_data_set_int(edit, "pattern", 1);
		obs_source_update(sources[2], edit);
		obs_data_release(edit);
		os_sleep_ms(150);
		require(obs_source_get_width(sources[2]) == 1280 && obs_source_get_height(sources[2]) == 720,
			"CAM 3 resolution failed");
		require(fingerprint(sources[2]) != before[2], "CAM 3 output unchanged");
		require(fingerprint(sources[0]) == before[0] && fingerprint(sources[3]) == before[3],
			"CAM 3 update leaked");
		require(fingerprint(sources[1]) == edited_wide, "CAM 3 update changed CAM 2");
		const auto edited_keys = fingerprint(sources[2]);
		duplicate = obs_source_duplicate(sources[0], "Pulpit Copy", false);
		require(duplicate && fingerprint(duplicate) != before[0],
			"Duplicate did not get independent runtime ID");
		edit = obs_data_create();
		obs_data_set_string(edit, "friendly_name", "Copy Changed");
		obs_source_update(duplicate, edit);
		obs_data_release(edit);
		os_sleep_ms(150);
		require(fingerprint(sources[0]) == before[0], "Duplicate shares mutable state");
		obs_source_set_name(sources[0], "CAM 1 Renamed");
		require(fingerprint(sources[0]) == before[0], "OBS rename mutated diagnostic settings");
		obs_source_set_enabled(sources[3], false);
		obs_source_set_enabled(sources[3], true);
		require(fingerprint(sources[3]) == before[3], "Enable cycle changed source");
		obs_source_release(duplicate);
		duplicate = nullptr;
		obs_source_release(sources[1]);
		sources[1] = nullptr;
		drain_destruction();
		require(fingerprint(sources[0]) == before[0] && fingerprint(sources[3]) == before[3],
			"Delete CAM 2 disrupted survivors");
		require(fingerprint(sources[2]) == edited_keys, "Delete CAM 2 disrupted CAM 3");
		auto *diagnostic_settings = obs_data_create();
        obs_data_set_bool(diagnostic_settings, "managed_receiver", false);
        sources[1] = obs_source_create("camsure_camera", "Wide Again", diagnostic_settings, nullptr);
        obs_data_release(diagnostic_settings);
		require(sources[1] && fingerprint(sources[1]) != before[1], "CAM 2 recreation failed");
		saved = obs_data_array_create();
		for (auto *source : sources) {
			auto *data = obs_save_source(source);
			obs_data_array_push_back(saved, data);
			obs_data_release(data);
		}
		for (auto *&source : sources) {
			obs_source_release(source);
			source = nullptr;
		}
		drain_destruction();
		for (size_t i = 0; i < 4; ++i) {
			auto *data = obs_data_array_item(saved, i);
			sources[i] = obs_load_source(data);
			obs_data_release(data);
			os_sleep_ms(100);
			require(sources[i] && obs_source_get_width(sources[i]) == (i == 2 ? 1280u : 1920u),
				"Saved source dimensions did not restore");
			auto *settings = obs_source_get_settings(sources[i]);
			require(std::string(obs_data_get_string(settings, "friendly_name")) ==
					(i == 1 ? "Camera" : names[i]),
				"Saved friendly name did not restore");
			if (i == 2)
				require(obs_data_get_int(settings, "fps") == 60 &&
						obs_data_get_int(settings, "pattern") == 1,
					"Saved properties did not restore");
			obs_data_release(settings);
			fingerprint(sources[i]);
		}
		obs_data_array_release(saved);
		saved = nullptr;
		for (auto *&source : sources) {
			obs_source_release(source);
			source = nullptr;
		}
		drain_destruction();
		obs_shutdown();
		started = false;
		std::puts(
			"PASS: four native D3D11 sources, independent edits/readbacks, duplicate, rename, enable, delete/recreate, save/load, shutdown.");
		return 0;
	} catch (const std::exception &error) {
		std::fprintf(stderr, "FAIL: %s\n", error.what());
		obs_source_release(duplicate);
		obs_source_release(feed0);
		obs_source_release(feed1);
		for (auto *source : sources)
			obs_source_release(source);
		obs_data_array_release(saved);
		if (started) {
			obs_shutdown();
		}
		return 1;
	}
}
