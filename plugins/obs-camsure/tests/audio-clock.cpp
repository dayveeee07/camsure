// SPDX-License-Identifier: GPL-2.0-or-later
#include "stream-clock.hpp"
#include <stdexcept>
#include <cstdio>
static void require(bool ok) { if (!ok) throw std::runtime_error("Audio clock invariant failed"); }
int main() {
 camsure::StreamClock first, second;
 require(!first.map(1, 100));
 first.anchor(1, 100, 1000000);
 require(first.map(1, 500) == 1400000);
 first.anchor(1, 500, 9000000); // video decoder recovery cannot shift the shared clock
 require(first.map(1, 500) == 1400000);
 require(!first.map(1, 99) && !first.map(2, 500));
 second.anchor(1, 100, 5000000);
 require(second.map(1, 500) == 5400000 && first.map(1, 500) == 1400000);
 first.anchor(2, 20, 8000000);
 require(!first.map(1, 500) && first.map(2, 40) == 8020000);
 require(!first.map(2, INT64_MAX));
 first.reset(); require(!first.map(2, 40));
 first.anchor(2, 40, 9000000); require(first.map(2, 40) == 9000000);
 std::puts("PASS: shared A/V epoch clock, reset stability, stale epoch rejection, source isolation and overflow bounds.");
}
