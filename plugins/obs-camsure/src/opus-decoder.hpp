// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace camsure {

class OpusAudioDecoder {
public:
	OpusAudioDecoder();
	~OpusAudioDecoder();
	OpusAudioDecoder(const OpusAudioDecoder &) = delete;
	OpusAudioDecoder &operator=(const OpusAudioDecoder &) = delete;

	void reset();
	bool decode(const uint8_t *data, size_t size, uint8_t channels,
		std::array<std::vector<float>, 2> &planes, size_t expected_frames = 960);

private:
	bool open(uint8_t channels);
	struct Impl;
	Impl *impl = nullptr;
};

}
