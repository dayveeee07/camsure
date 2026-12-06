// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <charconv>
#include <chrono>
#include <cstdint>
#include <string>
#include <string_view>

namespace camsure {

enum class CueMode { Clear, NextShot, MoveNow, Instruction };

struct ShotCue {
 uint32_t id = 0;
 CueMode mode = CueMode::Clear;
 std::string text;
};

struct CrewStatus {
 bool supported = false;
 uint32_t seen = 0;
 uint32_t reply_to = 0;
 std::string reply;
 ShotCue outgoing;
};

template<typename Lookup>
CrewStatus read_crew_status(Lookup field)
{
 CrewStatus status;
 const auto *version = field("crew_v");
 if (!version || *version != "1") return status;
 status.supported = true;
 const auto read_id = [&field](const char *key) {
  uint32_t id = 0;
  const auto *value = field(key);
  if (!value) return id;
  const auto end = value->data() + value->size();
  const auto result = std::from_chars(value->data(), end, id);
  return result.ec == std::errc{} && result.ptr == end ? id : 0u;
 };
 status.seen = read_id("cue_seen");
 status.reply_to = read_id("cue_reply_to");
 if (const auto *reply = field("cue_reply")) {
  if (*reply == "ready" || *reply == "moment" || *reply == "cant" || *reply == "help")
   status.reply = *reply;
 }
 return status;
}

// Accessed under the receiver's existing per-source control lock.
class CrewChannel {
 using Clock = std::chrono::steady_clock;
 uint32_t sequence = 0;
 uint64_t phone_nonce = 0;
 ShotCue current;
 std::string wire;
 Clock::time_point expires = Clock::time_point::max();

public:
 uint32_t set(CueMode mode, const std::string &text, uint64_t nonce)
 {
  if (mode == CueMode::Clear) {
   clear();
   return 1;
  }
  if (text.empty() || !nonce) return 0;
  if (++sequence == 0) ++sequence;
  phone_nonce = nonce;
  current = {sequence, mode, text};
  const char *timing = mode == CueMode::MoveNow ? "|now|" : mode == CueMode::NextShot ? "|next|" : "|cue|";
  wire = std::to_string(sequence) + timing + text;
  expires = mode == CueMode::MoveNow ? Clock::now() + std::chrono::seconds(15) : Clock::time_point::max();
  return sequence;
 }

 std::string_view for_phone(uint64_t nonce) const
 {
  if (!nonce || nonce != phone_nonce || Clock::now() >= expires) return {};
  return wire;
 }

 ShotCue outgoing(uint64_t nonce) const
 {
  return for_phone(nonce).empty() ? ShotCue{} : current;
 }

 void clear() { wire.clear(); current = {}; }
};
}
