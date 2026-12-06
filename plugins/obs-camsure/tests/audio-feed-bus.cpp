// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-feed-bus.hpp"

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <thread>
#include <vector>

namespace {

void require(bool condition, const char *message)
{
	if (!condition)
		throw std::runtime_error(message);
}

void test_isolation_and_fanout()
{
	camsure::AudioFeedBus bus;

	int count_a1 = 0;
	int count_a2 = 0;
	int count_b = 0;
	uint8_t last_channels_a1 = 0;
	uint32_t last_frames_a1 = 0;
	uint32_t last_rate_a1 = 0;
	uint64_t last_ts_a1 = 0;
	float last_left_a1 = 0.0f;
	float last_right_a1 = 0.0f;

	auto sub_a1 = bus.subscribe("cam-a", [&](const camsure::AudioFeedPacket &p) {
		++count_a1;
		last_channels_a1 = p.channels;
		last_frames_a1 = p.frames;
		last_rate_a1 = p.sample_rate;
		last_ts_a1 = p.timestamp_ns;
		last_left_a1 = p.planes[0] ? p.planes[0][0] : 0.0f;
		last_right_a1 = (p.channels == 2 && p.planes[1]) ? p.planes[1][0] : 0.0f;
	});
	auto sub_a2 = bus.subscribe("cam-a", [&](const camsure::AudioFeedPacket &) { ++count_a2; });
	auto sub_b = bus.subscribe("cam-b", [&](const camsure::AudioFeedPacket &) { ++count_b; });

	require(bus.subscriber_count("cam-a") == 2, "Expected two subscribers on cam-a");
	require(bus.subscriber_count("cam-b") == 1, "Expected one subscriber on cam-b");

	// Empty UUID or unsubscribed channel must be harmless no-ops.
	std::vector<float> mono(480, 0.25f);
	camsure::AudioFeedPacket mono_pkt{};
	mono_pkt.planes[0] = mono.data();
	mono_pkt.frames = 480;
	mono_pkt.sample_rate = 48000;
	mono_pkt.channels = 1;
	mono_pkt.timestamp_ns = 123456789ULL;

	bus.publish("", mono_pkt);
	bus.publish("cam-unknown", mono_pkt);
	require(count_a1 == 0 && count_a2 == 0 && count_b == 0, "Unexpected delivery on unsubscribed publish");

	bus.publish("cam-a", mono_pkt);
	require(count_a1 == 1 && count_a2 == 1 && count_b == 0, "Fan-out or isolation mismatch on mono publish");
	require(last_channels_a1 == 1 && last_frames_a1 == 480 && last_rate_a1 == 48000, "Mono metadata mismatch");
	require(last_ts_a1 == 123456789ULL && std::abs(last_left_a1 - 0.25f) < 1e-6f, "Mono sample mismatch");

	// Stereo planar publish.
	std::vector<float> left(960, 0.5f);
	std::vector<float> right(960, -0.75f);
	camsure::AudioFeedPacket stereo_pkt{};
	stereo_pkt.planes[0] = left.data();
	stereo_pkt.planes[1] = right.data();
	stereo_pkt.frames = 960;
	stereo_pkt.sample_rate = 48000;
	stereo_pkt.channels = 2;
	stereo_pkt.timestamp_ns = 987654321ULL;

	bus.publish("cam-a", stereo_pkt);
	require(count_a1 == 2 && count_a2 == 2 && count_b == 0, "Stereo fan-out mismatch");
	require(last_channels_a1 == 2 && last_frames_a1 == 960, "Stereo metadata mismatch");
	require(std::abs(last_left_a1 - 0.5f) < 1e-6f && std::abs(last_right_a1 + 0.75f) < 1e-6f,
		"Stereo sample mismatch");

	// Re-targeting and RAII unsubscribe.
	sub_a2.reset();
	require(bus.subscriber_count("cam-a") == 1, "Subscriber count did not decrement on reset");
	bus.publish("cam-a", mono_pkt);
	require(count_a1 == 3 && count_a2 == 2, "Unsubscribed callback still fired");

	sub_a1 = bus.subscribe("cam-b", [&](const camsure::AudioFeedPacket &) { ++count_a1; });
	require(bus.subscriber_count("cam-a") == 0, "cam-a channel should be cleaned up");
	require(bus.subscriber_count("cam-b") == 2, "cam-b should now have two subscribers");
	bus.publish("cam-b", mono_pkt);
	require(count_a1 == 4 && count_b == 1, "Re-targeted subscription failed");
}

void test_concurrent_publish_and_unsubscribe()
{
	camsure::AudioFeedBus bus;
	std::atomic<bool> stop{false};
	std::atomic<uint64_t> published{0};

	std::thread publisher([&] {
		std::vector<float> samples(480, 0.1f);
		camsure::AudioFeedPacket pkt{};
		pkt.planes[0] = samples.data();
		pkt.frames = 480;
		pkt.sample_rate = 48000;
		pkt.channels = 1;
		while (!stop.load(std::memory_order_relaxed)) {
			pkt.timestamp_ns = published.fetch_add(1, std::memory_order_relaxed) * 10'000'000ULL;
			bus.publish("cam-stress", pkt);
		}
	});

	std::vector<std::thread> subscribers;
	for (int t = 0; t < 4; ++t) {
		subscribers.emplace_back([&] {
			for (int iter = 0; iter < 400; ++iter) {
				std::atomic<bool> destroyed{false};
				std::atomic<bool> callback_after_reset{false};
				auto sub = bus.subscribe("cam-stress", [&](const camsure::AudioFeedPacket &) {
					if (destroyed.load(std::memory_order_acquire))
						callback_after_reset.store(true, std::memory_order_relaxed);
				});
				std::this_thread::yield();
				sub.reset();
				destroyed.store(true, std::memory_order_release);
				require(!callback_after_reset.load(std::memory_order_relaxed),
					"Callback executed after subscription reset returned");
			}
		});
	}

	for (auto &th : subscribers)
		th.join();
	stop.store(true, std::memory_order_relaxed);
	publisher.join();
	require(bus.subscriber_count("cam-stress") == 0, "Stress channel leak");
}

} // namespace

int main()
{
	try {
		test_isolation_and_fanout();
		test_concurrent_publish_and_unsubscribe();
		std::puts("PASS: AudioFeedBus isolation, mono/stereo fan-out, re-target, and concurrent unsubscribe.");
		return 0;
	} catch (const std::exception &err) {
		std::fprintf(stderr, "FAIL: %s\n", err.what());
		return 1;
	}
}
