// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace camsure {

struct AudioFeedPacket {
	const float *planes[2] = {nullptr, nullptr};
	uint32_t frames = 0;
	uint32_t sample_rate = 48000;
	uint8_t channels = 1;
	uint64_t timestamp_ns = 0;
};

using AudioFeedCallback = std::function<void(const AudioFeedPacket &)>;

namespace detail {
struct AudioFeedEntry {
	std::mutex invoke_mutex;
	bool active = true;
	AudioFeedCallback callback;
};

struct AudioFeedBusState {
	mutable std::mutex bus_mutex;
	std::unordered_map<std::string, std::vector<std::shared_ptr<AudioFeedEntry>>> channels;
};
} // namespace detail

class AudioFeedSubscription {
public:
	AudioFeedSubscription() = default;
	~AudioFeedSubscription() { reset(); }

	AudioFeedSubscription(const AudioFeedSubscription &) = delete;
	AudioFeedSubscription &operator=(const AudioFeedSubscription &) = delete;

	AudioFeedSubscription(AudioFeedSubscription &&other) noexcept
		: state_(std::move(other.state_)),
		  camera_uuid_(std::move(other.camera_uuid_)),
		  entry_(std::move(other.entry_))
	{
		other.state_.reset();
		other.camera_uuid_.clear();
		other.entry_.reset();
	}

	AudioFeedSubscription &operator=(AudioFeedSubscription &&other) noexcept
	{
		if (this != &other) {
			reset();
			state_ = std::move(other.state_);
			camera_uuid_ = std::move(other.camera_uuid_);
			entry_ = std::move(other.entry_);
			other.state_.reset();
			other.camera_uuid_.clear();
			other.entry_.reset();
		}
		return *this;
	}

	explicit operator bool() const noexcept { return entry_ != nullptr; }

	// Unsubscribes and blocks until any in-flight publish callback for this subscriber finishes.
	void reset()
	{
		if (entry_) {
			if (auto state = state_.lock()) {
				std::lock_guard<std::mutex> lock(state->bus_mutex);
				const auto it = state->channels.find(camera_uuid_);
				if (it != state->channels.end()) {
					auto &vec = it->second;
					vec.erase(std::remove(vec.begin(), vec.end(), entry_), vec.end());
					if (vec.empty())
						state->channels.erase(it);
				}
			}
			{
				std::lock_guard<std::mutex> lock(entry_->invoke_mutex);
				entry_->active = false;
				entry_->callback = nullptr;
			}
		}
		state_.reset();
		camera_uuid_.clear();
		entry_.reset();
	}

private:
	friend class AudioFeedBus;

	AudioFeedSubscription(std::weak_ptr<detail::AudioFeedBusState> state, std::string camera_uuid,
		std::shared_ptr<detail::AudioFeedEntry> entry)
		: state_(std::move(state)), camera_uuid_(std::move(camera_uuid)), entry_(std::move(entry))
	{
	}

	std::weak_ptr<detail::AudioFeedBusState> state_;
	std::string camera_uuid_;
	std::shared_ptr<detail::AudioFeedEntry> entry_;
};

class AudioFeedBus {
public:
	AudioFeedBus() = default;
	AudioFeedBus(const AudioFeedBus &) = delete;
	AudioFeedBus &operator=(const AudioFeedBus &) = delete;

	static AudioFeedBus &instance()
	{
		static AudioFeedBus bus;
		return bus;
	}

	AudioFeedSubscription subscribe(const std::string &camera_uuid, AudioFeedCallback callback)
	{
		if (camera_uuid.empty() || !callback)
			return {};
		auto entry = std::make_shared<detail::AudioFeedEntry>();
		entry->callback = std::move(callback);
		{
			std::lock_guard<std::mutex> lock(state_->bus_mutex);
			state_->channels[camera_uuid].push_back(entry);
		}
		return AudioFeedSubscription(state_, camera_uuid, std::move(entry));
	}

	void publish(const std::string &camera_uuid, const AudioFeedPacket &packet)
	{
		if (camera_uuid.empty())
			return;
		std::vector<std::shared_ptr<detail::AudioFeedEntry>> snapshot;
		{
			std::lock_guard<std::mutex> lock(state_->bus_mutex);
			if (state_->channels.empty())
				return;
			const auto it = state_->channels.find(camera_uuid);
			if (it == state_->channels.end() || it->second.empty())
				return;
			snapshot = it->second;
		}
		for (const auto &entry : snapshot) {
			std::lock_guard<std::mutex> lock(entry->invoke_mutex);
			if (entry->active && entry->callback)
				entry->callback(packet);
		}
	}

	size_t subscriber_count(const std::string &camera_uuid) const
	{
		if (camera_uuid.empty())
			return 0;
		std::lock_guard<std::mutex> lock(state_->bus_mutex);
		const auto it = state_->channels.find(camera_uuid);
		return it == state_->channels.end() ? 0 : it->second.size();
	}

private:
	std::shared_ptr<detail::AudioFeedBusState> state_ = std::make_shared<detail::AudioFeedBusState>();
};

} // namespace camsure
