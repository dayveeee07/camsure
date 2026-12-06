package com.camsure.profiler.control

enum class CameraReply(val wire: String, val label: String) {
    READY("ready", "Ready"),
    NEED_A_MOMENT("moment", "Need a moment"),
    CANT_GET_SHOT("cant", "Can’t get shot"),
    NEED_HELP("help", "Need help")
}

enum class CueTiming { NEXT_SHOT, MOVE_NOW, INSTRUCTION }

data class ShotCue(val id: Long, val timing: CueTiming, val text: String) {
    companion object {
        fun decode(raw: String?): ShotCue? {
            val parts = raw?.split('|', limit = 3) ?: return null
            if (parts.size != 3) return null
            val id = parts[0].toLongOrNull()?.takeIf { it in 1..0xffff_ffffL } ?: return null
            val timing = when (parts[1]) {
                "next" -> CueTiming.NEXT_SHOT
                "now" -> CueTiming.MOVE_NOW
                "cue" -> CueTiming.INSTRUCTION
                else -> return null
            }
            val text = ControlProtocolV2.sanitizeValue(parts[2], 64).takeIf { it.isNotBlank() } ?: return null
            return ShotCue(id, timing, text)
        }
    }
}

data class CrewSnapshot(
    val session: Long = 0L,
    val cue: ShotCue? = null,
    val reply: CameraReply? = null
)

/** Keeps the latest reply bound to this phone connection and the cue shown when it was selected. */
internal class CrewMessages(private val changed: (CrewSnapshot) -> Unit) {
    private var snapshot = CrewSnapshot()

    @Synchronized
    fun update(session: Long, cue: ShotCue?) {
        if (snapshot.session != session || snapshot.cue != cue) publish(CrewSnapshot(session, cue))
    }

    @Synchronized
    fun reply(expected: CrewSnapshot, response: CameraReply): Boolean {
        if (expected.session == 0L || expected.session != snapshot.session || expected.cue != snapshot.cue) return false
        publish(snapshot.copy(reply = response))
        return true
    }

    @Synchronized
    fun statusFields(): Map<String, String> = buildMap {
        put("crew_v", "1")
        snapshot.cue?.let { put("cue_seen", it.id.toString()) }
        snapshot.reply?.let {
            put("cue_reply", it.wire)
            put("cue_reply_to", (snapshot.cue?.id ?: 0L).toString())
        }
    }

    private fun publish(value: CrewSnapshot) {
        snapshot = value
        changed(value)
    }
}
