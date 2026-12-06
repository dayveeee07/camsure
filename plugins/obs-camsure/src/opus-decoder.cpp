// SPDX-License-Identifier: GPL-2.0-or-later
#include "opus-decoder.hpp"

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/mem.h>
}

#include <algorithm>
#include <cstring>

namespace camsure {

struct OpusAudioDecoder::Impl {
	AVCodecContext *ctx = nullptr;
	AVPacket *packet = nullptr;
	AVFrame *frame = nullptr;
	uint8_t channels = 0;
};

OpusAudioDecoder::OpusAudioDecoder() : impl(new Impl{})
{
	impl->packet = av_packet_alloc();
	impl->frame = av_frame_alloc();
}

OpusAudioDecoder::~OpusAudioDecoder()
{
	reset();
	if (impl) {
		av_packet_free(&impl->packet);
		av_frame_free(&impl->frame);
		delete impl;
		impl = nullptr;
	}
}

void OpusAudioDecoder::reset()
{
	if (!impl) return;
	if (impl->ctx) avcodec_free_context(&impl->ctx);
	impl->channels = 0;
}

bool OpusAudioDecoder::open(uint8_t channels)
{
	reset();
	if (!impl || !impl->packet || !impl->frame || (channels != 1 && channels != 2)) return false;
	const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_OPUS);
	if (!codec) return false;
	AVCodecContext *ctx = avcodec_alloc_context3(codec);
	if (!ctx) return false;

	ctx->sample_rate = 48000;
	av_channel_layout_default(&ctx->ch_layout, channels);
	ctx->extradata_size = 19;
	ctx->extradata = static_cast<uint8_t *>(av_mallocz(19 + AV_INPUT_BUFFER_PADDING_SIZE));
	if (!ctx->extradata) {
		avcodec_free_context(&ctx);
		return false;
	}
	std::memcpy(ctx->extradata, "OpusHead", 8);
	ctx->extradata[8] = 1; // version
	ctx->extradata[9] = channels;
	// pre_skip = 0 (bytes 10..11) so packet 0 outputs full 960 frames
	ctx->extradata[12] = 0x80; // 48000 Hz little-endian = 0x0000BB80
	ctx->extradata[13] = 0xBB;

	if (avcodec_open2(ctx, codec, nullptr) < 0) {
		avcodec_free_context(&ctx);
		return false;
	}
	impl->ctx = ctx;
	impl->channels = channels;
	return true;
}

bool OpusAudioDecoder::decode(const uint8_t *data, size_t size, uint8_t channels,
	std::array<std::vector<float>, 2> &planes, size_t expected_frames)
{
	if (!data || !size || size > 4096 || (channels != 1 && channels != 2)) return false;
	if (!impl->ctx || impl->channels != channels) {
		if (!open(channels)) return false;
	}

	av_packet_unref(impl->packet);
	if (av_new_packet(impl->packet, static_cast<int>(size)) < 0) return false;
	std::memcpy(impl->packet->data, data, size);

	if (avcodec_send_packet(impl->ctx, impl->packet) < 0) {
		av_packet_unref(impl->packet);
		return false;
	}
	av_packet_unref(impl->packet);

	av_frame_unref(impl->frame);
	if (avcodec_receive_frame(impl->ctx, impl->frame) < 0) {
		return false;
	}

	const size_t n = std::min(expected_frames, size_t(std::max(0, impl->frame->nb_samples)));
	if (n == 0) {
		av_frame_unref(impl->frame);
		return false;
	}

	for (uint8_t ch = 0; ch < channels; ++ch) {
		planes[ch].assign(expected_frames, 0.0f);
		const uint8_t src_ch = ch < impl->frame->ch_layout.nb_channels ? ch : 0;
		switch (impl->frame->format) {
		case AV_SAMPLE_FMT_FLTP: {
			const auto *src = reinterpret_cast<const float *>(impl->frame->data[src_ch]);
			std::copy_n(src, n, planes[ch].data());
			break;
		}
		case AV_SAMPLE_FMT_FLT: {
			const auto *src = reinterpret_cast<const float *>(impl->frame->data[0]);
			const int stride = std::max(1, impl->frame->ch_layout.nb_channels);
			for (size_t i = 0; i < n; ++i) planes[ch][i] = src[i * size_t(stride) + src_ch];
			break;
		}
		case AV_SAMPLE_FMT_S16P: {
			const auto *src = reinterpret_cast<const int16_t *>(impl->frame->data[src_ch]);
			for (size_t i = 0; i < n; ++i) planes[ch][i] = float(src[i]) / 32768.0f;
			break;
		}
		case AV_SAMPLE_FMT_S16: {
			const auto *src = reinterpret_cast<const int16_t *>(impl->frame->data[0]);
			const int stride = std::max(1, impl->frame->ch_layout.nb_channels);
			for (size_t i = 0; i < n; ++i) planes[ch][i] = float(src[i * size_t(stride) + src_ch]) / 32768.0f;
			break;
		}
		default:
			av_frame_unref(impl->frame);
			return false;
		}
	}
	if (channels == 1) planes[1].clear();
	av_frame_unref(impl->frame);
	return true;
}

}
