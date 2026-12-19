import Foundation

enum CameraReply: String, CaseIterable, Identifiable {
    case ready = "ready"
    case needAMoment = "moment"
    case cantGetShot = "cant"
    case needHelp = "help"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .ready: return "Ready"
        case .needAMoment: return "Need a moment"
        case .cantGetShot: return "Can’t get shot"
        case .needHelp: return "Need help"
        }
    }
}

enum CueTiming: String {
    case nextShot = "next"
    case moveNow = "now"
    case instruction = "cue"

    var label: String {
        switch self {
        case .nextShot: return "NEXT SHOT"
        case .moveNow: return "MOVE NOW"
        case .instruction: return "CUE"
        }
    }
}

struct ShotCue: Equatable {
    let id: UInt32
    let timing: CueTiming
    let text: String

    static func decode(_ raw: String?) -> ShotCue? {
        guard let raw else { return nil }
        let parts = raw.split(separator: "|", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count == 3 else { return nil }
        guard let id = UInt32(parts[0]), id >= 1 else { return nil }
        guard let timing = CueTiming(rawValue: String(parts[1])) else { return nil }
        let text = ControlProtocolV2.sanitizeValue(String(parts[2]), maxBytes: 64)
        guard !text.isEmpty else { return nil }
        return ShotCue(id: id, timing: timing, text: text)
    }
}

struct CrewSnapshot: Equatable {
    var session: Int64 = 0
    var cue: ShotCue? = nil
    var reply: CameraReply? = nil
}

final class CrewMessages {
    private let lock = NSLock()
    private var snapshot = CrewSnapshot()
    private let changed: (CrewSnapshot) -> Void

    init(changed: @escaping (CrewSnapshot) -> Void) {
        self.changed = changed
    }

    func update(session: Int64, cue: ShotCue?) {
        let publishValue: CrewSnapshot?
        lock.lock()
        if snapshot.session != session || snapshot.cue != cue {
            snapshot = CrewSnapshot(session: session, cue: cue, reply: nil)
            publishValue = snapshot
        } else {
            publishValue = nil
        }
        lock.unlock()
        if let value = publishValue { changed(value) }
    }

    func reply(expected: CrewSnapshot, response: CameraReply) -> Bool {
        let publishValue: CrewSnapshot?
        lock.lock()
        if expected.session == 0 || expected.session != snapshot.session || expected.cue != snapshot.cue {
            lock.unlock()
            return false
        }
        snapshot.reply = response
        publishValue = snapshot
        lock.unlock()
        if let value = publishValue { changed(value) }
        return true
    }

    func statusFields() -> [String: String] {
        lock.lock()
        let current = snapshot
        lock.unlock()
        var fields: [String: String] = ["crew_v": "1"]
        if let cue = current.cue {
            fields["cue_seen"] = String(cue.id)
        }
        if let reply = current.reply {
            fields["cue_reply"] = reply.rawValue
            fields["cue_reply_to"] = String(current.cue?.id ?? 0)
        }
        return fields
    }
}
