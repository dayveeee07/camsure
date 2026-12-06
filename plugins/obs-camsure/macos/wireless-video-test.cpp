// SPDX-License-Identifier: GPL-2.0-or-later
#include "wireless-video.hpp"
#include "wireless-audio.hpp"
#include "control-v2.hpp"
#include "../src/camera-dock-model.hpp"
#include "../src/scene-overrides.hpp"
#include "../src/audio-feed-bus.hpp"

#include <algorithm>
#include <array>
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
                        std::optional<int64_t> pts = {}, uint8_t payload_type = 96)
{
 std::vector<uint8_t> data{
  uint8_t(pts ? 0x90 : 0x80), uint8_t((payload_type & 0x7f) | (marker ? 0x80 : 0)),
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
 const auto hevc_media = rtp(2, 1234, true, {0x26, 0x01, 1}, {}, 97);
 expect(slot.accepts(hevc_media.data(), hevc_media.size(), peer), "PT=97 HEVC must be accepted for leased peer");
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

void keyframe_feedback()
{
 const auto kf = make_keyframe_request(0x1234ABCDu, 7u, 2);
 expect(std::memcmp(kf.data(), "CSKF", 4) == 0 && kf[4] == 1 && kf[5] == 2, "CSKF header");
 expect(kf[8] == 0x12 && kf[9] == 0x34 && kf[10] == 0xAB && kf[11] == 0xCD, "CSKF SSRC");
 expect(kf[12] == 0 && kf[13] == 0 && kf[14] == 0 && kf[15] == 7, "CSKF sequence");
 expect(std::all_of(kf.begin() + 16, kf.end(), [](uint8_t b) { return b == 0; }), "CSKF reserved tail");

 H264Reassembler receiver;
 const auto t0 = Time{};
 expect(receiver.receive(rtp(1, 0, false, {0x67, 1, 2}, 100000).data(), 39, t0) == std::nullopt, "SPS");
 expect(receiver.receive(rtp(2, 0, false, {0x68, 3}, 100000).data(), 38, t0) == std::nullopt, "PPS");
 expect(receiver.receive(rtp(3, 0, true, {0x65, 4}, 100000).data(), 38, t0).has_value(), "Initial IDR");
 expect(!receiver.consume_keyframe_request(99u, t0).has_value(), "No CSKF before packet loss");

 auto delta_gap = rtp(5, 3000, true, {0x41, 7}, 133333);
 expect(!receiver.receive(delta_gap.data(), delta_gap.size(), t0).has_value(), "Gap dropped");
 const auto req1 = receiver.consume_keyframe_request(99u, t0);
 expect(req1.has_value() && (*req1)[5] == 1 && (*req1)[15] == 1, "CSKF triggered on gap");

 auto delta_gap2 = rtp(7, 6000, true, {0x41, 7}, 166667);
 expect(!receiver.receive(delta_gap2.data(), delta_gap2.size(), t0 + 100ms).has_value(), "Gap 2 dropped");
 expect(!receiver.consume_keyframe_request(99u, t0 + 100ms).has_value(), "CSKF cooldown suppressed");
 const auto req2 = receiver.consume_keyframe_request(99u, t0 + 300ms);
 expect(req2.has_value() && (*req2)[15] == 2, "CSKF emitted after 250ms cooldown");

 auto idr_recover = rtp(8, 9000, true, {0x65, 5}, 200000);
 expect(receiver.receive(idr_recover.data(), idr_recover.size(), t0 + 400ms).has_value(), "IDR recovery");
 expect(!receiver.consume_keyframe_request(99u, t0 + 1s).has_value(), "CSKF cleared after IDR");

 const auto req3 = receiver.consume_keyframe_request(99u, t0 + 1s, true);
 expect(req3.has_value() && (*req3)[5] == 2 && (*req3)[15] == 3, "CSKF reason 2 on forced decode error");
}

void control_v2()
{
 using namespace camsure::control;
 expect(sanitize_value("Pulpit=\r\n Cam\t", 32) == "Pulpit Cam", "Sanitize CSC2 value");
 const auto hello = encode_frame(type_hello, 0x12345678u, {
  {"nonce", "999"},
  {"bat", "82"},
  {"chg", "1"},
  {"temp", "34.2"},
  {"therm", "1"},
  {"fps", "30.0"},
  {"lens", "24 mm"}
 });
 FrameV2 parsed;
 const auto consumed = try_parse_frame(hello.data(), hello.size(), parsed);
 expect(consumed && *consumed == hello.size() && parsed.type == type_hello && parsed.ssrc == 0x12345678u, "Parse CSC2 hello");

 ControlSession session;
 expect(session.on_phone_frame(parsed) && session.active(), "ControlSession hello accepted");
 const auto summary = session.health().format_summary();
 expect(summary.find("Battery 82% (Charging)") != std::string::npos && summary.find("30.0 fps") != std::string::npos,
  "ControlSession health summary");

 camsure::CrewChannel cues;
 const auto cue_id = cues.set(camsure::CueMode::NextShot, "Choir wide", session.nonce());
 expect(cue_id == 1 && cues.for_phone(222).empty(), "Cue stays with the selected phone session");
 const auto poll = session.make_poll(2, 4u, "Pulpit", cues.for_phone(session.nonce()));
 FrameV2 poll_parsed;
 expect(try_parse_frame(poll.data(), poll.size(), poll_parsed) && poll_parsed.type == type_poll &&
  poll_parsed.fields["tally"] == "2" && poll_parsed.fields["idseq"] == "4" && poll_parsed.fields["idname"] == "Pulpit",
  "ControlSession poll encoding");
 expect(poll_parsed.fields["crew_ui"] == "1" && poll_parsed.fields["cue"] == "1|next|Choir wide",
  "ControlSession shot cue encoding");

 const auto status = encode_frame(type_status, 0x12345678u, {
  {"nonce", "999"},
  {"zmin", "0.5"}, {"zmax", "8.0"}, {"zreq", "1.5"}, {"zsub", "1.5"}, {"zst", "0"},
  {"caf", "1"}, {"cevmin", "-12"}, {"cevmax", "12"}, {"cevstep", "0.25"},
  {"cwbm", "auto,incandescent,manual"}, {"wbm", "incandescent"}, {"dim", "1"},
  {"clens", "0:|24 mm;2:|13 mm"}, {"clkey", "0:"},
  {"crew_v", "1"}, {"cue_seen", "1"}, {"cue_reply_to", "1"}, {"cue_reply", "ready"}
 });
 expect(try_parse_frame(status.data(), status.size(), parsed) && session.on_phone_frame(parsed), "ControlSession status accepted");
 expect(session.capabilities().af && session.capabilities().ev_max == 12 &&
  session.capabilities().wb_modes.size() == 3 && session.capabilities().lenses.size() == 2 &&
  session.controls().wb_mode == "incandescent" && session.controls().screen_saver == 1 &&
  session.zoom().available() && session.zoom().requested == 1.5f,
  "ControlSession capabilities and state parsed");
 const auto crew = session.crew_status();
 expect(crew.supported && crew.seen == cue_id && crew.reply_to == cue_id && crew.reply == "ready",
  "ControlSession phone cue reply parsed");
 cues.clear();
 expect(cues.for_phone(session.nonce()).empty(), "Cleared cue is removed");
 const auto unknown = session.make_poll(-1, 0, "", std::string_view{});
 expect(try_parse_frame(unknown.data(), unknown.size(), poll_parsed) && poll_parsed.fields["tally"] == "-1" &&
  poll_parsed.fields.count("crew_ui") == 0, "Unknown OBS status disables crew communication");

 const auto cmd = session.make_command(2, 4u, "Pulpit", 11u, "wb_mode", "daylight");
 FrameV2 cmd_parsed;
 expect(try_parse_frame(cmd.data(), cmd.size(), cmd_parsed) && cmd_parsed.type == type_command &&
  cmd_parsed.fields["req"] == "11" && cmd_parsed.fields["cmd"] == "wb_mode" && cmd_parsed.fields["val"] == "daylight",
  "ControlSession remote command encoding");

 auto bad = hello;
 bad[0] = 'X';
 expect(!try_parse_frame(bad.data(), bad.size(), parsed).has_value(), "Bad CSC2 magic rejected");
}

void control_handshake_with_slot()
{
 using namespace camsure::control;
 constexpr uint32_t ssrc = 0x12345678u;
 Slot slot(slot_id);
 const Time t0{};

 std::array<uint8_t, lease_message_size> claim{};
 std::memcpy(claim.data(), "CSWS", 4);
 claim[4] = 1;
 claim[5] = 2;
 std::copy(slot_id.begin(), slot_id.end(), claim.begin() + 24);
 claim[56] = 3;
 claim[88] = 0x12; claim[89] = 0x34; claim[90] = 0x56; claim[91] = 0x78;

 const auto hello_bytes = encode_frame(type_hello, ssrc, {
  {"nonce", "999"}, {"zmin", "1.0"}, {"zmax", "4.0"}, {"zreq", "1.0"}, {"zsub", "1.0"}, {"zst", "0"},
  {"crew_v", "1"}
 });
 FrameV2 hello_frame;
 expect(try_parse_frame(hello_bytes.data(), hello_bytes.size(), hello_frame).has_value(), "Parse test HELLO");

 // 1. HELLO arriving after Slot claim and before any RTP packet is accepted immediately.
 {
  expect(slot.reply(claim.data(), claim.size(), peer, t0, false).value()[6] == 1, "Claim slot first");
  ControlSession session;
  ControlHandshake handshake;
  expect(handshake.receive(session, hello_frame, slot.owns_stream(peer, hello_frame.ssrc), t0) == HandshakeAction::accepted,
   "HELLO after Slot claim without RTP packets must be accepted");
  expect(session.active() && session.crew_status().supported, "Crew support must be active after HELLO");
  const auto poll = session.make_poll(2, 0u, "", std::string_view{});
  FrameV2 poll_frame;
  expect(try_parse_frame(poll.data(), poll.size(), poll_frame).has_value() &&
   poll_frame.fields["tally"] == "2" && poll_frame.fields["crew_ui"] == "1",
   "Immediate poll after HELLO must carry tally=2 and crew_ui=1");
  // Active session resets cleanly on lease release.
  claim[5] = 4;
  expect(slot.reply(claim.data(), claim.size(), peer, t0 + 10ms, false).value()[6] == 0, "Release slot");
  claim[5] = 2;
  session.reset();
  handshake.reset();
  expect(!session.active() && !handshake.has_pending(), "Session and handshake reset cleanly");
 }

 // 2. HELLO arriving before Slot claim is deferred, then promoted when Slot claim completes.
 {
  ControlSession session;
  ControlHandshake handshake;
  expect(handshake.receive(session, hello_frame, slot.owns_stream(peer, hello_frame.ssrc), t0) == HandshakeAction::pending,
   "HELLO before Slot claim must wait rather than reject");
  expect(handshake.has_pending() && handshake.pending_ssrc() == ssrc && !session.active(),
   "Pending HELLO state recorded");
  expect(handshake.poll_pending(session, slot.owns_stream(peer, *handshake.pending_ssrc()), t0 + 50ms) == HandshakeAction::pending,
   "Pending HELLO stays pending while unclaimed");
  expect(slot.reply(claim.data(), claim.size(), peer, t0 + 100ms, false).value()[6] == 1, "Delayed Slot claim");
  expect(handshake.poll_pending(session, slot.owns_stream(peer, *handshake.pending_ssrc()), t0 + 100ms) == HandshakeAction::accepted,
   "Pending HELLO promotes once Slot claim completes");
  expect(session.active() && session.crew_status().supported, "Promoted HELLO establishes session");
 }

 // 3. Wrong peer / wrong SSRC expires and is rejected at 1500 ms.
 {
  ControlSession session;
  ControlHandshake handshake;
  expect(handshake.receive(session, hello_frame, slot.owns_stream(second_peer, hello_frame.ssrc), t0) == HandshakeAction::pending,
   "Unowned peer HELLO enters pending wait");
  expect(handshake.poll_pending(session, slot.owns_stream(second_peer, *handshake.pending_ssrc()), t0 + 1499ms) == HandshakeAction::pending,
   "Pending HELLO not expired before 1500ms");
  expect(handshake.poll_pending(session, slot.owns_stream(second_peer, *handshake.pending_ssrc()), t0 + 1500ms) == HandshakeAction::rejected,
   "Pending HELLO rejected at 1500ms");
  expect(!handshake.has_pending() && !session.active(), "Rejected pending HELLO clears state");

  expect(handshake.receive(session, hello_frame, slot.owns_stream(peer, hello_frame.ssrc + 1), t0) == HandshakeAction::pending,
   "Wrong SSRC HELLO enters pending wait");
  expect(handshake.poll_pending(session, slot.owns_stream(peer, hello_frame.ssrc + 1), t0 + 1500ms) == HandshakeAction::rejected,
   "Wrong SSRC HELLO rejected at 1500ms");
 }
}

void microphone_audio()
{
 constexpr uint64_t origin = 10'000'000'000;
 const Time now{};
 Slot slot(slot_id);
 std::array<uint8_t, lease_message_size> claim{};
 std::memcpy(claim.data(), "CSWS", 4);
 claim[4] = 1;
 claim[5] = 2;
 std::copy(slot_id.begin(), slot_id.end(), claim.begin() + 24);
 claim[88] = 0x12; claim[89] = 0x34; claim[90] = 0x56; claim[91] = 0x78;
 expect(slot.reply(claim.data(), claim.size(), peer, now, false).value()[6] == 1, "Audio slot claim");
 std::vector<uint8_t> packet(32 + pcm_frames * 2);
 std::memcpy(packet.data(), "CSAP", 4);
 const auto set_word = [&](size_t offset, uint32_t value) {
  for (size_t i = 0; i < 4; ++i) packet[offset + i] = uint8_t(value >> (i * 8));
 };
 set_word(4, 1);
 set_word(8, 0x12345678);
 set_word(16, 1'000'000);
 set_word(24, pcm_frames);
 packet[33] = 0xc0;
 const auto first = parse_pcm(packet.data(), packet.size(), peer, slot, now + 25ms);
 expect(first && first->pts_us == 1'000'000 && first->samples[0] == -16384, "CSAP signed PCM and phone PTS");
 expect(!parse_pcm(packet.data(), packet.size(), second_peer, slot, now), "Reject microphone from another phone");
 expect(!parse_pcm(packet.data(), packet.size() - 1, peer, slot, now), "Reject truncated microphone packet");
 set_word(8, 0x12345679);
 expect(!parse_pcm(packet.data(), packet.size(), peer, slot, now), "Reject microphone from another stream");
 set_word(8, 0x12345678);
 set_word(28, 2);
 expect(!parse_pcm(packet.data(), packet.size(), peer, slot, now), "Reject unknown mute flags");

 set_word(16, 1'010'000);
 set_word(28, 1);
 const auto second = parse_pcm(packet.data(), packet.size(), peer, slot, now);
 const PcmBlock third{1'040'000, now + 28ms, false, {}};
 expect(second && second->muted, "Parse microphone mute flag");
 WirelessAudio audio;
 audio.push(*first);
 expect(!audio.take(now + 60ms, origin + 60'000'000), "Wait for video clock");
 audio.anchor(1'000'000, origin);
 audio.push(*second);
 audio.push(*first);
 audio.push(*first);
 audio.push(third);
 expect(!audio.take(now + 59ms, origin + 59'000'000), "Wait for reorder deadline");
 const auto output = audio.take(now + 60ms, origin + 60'000'000);
 expect(output && output->timestamp == origin && output->samples.size() == pcm_frames &&
  output->samples.front() == -0.5f, "Reordered microphone follows video clock and keeps original level");
 const auto muted = audio.take(now + 60ms, origin + 60'000'000);
 expect(muted && muted->timestamp == origin + 10'000'000 && muted->samples.size() == 1440 &&
  std::all_of(muted->samples.begin(), muted->samples.end(), [](float x) { return x == 0.0f; }),
  "Source mute and a short audio gap produce timestamped silence");
 expect(!audio.take(now + 60ms, origin + 60'000'000), "Duplicate or lookahead emitted twice");

 // Staggered duplicate recovery + smooth unmuted gap fade + drift reanchor preserving fresh queue.
 audio.clear();
 PcmBlock b0{2'000'000, now + 60ms, false, {}};
 b0.samples.fill(16384);
 PcmBlock b1{2'010'000, now + 82ms, false, {}};
 b1.samples.fill(16384);
 PcmBlock b2{2'020'000, now + 80ms, false, {}};
 b2.samples.fill(16384);
 audio.push(b0);
 audio.push(b2);
 audio.push(b1);
 audio.push(b1); // duplicate of staggered packet
 const auto r0 = audio.take(now + 120ms, origin + 1'000'000'000);
 const auto r1 = audio.take(now + 140ms, origin + 1'010'000'000);
 expect(r0 && r0->timestamp == origin + 1'000'000'000 && r1 && r1->timestamp == origin + 1'010'000'000,
  "Staggered duplicate recovery plays in exact order within 60ms reorder window");
 expect(audio.stats().duplicates >= 2, "Duplicate counter recorded");

 audio.clear();
 PcmBlock g0{3'000'000, now + 130ms, false, {}};
 g0.samples.fill(16384);
 PcmBlock g1{3'030'000, now + 160ms, false, {}};
 g1.samples.fill(16384);
 PcmBlock g2{3'040'000, now + 170ms, false, {}};
 g2.samples.fill(16384);
 audio.push(g0);
 audio.push(g1);
 audio.push(g2);
 const auto gap_out = audio.take(now + 220ms, origin + 2'000'000'000);
 expect(gap_out && gap_out->samples.size() == 1440 && gap_out->samples[0] == 0.5f &&
  gap_out->samples[479] == 0.0f && gap_out->samples[480] == 0.0f &&
  gap_out->samples[480 - 72] > 0.0f && gap_out->samples[480 - 72] < 0.5f,
  "Unmuted gap smoothly tapers into silence");
 const auto recover_out = audio.take(now + 220ms, origin + 2'030'000'000);
 expect(recover_out && recover_out->samples[0] == 0.0f && recover_out->samples[72] > 0.0f &&
  recover_out->samples[72] < 0.5f && recover_out->samples[144] == 0.5f,
  "Post-gap recovery smoothly fades back in");
 expect(audio.stats().concealed_samples == 960 * 2, "Concealed samples tracked");

 audio.clear();
 audio.push(PcmBlock{4'000'000, now + 230ms, false, {}});
 audio.push(PcmBlock{4'050'000, now + 240ms, false, {}});
 audio.push(PcmBlock{4'060'000, now + 250ms, false, {}});
 audio.reanchor_clock(4'050'000, origin + 3'000'000'000);
 const auto reanchored = audio.take(now + 310ms, origin + 3'000'000'000);
 expect(reanchored && reanchored->timestamp == origin + 3'000'000'000,
  "reanchor_clock preserves fresh queued blocks while pruning older ones");

 audio.clear();
 audio.push(PcmBlock{4'060'000, now, false, {}});
 audio.push(PcmBlock{4'070'000, now, false, {}});
 expect(!audio.take(now + 280ms, origin + 3'020'000'000), "Stale microphone data expires");
 expect(audio.stats().expired >= 2, "Expired counter recorded");
 audio.push(PcmBlock{4'130'000, now + 280ms, false, {}});
 audio.push(PcmBlock{4'140'000, now + 290ms, false, {}});
 const auto resumed = audio.take(now + 340ms, origin + 3'080'000'000);
 expect(resumed && resumed->timestamp == origin + 3'080'000'000, "Mic toggle clears its queue but retains video clock");
 audio.reset_clock();
 audio.push(PcmBlock{4'160'000, now + 350ms, false, {}});
 audio.push(PcmBlock{4'170'000, now + 360ms, false, {}});
 expect(!audio.take(now + 410ms, origin + 3'160'000'000), "New lease cannot use the old video clock");
 expect(audio.stats().received >= 12, "Received counter recorded");
}

void reorder_and_nack()
{
 const Time now{};
 H264Reassembler reassembler;
 RtpReorderBuffer reorder(LatencyProfile::Balanced);
 auto push = [&](std::vector<uint8_t> packet, Time t) {
  return reorder.push(reassembler, packet.data(), packet.size(), t);
 };

 expect(push(rtp(10, 90000, false, {0x67, 1, 2}, 100'000), now).empty(), "SPS held for IDR slice");
 expect(push(rtp(11, 90000, false, {0x68, 3}, 100'000), now).empty(), "PPS held for IDR slice");
 const auto idr = push(rtp(12, 90000, true, {0x65, 4}, 100'000), now);
 expect(idr.size() == 1 && idr[0].keyframe && idr[0].pts_us == 100'000, "IDR passes through fast path");

 const auto greeting = reorder.consume_nack_or_telemetry(0x12345678, now);
 expect(greeting.has_value(), "Initial CSNK greeting emitted");
 const auto parsed_greeting = parse_nack_request(greeting->data(), greeting->size());
 expect(parsed_greeting && parsed_greeting->ssrc == 0x12345678 && parsed_greeting->missing.empty(),
  "Initial CSNK telemetry greeting valid");

 expect(push(rtp(14, 96000, true, {0x41, 9}), now + 1ms).empty(), "Out-of-order seq 14 buffered pending seq 13");
 expect(reorder.has_pending_gap(), "Reorder buffer tracks pending gap");
 expect(!reorder.consume_nack_or_telemetry(0x12345678, now + 2ms).has_value(),
  "NACK waits 2ms before requesting retransmission");
 const auto nack = reorder.consume_nack_or_telemetry(0x12345678, now + 3ms);
 expect(nack.has_value(), "CSNK NACK generated once gap age reaches 2ms");
 const auto parsed_nack = parse_nack_request(nack->data(), nack->size());
 expect(parsed_nack && parsed_nack->missing == std::vector<uint16_t>({13}),
  "CSNK identifies missing seq 13");

 const auto recovered = push(rtp(13, 93000, true, {0x41, 8}), now + 5ms);
 expect(recovered.size() == 2 && !recovered[0].keyframe && !recovered[0].discontinuity && !recovered[1].discontinuity,
  "Retransmitted packet delivers both queued frames in order without discontinuity");
 expect(!reorder.has_pending_gap() && reorder.nack_repaired() >= 1 && reorder.reordered_delivered() >= 1,
  "NACK repair counters incremented");
 expect(!reassembler.consume_keyframe_request(0x12345678, now + 5ms).has_value(),
  "NACK repair avoids CSKF keyframe request");

 expect(push(rtp(16, 102000, true, {0x41, 10}), now + 10ms).empty(), "Gap at seq 15 holds seq 16");
 expect(reorder.flush_due(reassembler, now + 31ms).empty(), "Balanced profile holds gap until 22ms");
 const auto expired = reorder.flush_due(reassembler, now + 32ms);
 expect(expired.empty(), "Damaged delta after expired reorder gap is dropped pending IDR");
 const auto cskf = reassembler.consume_keyframe_request(0x12345678, now + 32ms);
 expect(cskf.has_value(), "Unrepaired expired gap falls back to CSKF");
 const auto resync_idr = push(rtp(17, 105000, true, {0x65, 11}, 250'000), now + 45ms);
 expect(resync_idr.size() == 1 && resync_idr[0].keyframe && resync_idr[0].discontinuity,
  "IDR after CSKF resyncs reorder/reassembler with discontinuity");
}

std::vector<uint8_t> make_csao(uint32_t ssrc, uint64_t pts_us, uint8_t channels, uint8_t flags,
 const std::vector<uint8_t> &primary, uint64_t redundant_pts_us, const std::vector<uint8_t> &redundant)
{
 auto put16 = [](uint8_t *p, uint16_t v) {
  p[0] = uint8_t(v);
  p[1] = uint8_t(v >> 8);
 };
 auto put32 = [](uint8_t *p, uint32_t v) {
  p[0] = uint8_t(v);
  p[1] = uint8_t(v >> 8);
  p[2] = uint8_t(v >> 16);
  p[3] = uint8_t(v >> 24);
 };
 auto put64 = [&](uint8_t *p, uint64_t v) {
  put32(p, uint32_t(v));
  put32(p + 4, uint32_t(v >> 32));
 };

 std::vector<uint8_t> out(40 + primary.size() + redundant.size(), 0);
 std::memcpy(out.data(), "CSAO", 4);
 put32(out.data() + 4, 1);
 put32(out.data() + 8, ssrc);
 put32(out.data() + 12, 0);
 put64(out.data() + 16, pts_us);
 put16(out.data() + 24, uint16_t(opus_frames));
 out[26] = channels;
 out[27] = flags;
 put16(out.data() + 28, uint16_t(primary.size()));
 put16(out.data() + 30, uint16_t(redundant.size()));
 put64(out.data() + 32, redundant_pts_us);
 if (!primary.empty())
  std::memcpy(out.data() + 40, primary.data(), primary.size());
 if (!redundant.empty())
  std::memcpy(out.data() + 40 + primary.size(), redundant.data(), redundant.size());
 return out;
}

void opus_fec_and_stereo()
{
 Slot slot(slot_id);
 const Time now{};
 std::array<uint8_t, lease_message_size> claim{};
 std::memcpy(claim.data(), "CSWS", 4);
 claim[4] = 1;
 claim[5] = 2;
 std::copy(slot_id.begin(), slot_id.end(), claim.begin() + 24);
 claim[56] = 3;
 claim[88] = 0x12; claim[89] = 0x34; claim[90] = 0x56; claim[91] = 0x78;
 expect(slot.reply(claim.data(), claim.size(), peer, now, false).has_value(), "Lease claimed for CSAO test");

 const auto valid_pkt = make_csao(0x12345678, 1'040'000, 2, 2, {3}, 1'020'000, {2});
 expect(is_opus(valid_pkt.data(), valid_pkt.size()), "CSAO magic recognized");
 expect(parse_opus(valid_pkt.data(), valid_pkt.size(), peer, slot, now + 40ms).has_value(),
  "Valid CSAO packet parsed");
 expect(!parse_opus(valid_pkt.data(), valid_pkt.size(), second_peer, slot, now + 40ms).has_value(),
  "CSAO rejects wrong peer");
 const auto invalid_muted = make_csao(0x12345678, 1'040'000, 2, 1, {}, 1'020'000, {2});
 expect(!parse_opus(invalid_muted.data(), invalid_muted.size(), peer, slot, now).has_value(),
  "CSAO rejects muted frame carrying redundant payload");

 WirelessAudio audio;
 audio.set_latency_profile(LatencyProfile::Balanced);
 audio.set_opus_decoder([](const uint8_t *payload, size_t size, uint8_t channels,
  std::array<std::vector<float>, 2> &out) -> bool {
  if (!payload || size == 0 || channels != 2) return false;
  const float left = 0.25f * float(payload[0]);
  const float right = -left;
  out[0].assign(opus_frames, left);
  out[1].assign(opus_frames, right);
  return true;
 });

 const uint64_t origin_obs = 10'000'000'000ULL;
 audio.anchor(1'000'000, origin_obs);

 const auto p1 = parse_opus(make_csao(0x12345678, 1'000'000, 2, 0, {1}, 0, {}).data(), 41, peer, slot, now);
 // Drop frame 2 (1'020'000) completely; recover it via frame 3 redundant FEC payload.
 const auto p3 = parse_opus(valid_pkt.data(), valid_pkt.size(), peer, slot, now + 40ms);
 const auto p4_bytes = make_csao(0x12345678, 1'060'000, 2, 2, {4}, 1'040'000, {3});
 const auto p4 = parse_opus(p4_bytes.data(), p4_bytes.size(), peer, slot, now + 60ms);
 expect(p1 && p3 && p4, "All test CSAO frames valid");

 audio.push_opus(*p1);
 audio.push_opus(*p3);
 audio.push_opus(*p4);
 expect(audio.stats().fec_recovered == 1, "Piggybacked N-1 FEC recovered dropped frame 2");

 const auto out1 = audio.take_planar(now + 100ms, origin_obs);
 expect(out1 && out1->channels == 2 && out1->planes[0].size() == opus_frames &&
  out1->planes[0][0] == 0.25f && out1->planes[1][0] == -0.25f, "Stereo primary frame decoded");

 const auto out2 = audio.take_planar(now + 100ms, origin_obs + 20'000'000);
 expect(out2 && out2->channels == 2 && out2->planes[0].size() == opus_frames &&
  out2->planes[0][0] == 0.50f && out2->planes[1][0] == -0.50f,
  "FEC-recovered frame 2 emits exact stereo planes");
 expect(audio.stats().concealed_samples == 0, "Zero concealed samples when FEC repairs gap");

 // Privacy mute emits exact zero across both stereo planes.
 const auto p5_bytes = make_csao(0x12345678, 1'080'000, 2, 1, {}, 0, {});
 const auto p6_bytes = make_csao(0x12345678, 1'100'000, 2, 1, {}, 0, {});
 const auto p7_bytes = make_csao(0x12345678, 1'120'000, 2, 1, {}, 0, {});
 audio.push_opus(*parse_opus(p5_bytes.data(), p5_bytes.size(), peer, slot, now + 80ms));
 audio.push_opus(*parse_opus(p6_bytes.data(), p6_bytes.size(), peer, slot, now + 100ms));
 audio.push_opus(*parse_opus(p7_bytes.data(), p7_bytes.size(), peer, slot, now + 120ms));

 const auto out3 = audio.take_planar(now + 200ms, origin_obs + 40'000'000);
 const auto out4 = audio.take_planar(now + 200ms, origin_obs + 60'000'000);
 const auto out5 = audio.take_planar(now + 200ms, origin_obs + 80'000'000);
 expect(out3 && out4 && out5, "Following stereo and muted frames drained");
 expect(out5->channels == 2 &&
  std::all_of(out5->planes[0].begin(), out5->planes[0].end(), [](float x) { return x == 0.0f; }) &&
  std::all_of(out5->planes[1].begin(), out5->planes[1].end(), [](float x) { return x == 0.0f; }),
  "Muted CSAO emits exact zero silence on both stereo planes");
}

void dock_model()
{
 using namespace camsure;
 expect(sanitize_role_name("  Pulpit \n") == "Pulpit", "Dock role trimming");
 expect(effective_camera_label("Cam 1", "") == "Cam 1", "Auto-assigned name preserved when role blank");
 expect(effective_camera_label("Cam 1", "Choir") == "Choir", "Optional role overrides display label");
 expect(format_resolution_tag(3840, 2160) == "4K", "4K badge formatting");
 expect(format_bitrate_tag(6200) == "6.2 Mbps", "Bitrate badge formatting");
 std::vector<FleetCameraSnapshot> cams{
  {"b", "Cam B", "", TallyState::Idle, false, true, false},
  {"a", "Cam A", "Pulpit", TallyState::Program, true, false, true},
 };
 const FleetSummary s = summarize_fleet(cams);
 expect(s.total == 2 && s.on_air == 1 && s.warnings == 1 && s.urgent_replies == 1, "Fleet summary");
 expect(compare_fleet_cameras(cams[1], cams[0], DockSortMode::TallyFirst), "Program sorts ahead of idle");
}

void scene_overrides()
{
 using namespace camsure;
 SceneOverrideRule r;
 r.scene_uuid = "sc-1";
 r.camera_uuid = "cam-a";
 r.trigger = OverrideTrigger::PreviewIfOffAir;
 r.apply_zoom = true;
 r.zoom = 2.5;
 r.zoom_duration_ms = 1200;
 expect(!should_fire_override(r, true, TallyState::Program, true), "Preview override blocked while On Air");
 expect(should_fire_override(r, true, TallyState::Idle, true), "Preview override allowed while Off Air");

 ZoomState z;
 z.ssrc = 7;
 z.status = 0;
 z.nonce = 9;
 z.minimum = 1.0f;
 z.maximum = 4.0f;
 RemoteCapabilities c;
 c.smooth_zoom = true;
 const auto smooth = plan_override_actions(r, z, c, true);
 expect(smooth.commands.size() == 1 && smooth.commands[0].cmd == "zoom_smooth" &&
  smooth.commands[0].val == "2.5000|1200", "Smooth zoom action planned");
 c.smooth_zoom = false;
 const auto fallback = plan_override_actions(r, z, c, true);
 expect(fallback.instant_zoom == std::optional<double>(2.5), "Instant zoom fallback without czsm");
}

void audio_feed_bus()
{
 camsure::AudioFeedBus bus;
 int cam_a_hits = 0, cam_b_hits = 0;
 uint8_t last_ch = 0;
 uint64_t last_ts = 0;
 auto sub_a = bus.subscribe("uuid-a", [&](const camsure::AudioFeedPacket &pkt) {
  ++cam_a_hits;
  last_ch = pkt.channels;
  last_ts = pkt.timestamp_ns;
 });
 auto sub_b = bus.subscribe("uuid-b", [&](const camsure::AudioFeedPacket &) { ++cam_b_hits; });

 std::array<float, 960> left{}, right{};
 left.fill(0.25f);
 right.fill(-0.25f);
 camsure::AudioFeedPacket pkt{};
 pkt.planes[0] = left.data();
 pkt.planes[1] = right.data();
 pkt.frames = 960;
 pkt.sample_rate = 48000;
 pkt.channels = 2;
 pkt.timestamp_ns = 424242ULL;

 bus.publish("uuid-a", pkt);
 expect(cam_a_hits == 1 && cam_b_hits == 0, "AudioFeedBus isolation failed");
 expect(last_ch == 2 && last_ts == 424242ULL, "AudioFeedBus stereo payload mismatch");

 sub_a.reset();
 bus.publish("uuid-a", pkt);
 expect(cam_a_hits == 1, "AudioFeedBus reset did not stop callbacks");
 sub_b.reset();
 expect(bus.subscriber_count("uuid-a") == 0 && bus.subscriber_count("uuid-b") == 0, "AudioFeedBus channel cleanup");
}

void hevc_reassembly_and_nack()
{
 H264Reassembler rx;
 const auto now = Time{};
 auto hevc_rtp = [](uint16_t seq, uint32_t ts, bool marker, std::initializer_list<uint8_t> nal,
                    std::optional<int64_t> pts = {}) {
  return rtp(seq, ts, marker, nal, pts, 97);
 };
 // AP carrying VPS(32)=0x40,0x01, SPS(33)=0x42,0x01, PPS(34)=0x44,0x01 + FU IDR(19)=0x62,0x09 (LayerId=1,TID=1)
 {
  const auto ap = hevc_rtp(1, 0, false, {0x60, 0x01, 0, 3, 0x40, 0x01, 0xAA, 0, 3, 0x42, 0x01, 0xBB, 0, 3, 0x44, 0x01, 0xCC}, 100000);
  expect(!rx.receive(ap.data(), ap.size(), now), "AP params alone should not emit AU");
 }
 {
  const auto fu1 = hevc_rtp(2, 0, false, {0x62, 0x09, 0x93, 0x11, 0x22}, 100000);
  expect(!rx.receive(fu1.data(), fu1.size(), now), "Before HEVC FU end");
 }
 const auto fu2 = hevc_rtp(3, 0, true, {0x62, 0x09, 0x53, 0x33, 0x44}, 100000);
 auto idr = rx.receive(fu2.data(), fu2.size(), now);
 expect(idr && idr->codec == VideoCodec::HEVC && idr->keyframe && idr->discontinuity && idr->pts_us == 100000, "HEVC FU IDR");
 expect(idr->vps == std::vector<uint8_t>({0x40, 0x01, 0xAA}) &&
        idr->sps == std::vector<uint8_t>({0x42, 0x01, 0xBB}) &&
        idr->pps == std::vector<uint8_t>({0x44, 0x01, 0xCC}), "HEVC VPS/SPS/PPS extracted");
 const std::vector<uint8_t> expected_hvcc{0, 0, 0, 6, 0x26, 0x09, 0x11, 0x22, 0x33, 0x44};
 expect(idr->avcc == expected_hvcc, "Length-prefixed HVCC bytes preserving LayerId/TID");

 // Reorder + NACK repair on PT=97
 H264Reassembler rx2;
 RtpReorderBuffer reorder(LatencyProfile::Balanced);
 auto pkt1 = hevc_rtp(1, 0, false, {0x40, 0x01, 0x01}, 200000);
 auto pkt2 = hevc_rtp(2, 0, false, {0x42, 0x01, 0x02}, 200000);
 auto pkt3 = hevc_rtp(3, 0, false, {0x44, 0x01, 0x03}, 200000);
 auto pkt4 = hevc_rtp(4, 0, true, {0x26, 0x01, 0x04}, 200000);
 expect(reorder.push(rx2, pkt1.data(), pkt1.size(), now).empty(), "Initial PT=97 packet");
 expect(reorder.consume_nack_or_telemetry(0x12345678u, now).has_value(), "PT=97 greeting");
 expect(reorder.push(rx2, pkt3.data(), pkt3.size(), now + 4ms).empty(), "Buffered seq 3");
 expect(reorder.push(rx2, pkt4.data(), pkt4.size(), now + 5ms).empty(), "Buffered seq 4");
 const auto nack = reorder.consume_nack_or_telemetry(0x12345678u, now + 7ms);
 expect(nack.has_value(), "PT=97 NACK emitted");
 const auto parsed_nack = parse_nack_request(nack->data(), nack->size());
 expect(parsed_nack && parsed_nack->missing == std::vector<uint16_t>({2}), "PT=97 NACK missing seq 2");
 const auto repaired = reorder.push(rx2, pkt2.data(), pkt2.size(), now + 9ms);
 expect(repaired.size() == 1 && repaired[0].codec == VideoCodec::HEVC && reorder.nack_repaired() == 1, "PT=97 NACK repair");
}
}

int main()
{
 try {
  leases();
  reassembly();
  keyframe_feedback();
  control_v2();
  control_handshake_with_slot();
  microphone_audio();
  reorder_and_nack();
  opus_fec_and_stereo();
  dock_model();
  scene_overrides();
  audio_feed_bus();
  hevc_reassembly_and_nack();
  std::cout << "CamSure wireless lease, H.264/HEVC, CSKF, CSNK, CSC2, PCM, Opus/FEC, dock model, scene overrides, and audio feed bus passed\n";
 } catch (const std::exception &error) {
  std::cerr << error.what() << '\n';
  return 1;
 }
}
