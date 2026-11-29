// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-video.hpp"

#include <algorithm>
#include <cstring>
#include <iostream>
#include <stdexcept>

using namespace camsure::wireless;
using namespace std::chrono_literals;

namespace {
const std::string_view slot_id = "00112233445566778899aabbccddeeff";
constexpr uint32_t peer = 1, second_peer = 2;

void expect(bool result, const char *message)
{
 if (!result) throw std::runtime_error(message);
}

std::vector<uint8_t> rtp(uint16_t seq, uint32_t timestamp, bool marker, std::initializer_list<uint8_t> nal,
                        std::optional<int64_t> pts = {})
{
 std::vector<uint8_t> data{
  uint8_t(pts ? 0x90 : 0x80), uint8_t(marker ? 0xe0 : 0x60),
  uint8_t(seq >> 8), uint8_t(seq), uint8_t(timestamp >> 24), uint8_t(timestamp >> 16), uint8_t(timestamp >> 8), uint8_t(timestamp),
  0x12, 0x34, 0x56, 0x78};
 if (pts) {
  data.insert(data.end(), {0xbe, 0xde, 0, 4, 0x17});
  for (int shift = 56; shift >= 0; shift -= 8) data.push_back(uint8_t(uint64_t(*pts) >> shift));
  data.insert(data.end(), {0x23, 0, 0, 0, 0, 0x30, 0});
 }
 data.insert(data.end(), nal);
 return data;
}

void leases()
{
 Slot slot(slot_id);
 const Time now{};
 std::array<uint8_t, lease_message_size> request{};
 std::memcpy(request.data(), "CSWS", 4);
 request[4] = 1;
 std::copy(slot_id.begin(), slot_id.end(), request.begin() + 24);
 request[56] = 3;
 request[88] = 0x12; request[89] = 0x34; request[90] = 0x56; request[91] = 0x78;
 auto status = [&](uint8_t operation, uint32_t from, Time time, bool video = false) {
  request[5] = operation;
  auto reply = slot.reply(request.data(), request.size(), from, time, video);
  expect(reply.has_value() && (*reply)[5] == (operation | 0x80), "Lease reply operation");
  expect(std::equal(request.begin() + 8, request.end(), reply->begin() + 8), "Lease reply changed the request identity");
  return (*reply)[6];
 };
 expect(status(1, peer, now) == 0, "New slot is not available");
 expect(status(2, peer, now) == 1 && slot.generation() == 1, "First claim");
 expect(status(2, second_peer, now) == 2, "Second phone stole the slot");
 const auto media = rtp(1, 1234, true, {0x65, 1});
 expect(slot.accepts(media.data(), media.size(), peer) && !slot.accepts(media.data(), media.size(), second_peer),
        "Media must belong to the leased peer");
 auto wrong_ssrc = media;
 wrong_ssrc[11]++;
 expect(!slot.accepts(wrong_ssrc.data(), wrong_ssrc.size(), peer), "Media SSRC must match the lease");
 expect(status(3, peer, now + 1s) == 1 && status(5, peer, now + 2s) == 1, "Renew without video");
 expect(status(5, peer, now + 3s, true) == 5, "Trusted live video confirmation");
 expect(!slot.expire(now + 7999ms) && slot.expire(now + 8s), "Lease expiration");
 expect(!slot.accepts(media.data(), media.size(), peer), "Expired owner can still send");
 expect(status(2, second_peer, now + 8s) == 1 && slot.generation() == 3, "Reclaim after expiration");
 expect(status(4, second_peer, now + 9s) == 0 && !slot.reserved(), "Explicit release");
}

void reassembly()
{
 H264Reassembler receiver;
 const auto now = Time{};
 auto feed = [&](std::vector<uint8_t> data, Time arrival = Time{}) {
  return receiver.receive(data.data(), data.size(), arrival);
 };
 expect(!feed(rtp(65533, 0xfffffb00, false, {0x67, 1, 2}, 100000)), "SPS emitted a frame");
 expect(!feed(rtp(65534, 0xfffffb00, false, {0x68, 3}, 100000)), "PPS emitted a frame");
 expect(!feed(rtp(65535, 0xfffffb00, false, {0x7c, 0x85, 4, 5}, 100000)), "Before FU-A end");
 auto idr = feed(rtp(0, 0xfffffb00, true, {0x7c, 0x45, 6}, 100000));
 expect(idr && idr->keyframe && idr->discontinuity && idr->pts_us == 100000, "Fragmented IDR or exact PTS");
 expect(idr->sps == std::vector<uint8_t>({0x67, 1, 2}) && idr->pps == std::vector<uint8_t>({0x68, 3}),
        "Parameter sets");
 const std::vector<uint8_t> expected{0, 0, 0, 4, 0x65, 4, 5, 6};
 expect(idr->avcc == expected, "Length-prefixed AVC bytes");
 auto delta = feed(rtp(1, 0x6b8, true, {0x41, 7}));
 expect(delta && !delta->keyframe && !delta->discontinuity && delta->pts_us == 133333, "RTP wrap/fallback clock");
 expect(!feed(rtp(3, 4700, true, {0x41, 7})), "Packet gap did not drop the compromised picture");
 expect(!feed(rtp(4, 7700, true, {0x41, 7})), "Delta accepted while waiting for IDR");
 idr = feed(rtp(5, 10700, true, {0x78, 0, 2, 0x67, 8, 0, 2, 0x68, 9, 0, 2, 0x65, 7}));
 expect(idr && idr->discontinuity && idr->sps[1] == 8 && idr->pps[1] == 9, "STAP-A recovery");
 expect(!feed(rtp(6, 13700, false, {0x7c, 0x85, 8})), "Incomplete fragment");
 expect(!feed(rtp(7, 13700, true, {0x7c, 0x45, 9}), now + 100ms), "Stale fragment was accepted");

 auto malformed = rtp(8, 16700, true, {0x65, 1}, 299000);
 malformed[15] = 200; // claimed extension extends beyond this datagram
 expect(!feed(std::move(malformed)), "Truncated RTP extension was accepted");
 expect(!feed(rtp(9, 19700, true, {0x78, 0, 99, 0x65, 7})), "Truncated STAP-A was accepted");
 expect(feed(rtp(10, 22700, true, {0x65, 7})).has_value(), "Valid IDR did not recover after malformed packets");
}
}

int main()
{
 try {
  leases();
  reassembly();
  std::cout << "CamSure wireless lease and H.264 reassembly passed\n";
 } catch (const std::exception &error) {
  std::cerr << error.what() << '\n';
  return 1;
 }
}
