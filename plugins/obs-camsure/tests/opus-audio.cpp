// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-converter.hpp"
#include "opus-decoder.hpp"

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/samplefmt.h>
}

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <vector>

static void require(bool ok, const char *why)
{
	if (!ok) throw std::runtime_error(why);
}

static std::vector<std::vector<uint8_t>> encode_opus_test_frames(
	int channels, int num_blocks, double freq_l, double freq_r, double sample_rate = 48000.0)
{
	const AVCodec *enc = avcodec_find_encoder(AV_CODEC_ID_OPUS);
	require(enc != nullptr, "FFmpeg Opus encoder unavailable");
	AVCodecContext *ctx = avcodec_alloc_context3(enc);
	require(ctx != nullptr, "Could not allocate Opus encoder context");
	ctx->sample_rate = 48000;
	av_channel_layout_default(&ctx->ch_layout, channels);
	ctx->bit_rate = channels == 2 ? 96000 : 64000;
	const enum AVSampleFormat *fmts = nullptr;
	int num_fmts = 0;
	if (avcodec_get_supported_config(ctx, enc, AV_CODEC_CONFIG_SAMPLE_FORMAT, 0,
			reinterpret_cast<const void **>(&fmts), &num_fmts) >= 0 && fmts) {
		ctx->sample_fmt = fmts[0];
		for (int i = 0; i < num_fmts; ++i) {
			if (fmts[i] == AV_SAMPLE_FMT_S16 || fmts[i] == AV_SAMPLE_FMT_FLT) {
				ctx->sample_fmt = fmts[i];
				break;
			}
		}
	}
	require(avcodec_open2(ctx, enc, nullptr) >= 0, "Could not open FFmpeg Opus encoder");

	AVFrame *frame = av_frame_alloc();
	AVPacket *pkt = av_packet_alloc();
	require(frame != nullptr && pkt != nullptr, "Could not allocate Opus frame/packet");
	frame->nb_samples = 960;
	frame->format = ctx->sample_fmt;
	av_channel_layout_default(&frame->ch_layout, channels);
	require(av_frame_get_buffer(frame, 0) >= 0, "Could not allocate Opus frame buffer");

	std::vector<std::vector<uint8_t>> packets;
	for (int b = 0; b < num_blocks; ++b) {
		require(av_frame_make_writable(frame) >= 0, "Frame not writable");
		for (int i = 0; i < 960; ++i) {
			const double t = double(b * 960 + i) / sample_rate;
			const double l = 0.5 * std::sin(6.283185307179586 * freq_l * t);
			const double r = 0.25 * std::sin(6.283185307179586 * freq_r * t);
			if (ctx->sample_fmt == AV_SAMPLE_FMT_FLT) {
				auto *dst = reinterpret_cast<float *>(frame->data[0]);
				if (channels == 1) dst[i] = float(l);
				else {
					dst[i * 2] = float(l);
					dst[i * 2 + 1] = float(r);
				}
			} else {
				auto *dst = reinterpret_cast<int16_t *>(frame->data[0]);
				if (channels == 1) dst[i] = int16_t(std::lround(l * 32767.0));
				else {
					dst[i * 2] = int16_t(std::lround(l * 32767.0));
					dst[i * 2 + 1] = int16_t(std::lround(r * 32767.0));
				}
			}
		}
		frame->pts = int64_t(b) * 960;
		require(avcodec_send_frame(ctx, frame) >= 0, "avcodec_send_frame failed");
		while (avcodec_receive_packet(ctx, pkt) == 0) {
			packets.emplace_back(pkt->data, pkt->data + pkt->size);
			av_packet_unref(pkt);
		}
	}
	av_packet_free(&pkt);
	av_frame_free(&frame);
	avcodec_free_context(&ctx);
	return packets;
}

static double rms(const std::vector<float> &samples)
{
	if (samples.empty()) return 0.0;
	double sum = 0.0;
	for (float s : samples) sum += double(s) * double(s);
	return std::sqrt(sum / double(samples.size()));
}

int main()
{
	try {
		camsure::OpusAudioDecoder decoder;
		// 1. Mono encode/decode
		auto mono_packets = encode_opus_test_frames(1, 20, 440.0, 440.0);
		require(mono_packets.size() >= 15, "Too few mono Opus packets encoded");
		std::array<std::vector<float>, 2> planes;
		for (const auto &p : mono_packets) {
			require(decoder.decode(p.data(), p.size(), 1, planes, 960), "Mono Opus decode failed");
			require(planes[0].size() == 960 && planes[1].empty(), "Mono Opus plane shape mismatch");
		}
		require(rms(planes[0]) > 0.15, "Decoded mono Opus RMS unexpectedly low");

		// 2. Stereo encode/decode + distinct L/R channel energy check
		auto stereo_packets = encode_opus_test_frames(2, 20, 440.0, 880.0);
		require(stereo_packets.size() >= 15, "Too few stereo Opus packets encoded");
		for (const auto &p : stereo_packets) {
			require(decoder.decode(p.data(), p.size(), 2, planes, 960), "Stereo Opus decode failed");
			require(planes[0].size() == 960 && planes[1].size() == 960, "Stereo Opus plane shape mismatch");
		}
		const double rms_l = rms(planes[0]);
		const double rms_r = rms(planes[1]);
		require(rms_l > 0.15 && rms_r > 0.07 && rms_l > rms_r * 1.3, "Stereo channel separation check failed");

		// 3. Corrupt packet returns false cleanly without throwing
		const uint8_t garbage[4]{0xFF, 0x00, 0xFF, 0x00};
		require(!decoder.decode(garbage, sizeof(garbage), 2, planes, 960), "Corrupt Opus packet should fail gracefully");

		// 4. PlanarAudioConverter 20 ms stereo drift (+200 ppm) + gap concealment + mute
		camsure::PlanarAudioConverter conv;
		uint64_t total_out = 0;
		const int64_t delta_us = 20004; // +200 ppm on 20 ms blocks
		std::array<std::vector<float>, 2> b0, b1;
		b0[0].assign(960, 0.25f);
		b0[1].assign(960, -0.25f);
		b1[0].assign(960, 0.25f);
		b1[1].assign(960, -0.25f);
		for (int i = 0; i < 6000; ++i) {
			auto out = conv.convert(b0, b1, 2, delta_us, false, false);
			require(out[0].size() == out[1].size() && out[0].size() >= 958 && out[0].size() <= 962, "Planar converter block size out of bounds");
			total_out += out[0].size();
		}
		const double expected = 6000.0 * delta_us * 0.048;
		require(std::abs(double(total_out) - expected) < 120.0, "Planar 20 ms drift error exceeded 2.5 ms");
		require(std::abs(conv.input_step() - 20000.0 / double(delta_us)) < 0.00001, "Planar converter rate did not converge");

		auto gap = camsure::PlanarAudioConverter::conceal_gap(b0, 2, 1920, false);
		require(gap[0].size() == 1920 && gap[1].size() == 1920 && gap[0][959] == 0.0f && gap[1][959] == 0.0f, "Planar gap fade failed");

		auto muted_out = conv.convert(b0, b1, 2, 20000, true, false);
		for (float s : muted_out[0]) require(s == 0.0f, "Muted planar L leaked");
		for (float s : muted_out[1]) require(s == 0.0f, "Muted planar R leaked");

		std::printf("PASS: OpusAudioDecoder mono/stereo FFmpeg round-trip (rmsL=%.3f rmsR=%.3f), corrupt guard, and PlanarAudioConverter 20ms drift/gap/mute.\n", rms_l, rms_r);
		return 0;
	} catch (const std::exception &error) {
		std::fprintf(stderr, "FAIL: %s\n", error.what());
		return 1;
	}
}
