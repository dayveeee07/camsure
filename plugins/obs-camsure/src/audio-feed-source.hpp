// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

namespace camsure {
void register_audio_feed_source(const char *(*get_name_fn)(void *));
}
