// SPDX-License-Identifier: GPL-2.0-or-later
// Synthetic MF encoder -> FFmpeg decoder proof; never physical camera acceptance.
#include "video-decoder.hpp"
#include <windows.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mftransform.h>
#include <wmcodecdsp.h>
#include <codecapi.h>
#include <wrl/client.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <optional>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
using Microsoft::WRL::ComPtr;
static void check(HRESULT hr) { if (FAILED(hr)) throw std::runtime_error("HRESULT=" + std::to_string(static_cast<uint32_t>(hr))); }
static void require(bool ok, const char *why) { if (!ok) throw std::runtime_error(why); }
static bool force_software_active()
{
 const char *v = std::getenv("CAMSURE_FORCE_SOFTWARE");
 return v && v[0] != '\0' && !(v[0] == '0' && v[1] == '\0');
}
static void check_frame_pixels(const camsure::DecodedVideoFrame &frame, uint32_t width, uint32_t height)
{
 require(frame.width == width && frame.height == height && frame.owner != nullptr, "Dimensions/ownership");
 require(frame.data[0] != nullptr && frame.linesize[0] >= width, "Luma plane/stride");
 const uint8_t y = frame.data[0][size_t(frame.linesize[0]) * 10 + 10];
 require(y >= 70 && y <= 95, "Decoded luma");
 if (frame.format == camsure::PixelFormat::NV12) {
  require(frame.data[1] != nullptr && frame.linesize[1] >= width, "NV12 chroma plane/stride");
  const uint8_t u = frame.data[1][size_t(frame.linesize[1]) * 5 + 10];
  const uint8_t v = frame.data[1][size_t(frame.linesize[1]) * 5 + 11];
  require(u >= 82 && u <= 98, "Decoded NV12 U chroma");
  require(v >= 172 && v <= 188, "Decoded NV12 V chroma");
 } else {
  require(frame.format == camsure::PixelFormat::I420, "Unexpected pixel format");
  require(frame.data[1] != nullptr && frame.data[2] != nullptr &&
   frame.linesize[1] >= width / 2 && frame.linesize[2] >= width / 2, "I420 chroma planes/strides");
  const uint8_t u = frame.data[1][size_t(frame.linesize[1]) * 5 + 5];
  const uint8_t v = frame.data[2][size_t(frame.linesize[2]) * 5 + 5];
  require(u >= 82 && u <= 98, "Decoded I420 U chroma");
  require(v >= 172 && v <= 188, "Decoded I420 V chroma");
 }
}
static std::vector<uint8_t> config(const std::vector<uint8_t> &bytes)
{
 std::vector<uint8_t> result;
 for (size_t i = 0; i + 4 < bytes.size();) {
  size_t prefix = 0;
  if (bytes[i] == 0 && bytes[i + 1] == 0) {
   if (bytes[i + 2] == 1) prefix = 3;
   else if (bytes[i + 2] == 0 && bytes[i + 3] == 1) prefix = 4;
  }
  if (!prefix) { ++i; continue; }
  size_t end = i + prefix + 1;
  while (end + 3 < bytes.size() && !(bytes[end] == 0 && bytes[end + 1] == 0 && (bytes[end + 2] == 1 || (bytes[end + 2] == 0 && bytes[end + 3] == 1)))) ++end;
  if (end + 3 >= bytes.size()) end = bytes.size();
  const unsigned type = bytes[i + prefix] & 31;
  if (type == 7 || type == 8) result.insert(result.end(), bytes.begin() + static_cast<ptrdiff_t>(i), bytes.begin() + static_cast<ptrdiff_t>(end));
  i = end;
 }
 return result;
}
static std::vector<camsure::EncodedVideoAccessUnit> test(uint32_t width, uint32_t height, const char *fixture)
{
 ComPtr<IMFTransform> encoder;
 check(CoCreateInstance(CLSID_CMSH264EncoderMFT, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&encoder)));
 ComPtr<IMFAttributes> attrs;
 if (SUCCEEDED(encoder->GetAttributes(&attrs))) attrs->SetUINT32(MF_LOW_LATENCY, TRUE);
 ComPtr<IMFMediaType> type;
 check(MFCreateMediaType(&type));
 check(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video)); check(type->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_H264));
 check(type->SetUINT32(MF_MT_AVG_BITRATE, 4'000'000)); check(type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive));
 check(type->SetUINT32(MF_MT_MPEG2_PROFILE, eAVEncH264VProfile_Base));
 check(MFSetAttributeSize(type.Get(), MF_MT_FRAME_SIZE, width, height));
 check(MFSetAttributeRatio(type.Get(), MF_MT_FRAME_RATE, 30, 1)); check(MFSetAttributeRatio(type.Get(), MF_MT_PIXEL_ASPECT_RATIO, 1, 1));
 check(encoder->SetOutputType(0, type.Get(), 0));
 check(MFCreateMediaType(&type));
 check(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video)); check(type->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12));
 check(type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive));
 check(MFSetAttributeSize(type.Get(), MF_MT_FRAME_SIZE, width, height));
 check(MFSetAttributeRatio(type.Get(), MF_MT_FRAME_RATE, 30, 1)); check(MFSetAttributeRatio(type.Get(), MF_MT_PIXEL_ASPECT_RATIO, 1, 1));
 check(encoder->SetInputType(0, type.Get(), 0));
 check(encoder->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0)); check(encoder->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0));
 auto decoder = camsure::make_h264_decoder();
 std::vector<camsure::EncodedVideoAccessUnit> units;
 std::vector<uint8_t> configuration;
 size_t decoded = 0;
 int64_t previous = -1;
 std::optional<camsure::DecodedVideoFrame> retained;
 auto output = [&](camsure::DecodedVideoFrame frame) {
  check_frame_pixels(frame, width, height);
  const bool hw = std::string(decoder->backend()) == "D3D11VA";
  require(frame.format == (hw ? camsure::PixelFormat::NV12 : camsure::PixelFormat::I420), "Format/backend match");
  require(frame.presentation_time_us > previous, "Output PTS ordering");
  if ((frame.presentation_time_us - 1'000'000) % 33'333 != 0) throw std::runtime_error("Exact source PTS output=" + std::to_string(frame.presentation_time_us));
  if (!retained) retained = frame;
  previous = frame.presentation_time_us; ++decoded;
 };
 auto drain = [&] {
  for (;;) {
   MFT_OUTPUT_STREAM_INFO info{}; check(encoder->GetOutputStreamInfo(0, &info));
   ComPtr<IMFSample> sample; ComPtr<IMFMediaBuffer> buffer;
   check(MFCreateSample(&sample)); check(MFCreateMemoryBuffer(info.cbSize, &buffer)); check(sample->AddBuffer(buffer.Get()));
   MFT_OUTPUT_DATA_BUFFER data{}; data.pSample = sample.Get(); DWORD status = 0;
   const HRESULT hr = encoder->ProcessOutput(0, 1, &data, &status);
   if (data.pEvents) data.pEvents->Release();
   if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) return;
   check(hr);
   check(sample->ConvertToContiguousBuffer(&buffer));
   BYTE *bytes = nullptr; DWORD length = 0; check(buffer->Lock(&bytes, nullptr, &length));
   camsure::EncodedVideoAccessUnit unit; unit.annex_b.assign(bytes, bytes + length); check(buffer->Unlock());
   auto found = config(unit.annex_b); if (!found.empty()) configuration = found;
   UINT32 key = 0; sample->GetUINT32(MFSampleExtension_CleanPoint, &key);
   LONGLONG pts = 0; check(sample->GetSampleTime(&pts));
   unit.presentation_time_us = pts / 10; unit.keyframe = key != 0; unit.codec_configuration = configuration; unit.session_id = 42;
   unit.discontinuity = units.empty(); units.push_back(unit);
   decoder->submit(unit, output);
  }
 };
 for (unsigned index = 0; index < 35; ++index) {
  ComPtr<IMFSample> sample; ComPtr<IMFMediaBuffer> buffer;
  const DWORD size = width * height * 3 / 2;
  check(MFCreateSample(&sample)); check(MFCreateMemoryBuffer(size, &buffer));
  BYTE *bytes = nullptr; check(buffer->Lock(&bytes, nullptr, nullptr));
  std::memset(bytes, 81, size_t(width) * height);
  for (size_t offset = size_t(width) * height; offset < size; offset += 2) { bytes[offset] = 90; bytes[offset + 1] = 180; }
  check(buffer->Unlock()); check(buffer->SetCurrentLength(size)); check(sample->AddBuffer(buffer.Get()));
  check(sample->SetSampleTime(10'000'000 + int64_t(index) * 333'330)); check(sample->SetSampleDuration(333'330));
  HRESULT hr = encoder->ProcessInput(0, sample.Get(), 0);
  if (hr == MF_E_NOTACCEPTING) { drain(); hr = encoder->ProcessInput(0, sample.Get(), 0); }
  check(hr); drain();
 }
 check(encoder->ProcessMessage(MFT_MESSAGE_COMMAND_DRAIN, 0)); drain();
 require(decoded >= 30 && !configuration.empty() && retained.has_value(), "Decoder did not produce frames/config");
 check_frame_pixels(*retained, width, height);
 decoder->reset(); previous = -1;
 check_frame_pixels(*retained, width, height);
 const size_t before = decoded;
 for (auto unit : units) { unit.session_id = 43; decoder->submit(unit, output); }
 require(decoded > before + 29, "Restart recovery");
 decoder->reset();
 auto dependent = units.back(); dependent.keyframe = false; dependent.discontinuity = true;
 decoder->submit(dependent, [&](camsure::DecodedVideoFrame) { throw std::runtime_error("Dependent frame emitted after reset"); });

 // Verify a single corrupted P-frame recovers cleanly on the next IDR without disabling D3D11VA.
 decoder->reset();
 decoder->submit(units.front(), [&](camsure::DecodedVideoFrame f) { check_frame_pixels(f, width, height); });
 auto corrupt = units.back();
 corrupt.keyframe = false;
 corrupt.discontinuity = false;
 corrupt.presentation_time_us += 33'333;
 corrupt.annex_b = {0x00, 0x00, 0x00, 0x01, 0x41, 0xff, 0xff, 0xff};
 try { decoder->submit(corrupt, [&](camsure::DecodedVideoFrame) {}); } catch (const std::exception &) {}
 decoder->reset();
 size_t recovered = 0;
 int64_t corrupt_prev = -1;
 for (auto unit : units) {
  unit.session_id = 44;
  decoder->submit(unit, [&](camsure::DecodedVideoFrame f) {
   check_frame_pixels(f, width, height);
   require(f.presentation_time_us > corrupt_prev, "Post-corrupt PTS ordering");
   corrupt_prev = f.presentation_time_us;
   ++recovered;
  });
 }
 require(recovered >= 30, "Recovery after single corrupt AU");
 if (!force_software_active()) require(std::string(decoder->backend()) == "D3D11VA", "Single corrupt AU disabled D3D11VA");

 if (fixture) {
  std::ofstream file(fixture, std::ios::binary);
  for (const auto &unit : units) {
   auto write = [&](auto value) { file.write(reinterpret_cast<const char *>(&value), sizeof(value)); };
   write(uint32_t(0x55415343)); write(uint32_t(1)); write(uint32_t(unit.annex_b.size())); write(uint32_t(unit.codec_configuration.size()));
   write(uint32_t((unit.keyframe ? 1 : 0) | (unit.discontinuity ? 2 : 0))); write(uint32_t(0));
   write(unit.session_id); write(unit.presentation_time_us); write(int64_t(0));
   file.write(reinterpret_cast<const char *>(unit.codec_configuration.data()), static_cast<std::streamsize>(unit.codec_configuration.size()));
   file.write(reinterpret_cast<const char *>(unit.annex_b.data()), static_cast<std::streamsize>(unit.annex_b.size()));
  }
 }
 const auto t = decoder->timing();
 const double convert_avg = t.conversion_count ? t.conversion_total_ms / t.conversion_count : 0.0;
 std::printf("PASS: %ux%u backend=%s format=%s encoded=%zu decoded=%zu convert-avg=%.3fms (ownership, reset, corrupt recovery, exact PTS)\n",
  width, height, decoder->backend(), retained->format == camsure::PixelFormat::NV12 ? "NV12" : "I420",
  units.size(), decoded, convert_avg);
 return units;
}
static void test_four_concurrent_1080p(const std::vector<camsure::EncodedVideoAccessUnit> &units)
{
 std::vector<std::string> errors(4);
 std::vector<std::string> backends(4);
 std::vector<size_t> counts(4, 0);
 std::vector<camsure::VideoDecoder::Timing> timings(4);
 std::vector<std::thread> workers;
 for (size_t i = 0; i < 4; ++i) {
  workers.emplace_back([&, i] {
   try {
    auto decoder = camsure::make_h264_decoder();
    for (unsigned pass = 0; pass < 3; ++pass) {
     int64_t prev = -1;
     for (auto unit : units) {
      unit.session_id = 100 + i * 10 + pass;
      unit.discontinuity = unit.discontinuity && (pass == 0);
      decoder->submit(unit, [&](camsure::DecodedVideoFrame frame) {
       check_frame_pixels(frame, 1920, 1080);
       const bool hw = std::string(decoder->backend()) == "D3D11VA";
       require(frame.format == (hw ? camsure::PixelFormat::NV12 : camsure::PixelFormat::I420), "Concurrent format mismatch");
       require(frame.presentation_time_us > prev, "Concurrent PTS ordering");
       prev = frame.presentation_time_us;
       ++counts[i];
      });
     }
    }
    require(counts[i] >= 90, "Concurrent decoder frame count too low");
    backends[i] = decoder->backend();
    timings[i] = decoder->timing();
   } catch (const std::exception &error) {
    errors[i] = error.what();
   }
  });
 }
 for (auto &w : workers) w.join();
 for (size_t i = 0; i < 4; ++i) {
  if (!errors[i].empty()) throw std::runtime_error("Concurrent decoder " + std::to_string(i) + ": " + errors[i]);
  if (!force_software_active()) require(backends[i] == "D3D11VA", "Concurrent 1080p expected D3D11VA");
  const double conv_avg = timings[i].conversion_count ? timings[i].conversion_total_ms / timings[i].conversion_count : 0.0;
  require(conv_avg < 1.0, "Zero-copy frame handoff exceeded 1 ms");
 }
 const double xfer_avg = timings[0].transfer_count ? timings[0].transfer_total_ms / timings[0].transfer_count : 0.0;
 const double conv_avg = timings[0].conversion_count ? timings[0].conversion_total_ms / timings[0].conversion_count : 0.0;
 std::printf("PASS: 4 concurrent 1080p decoders (%zu frames total) backend=%s xfer-avg=%.3fms convert-avg=%.3fms\n",
  counts[0] + counts[1] + counts[2] + counts[3], backends[0].c_str(), xfer_avg, conv_avg);
}
int main(int argc, char **argv)
{
 check(CoInitializeEx(nullptr, COINIT_MULTITHREADED)); check(MFStartup(MF_VERSION));
 int result = 0;
 try {
  test(1280, 720, nullptr);
  auto units_1080 = test(1920, 1080, argc > 1 ? argv[1] : nullptr);
  test(3840, 2160, argc > 2 ? argv[2] : nullptr);
  test_four_concurrent_1080p(units_1080);
 }
 catch (const std::exception &error) { std::fprintf(stderr, "FAIL: %s\n", error.what()); result = 1; }
 MFShutdown(); CoUninitialize(); return result;
}
