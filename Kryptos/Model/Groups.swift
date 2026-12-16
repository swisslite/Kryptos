import Foundation
import LibSignalClient
import CipherCore

struct DayKey: Codable, Equatable, Sendable {
    var day: Int64
    var key: Data
}

struct GroupEpoch: Codable, Equatable, Sendable {
    var epoch: Int64
    var state: Data
    var days: [DayKey]
}

struct GroupInvite: Codable, Equatable, Sendable {
    var code: String
    var createdAt: Int64
    var approved: [String] = []
}

extension GroupInvite {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        code = try c.decode(String.self, forKey: .code)
        createdAt = try c.decode(Int64.self, forKey: .createdAt)
        approved = try c.decodeIfPresent([String].self, forKey: .approved) ?? []
    }
}

struct GroupRequest: Codable, Equatable, Sendable {
    var fingerprint: String
    var name: String
    var at: Int64
    var approved = false
    var code = ""
}

extension GroupRequest {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        fingerprint = try c.decode(String.self, forKey: .fingerprint)
        name = try c.decode(String.self, forKey: .name)
        at = try c.decode(Int64.self, forKey: .at)
        approved = try c.decodeIfPresent(Bool.self, forKey: .approved) ?? false
        code = try c.decodeIfPresent(String.self, forKey: .code) ?? ""
    }
}

struct OwnChain: Codable, Equatable, Sendable {
    var epoch: Int64
    var day: Int64
    var distribution: Data
    var sent = 0
}

extension OwnChain {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        epoch = try c.decode(Int64.self, forKey: .epoch)
        day = try c.decode(Int64.self, forKey: .day)
        distribution = try c.decode(Data.self, forKey: .distribution)
        sent = try c.decodeIfPresent(Int.self, forKey: .sent) ?? 0
    }
}

struct GroupRecord: Codable, Equatable, Sendable {
    static let active = 0
    static let left = 1
    static let closed = 2

    var id: String
    var epochs: [GroupEpoch]
    var status = GroupRecord.active
    var myName = ""
    var names: [String: String] = [:]
    var invites: [GroupInvite] = []
    var requests: [GroupRequest] = []
    var removals: [String] = []
    var departures: [String] = []
    var rename: String?
    var closing = false
    var rekey = false
    var updates: [String] = []
    var chains: [OwnChain] = []
    var restored = false
}

extension GroupRecord {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        epochs = try c.decode([GroupEpoch].self, forKey: .epochs)
        status = try c.decodeIfPresent(Int.self, forKey: .status) ?? GroupRecord.active
        myName = try c.decodeIfPresent(String.self, forKey: .myName) ?? ""
        names = try c.decodeIfPresent([String: String].self, forKey: .names) ?? [:]
        invites = try c.decodeIfPresent([GroupInvite].self, forKey: .invites) ?? []
        requests = try c.decodeIfPresent([GroupRequest].self, forKey: .requests) ?? []
        removals = try c.decodeIfPresent([String].self, forKey: .removals) ?? []
        departures = try c.decodeIfPresent([String].self, forKey: .departures) ?? []
        rename = try c.decodeIfPresent(String.self, forKey: .rename)
        closing = try c.decodeIfPresent(Bool.self, forKey: .closing) ?? false
        rekey = try c.decodeIfPresent(Bool.self, forKey: .rekey) ?? false
        updates = try c.decodeIfPresent([String].self, forKey: .updates) ?? []
        chains = try c.decodeIfPresent([OwnChain].self, forKey: .chains) ?? []
        restored = try c.decodeIfPresent(Bool.self, forKey: .restored) ?? false
    }
}

struct PendingJoin: Codable, Equatable, Sendable {
    var owner: String
    var code: String
    var at: Int64
    var name: String
}

struct GroupArchive: Codable, Equatable, Sendable {
    var groups: [GroupRecord] = []
    var joins: [PendingJoin] = []

    init(groups: [GroupRecord] = [], joins: [PendingJoin] = []) {
        self.groups = groups
        self.joins = joins
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        groups = try c.decodeIfPresent([GroupRecord].self, forKey: .groups) ?? []
        joins = try c.decodeIfPresent([PendingJoin].self, forKey: .joins) ?? []
    }

    init(json: String) throws {
        self = try JSONDecoder().decode(GroupArchive.self, from: Data(json.utf8))
    }

    func json() throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return String(decoding: try encoder.encode(self), as: UTF8.self)
    }
}

struct GroupMemberView: Identifiable, Equatable, Sendable {
    let fingerprint: String
    let me: Bool
    let owner: Bool

    var id: String { fingerprint }
}

struct GroupView: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let owner: String
    let isOwner: Bool
    let status: Int
    let members: [GroupMemberView]
    let names: [String: String]
    let requests: [GroupRequest]
    let removals: [String]
    let departures: [String]
    let updatePending: Bool
    let canResend: Bool
    let keysAgeDays: Int64

    var chat: String { ChatID.group(id) }
    var active: Bool { status == GroupRecord.active }
}

struct PendingJoinView: Identifiable, Equatable, Sendable {
    let owner: String
    let code: String
    let at: Int64

    var id: String { owner + code }
}

enum ChatID {
    private static let prefix = "g:"

    static func group(_ id: String) -> String { prefix + id }

    static func groupOf(_ chat: String?) -> String? {
        guard let chat, chat.hasPrefix(prefix) else { return nil }
        return String(chat.dropFirst(prefix.count))
    }
}

enum GroupEvents {
    static let created = "created"
    static let joined = "joined"
    static let added = "added:"
    static let removed = "removed:"
    static let left = "left:"
    static let closed = "closed"
    static let rekeyed = "rekeyed"

    static func of(_ change: GroupWire.Change) -> [String] {
        var out: [String] = []
        if change.first { out.append(joined) }
        if !change.first && !change.added.isEmpty { out.append(added + change.added.joined(separator: ",")) }
        if !change.removed.isEmpty { out.append(removed + change.removed.joined(separator: ",")) }
        if change.closed { out.append(closed) }
        if out.isEmpty { out.append(rekeyed) }
        return out
    }
}

enum GroupError: Error, Equatable {
    case notMember
    case full
    case ownInvite
    case unreachable(String)
    case tooManyInvites
}

enum GroupWire {
    static let maxRequests = 20
    private static let maxInvites = 32
    private static let maxPending = 16
    private static let chainLimit = 1000
    private static let senderKeyBudget = 1 << 20
    private static let restoreJump: Int64 = 1000
    private static let rotationDays: Int64 = 7
    private static let ctx = NullContext()

    struct Me {
        let identity: IdentityKeyPair
        let fingerprint: String
        let key: Data
        let address: ProtocolAddress

        init(_ identity: IdentityKeyPair) throws {
            self.identity = identity
            fingerprint = SignalFormat.hex(identity.identityKey.serialize())
            key = identity.publicKey.keyBytes
            address = try ProtocolAddress(name: fingerprint, deviceId: 1)
        }

        func sign(_ message: Data) -> Data { identity.privateKey.generateSignature(message: message) }
    }

    struct Change: Sendable {
        let group: String
        let added: [String]
        let removed: [String]
        let first: Bool
        let closed: Bool
    }

    enum Outcome: Sendable {
        case text(group: String, sender: String, name: String, text: String, change: Change? = nil)
        case epoch(Change)
        case request(group: String, fingerprint: String, name: String, approved: Bool)
        case left(group: String, fingerprint: String, fresh: Bool)

        var group: String {
            switch self {
            case .text(let group, _, _, _, _), .request(let group, _, _, _), .left(let group, _, _): return group
            case .epoch(let change): return change.group
            }
        }
    }

    struct Sealing: Sendable {
        let body: Data
        let mask: Data
        var prefix = Data()
    }

    struct Update: Sendable {
        let tokens: [Data]
        let change: Change
    }

    struct FileMatch: Sendable {
        let group: String
        let sender: String
        let id: Data
        let message: Data
        fileprivate let epoch: Int64
        fileprivate let state: GroupFormat.State
        fileprivate let day: Int64
        fileprivate let key: Data
        fileprivate let signer: GroupFormat.Sender
        fileprivate let file: Data
    }

    private struct Candidate {
        let record: GroupRecord
        let epoch: GroupEpoch
        let state: GroupFormat.State
        let day: Int64
        let key: Data
    }

    private struct NoRoom: Error {}

    private struct Draft {
        let record: GroupRecord
        let state: GroupFormat.State
        let members: [Data]
        let next: Int64
        let today: Int64
        let stateBytes: Data
        let dayKey: Data
        let sealedState: Data
        let recipients: [String]
        let codes: [String: String]
    }

    private struct Admitted {
        let fingerprint: String
        let name: String
        var plain: Data
    }

    static func nowMillis() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded(.down)) }

    static func fingerprintOf(_ member: Data) -> String { SignalFormat.hex(Data([0x05]) + member) }

    static func adopted(_ requests: [GroupRequest], _ change: Change, contacts: [Contact]) -> [Contact] {
        let joined = Set(change.added)
        return requests.filter { request in
            request.approved && joined.contains(request.fingerprint) && !contacts.contains { $0.fingerprint == request.fingerprint }
        }.map {
            Contact(fingerprint: $0.fingerprint, displayName: memberLabel($0.fingerprint, contacts: [], names: [$0.fingerprint: $0.name]))
        }
    }

    static func memberLabel(_ fingerprint: String, contacts: [Contact], names: [String: String]) -> String {
        if let contact = contacts.first(where: { $0.fingerprint == fingerprint }) { return contact.displayName }
        let tag = String(fingerprint.dropFirst(2).prefix(8))
        guard let declared = names[fingerprint], !declared.isEmpty else { return tag }
        return "\(declared) (\(tag))"
    }

    static func memberKey(_ fingerprint: String) -> Data? {
        guard let bytes = SignalFormat.bytes(fingerprint), let key = try? PublicKey(bytes) else { return nil }
        return key.keyBytes
    }

    static func current(_ record: GroupRecord) throws -> GroupEpoch {
        guard let epoch = record.epochs.max(by: { $0.epoch < $1.epoch }) else { throw CipherError.malformed }
        return epoch
    }

    static func state(_ epoch: GroupEpoch) throws -> GroupFormat.State {
        guard let state = GroupFormat.decodeState(epoch.state) else { throw CipherError.malformed }
        return state
    }

    static func currentState(_ record: GroupRecord) -> GroupFormat.State? {
        try? state(current(record))
    }

    static func owns(_ record: GroupRecord, me: Me) -> Bool {
        currentState(record)?.owner == me.key
    }

    private static func address(_ fingerprint: String) throws -> ProtocolAddress {
        try ProtocolAddress(name: fingerprint, deviceId: 1)
    }

    private static func verify(_ member: Data, _ message: Data, _ signature: Data) -> Bool {
        guard let key = try? PublicKey(Data([0x05]) + member) else { return false }
        return (try? key.verifySignature(message: message, signature: signature)) ?? false
    }

    private static func date(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

    private static func dayKeys(_ epoch: GroupEpoch, first: Int64, last: Int64) -> [Int64: Data] {
        let anchors = epoch.days.sorted { $0.day < $1.day }
        guard let start = anchors.last(where: { $0.day <= first }) ?? anchors.first else { return [:] }
        let byDay = Dictionary(anchors.map { ($0.day, $0.key) }, uniquingKeysWith: { kept, _ in kept })
        var out: [Int64: Data] = [:]
        var day = start.day
        var key = start.key
        while day <= last {
            if let anchor = byDay[day] { key = anchor }
            if day >= first { out[day] = key }
            key = GroupFormat.nextDay(key)
            day += 1
        }
        return out
    }

    private static func dayKey(_ epoch: GroupEpoch, day: Int64) -> Data? {
        guard let anchor = epoch.days.filter({ $0.day <= day }).max(by: { $0.day < $1.day }) else { return nil }
        return GroupFormat.advance(anchor.key, steps: day - anchor.day)
    }

    private static func anchored(_ epoch: GroupEpoch, day: Int64, key: Data) -> GroupEpoch {
        guard !epoch.days.contains(where: { $0.day == day }) else { return epoch }
        var next = epoch
        next.days = (epoch.days + [DayKey(day: day, key: key)]).sorted { $0.day < $1.day }
        return next
    }

    private static func withEpoch(_ record: GroupRecord, _ epoch: GroupEpoch) -> GroupRecord {
        var next = record
        next.epochs = record.epochs.map { $0.epoch == epoch.epoch ? epoch : $0 }
        return next
    }

    private static func isLive(_ at: Int64, now: Int64) -> Bool {
        let age = now - at
        return age >= 0 && age < GroupFormat.inviteLifetimeMillis
    }

    private static func liveInvites(_ record: GroupRecord, now: Int64) -> [GroupInvite] {
        record.invites.filter { isLive($0.createdAt, now: now) }
    }

    private static func owned(_ store: PersistentSignalStore, _ me: Me, _ id: String) throws -> GroupRecord {
        guard let record = store.groupRecord(id), record.status == GroupRecord.active,
              let state = currentState(record), state.owner == me.key, !state.closed else { throw GroupError.notMember }
        return record
    }

    private static func dropChains(_ store: PersistentSignalStore, _ me: Me, _ chains: [OwnChain]) throws {
        for chain in chains {
            guard let id = try? SenderKeyDistributionMessage(bytes: chain.distribution).distributionId else { continue }
            try store.removeSenderKey(me.address, distributionId: id)
        }
    }

    static func create(_ store: PersistentSignalStore, me: Me, name: String, myName: String, now: Int64) throws -> GroupRecord {
        let id = randomBytes(GroupFormat.idSize)
        let day = GroupFormat.dayOf(now)
        let body = try GroupFormat.stateBody(group: id, epoch: 1, previous: Data(count: GroupFormat.hashSize), startDay: day,
                                             flags: 0, name: GroupFormat.cleanName(name), members: [me.key])
        let state = body + me.sign(GroupFormat.stateSigningMessage(body))
        let record = GroupRecord(id: SignalFormat.hex(id),
                                 epochs: [GroupEpoch(epoch: 1, state: state,
                                                     days: [DayKey(day: day, key: randomBytes(GroupFormat.dayKeySize))])],
                                 myName: GroupFormat.cleanName(myName))
        try store.storeGroupRecord(record)
        return record
    }

    static func invite(_ store: PersistentSignalStore, me: Me, id: String, approved: [String], bundle: Data,
                       now: Int64) throws -> String {
        var record = try owned(store, me, id)
        let live = liveInvites(record, now: now)
        guard live.count < maxInvites else { throw GroupError.tooManyInvites }
        let code = randomBytes(GroupFormat.codeSize)
        var unique: [String] = []
        for fingerprint in approved where !unique.contains(fingerprint) { unique.append(fingerprint) }
        record.invites = live + [GroupInvite(code: SignalFormat.hex(code), createdAt: now, approved: unique)]
        try store.storeGroupRecord(record)
        return try GroupFormat.encodeInvite(code: code, bundle: bundle)
    }

    static func join(_ store: PersistentSignalStore, me: Me, invite: GroupFormat.Invite, owner: String, myName: String,
                     now: Int64) throws -> Data {
        let ownerAddress = try address(owner)
        try PeerSessions.ensure(peer: ownerAddress, me: me.address, store: store)
        let name = GroupFormat.cleanName(myName)
        let ciphertext = try signalEncrypt(message: try GroupFormat.encodeJoin(code: invite.code, name: name),
                                           for: ownerAddress, localAddress: me.address, sessionStore: store,
                                           identityStore: store, context: ctx)
        guard let ownerKey = SignalFormat.bytes(owner) else { throw CipherError.invalidInput }
        let type = ciphertext.messageType.rawValue
        let key = type == CiphertextMessage.MessageType.preKey.rawValue
            ? GroupFormat.inviteKey(code: invite.code, ownerKey: ownerKey)
            : try SignalWire.pairSecret(store: store, myFingerprint: me.fingerprint, peerFingerprint: owner)
        guard let body = GroupFormat.frameControl(ciphertext.serialize()) else { throw CipherError.invalidInput }
        let raw = try WireFormat.seal(body, type: type, deflate: false, padded: false, pairKey: key, control: true)
        let code = SignalFormat.hex(invite.code)
        let joins = store.pendingJoins().filter { !($0.owner == owner && $0.code == code) }
            + [PendingJoin(owner: owner, code: code, at: now, name: name)]
        try store.storePendingJoins(Array(joins.suffix(maxPending)))
        return raw
    }

    static func cancelJoin(_ store: PersistentSignalStore, owner: String, code: String) throws {
        try store.storePendingJoins(store.pendingJoins().filter { !($0.owner == owner && $0.code == code) })
    }

    static func open(_ raw: Data, me: Me, peers: [String], owners: [String], secret: (String) -> Data?, now: Int64,
                     store initial: PersistentSignalStore, reload: () -> PersistentSignalStore) throws -> Outcome? {
        var store = initial
        var failure: Error?
        func attempt(_ body: (PersistentSignalStore) throws -> Outcome?) throws -> Outcome? {
            do {
                return try body(store)
            } catch {
                if store.hadStaleConflict || error is PersistentSignalStore.PersistError { throw error }
                if store.needsReload { store = reload() }
                if failure == nil { failure = error }
                return nil
            }
        }
        let welcomes: [(join: PendingJoin, key: Data)] = store.pendingJoins().compactMap { join in
            guard let pair = secret(join.owner), let code = SignalFormat.bytes(join.code) else { return nil }
            return (join, GroupFormat.welcomeKey(pairKey: pair, code: code))
        }
        func control(in tail: Data, from senders: [String]) throws -> Outcome? {
            for sender in senders {
                guard let key = secret(sender), case .control(let type, let body) = WireFormat.open(tail, pairKey: key) else {
                    continue
                }
                if let outcome = try attempt({ try openControl($0, me, sender, type, body, raw, now, nil) }) { return outcome }
            }
            for welcome in welcomes {
                guard case .control(let type, let body) = WireFormat.open(tail, pairKey: welcome.key) else { continue }
                if let outcome = try attempt({ try openControl($0, me, welcome.join.owner, type, body, raw, now, welcome.join) }) {
                    return outcome
                }
            }
            return nil
        }
        if let outcome = try control(in: raw, from: peers) { return outcome }
        let end = min(raw.count, GroupFormat.maxMembers * GroupFormat.slotSize)
        var offset = GroupFormat.slotSize
        while offset < end {
            if let outcome = try control(in: Data(raw.suffix(from: raw.startIndex + offset)), from: owners) { return outcome }
            offset += GroupFormat.slotSize
        }
        if let outcome = try attempt({ try openGroup($0, me, raw, now) }) { return outcome }
        if let outcome = try attempt({ try openInvite($0, me, raw, now) }) { return outcome }
        if let failure { throw failure }
        return nil
    }

    private static func openControl(_ store: PersistentSignalStore, _ me: Me, _ peer: String, _ type: UInt8, _ body: Data,
                                    _ raw: Data, _ now: Int64, _ welcome: PendingJoin?) throws -> Outcome? {
        guard let message = GroupFormat.unframeControl(body) else { throw CipherError.malformed }
        return try PeerSessions.open(type: type, body: message, peer: try address(peer), me: me.address, store: store) {
            plain -> Outcome? in
            switch GroupFormat.decodeControl(plain) {
            case .join(let code, let name)?:
                guard welcome == nil else { throw CipherError.malformed }
                return try acceptJoin(store, me, peer, code, name, now)
            case .epoch(let epoch, let day, let dayKey, let stateOffset, let messageOffset)?:
                return try acceptEpoch(store, me, peer, epoch, day, dayKey, stateOffset, messageOffset, raw, now, welcome)
            case nil:
                throw CipherError.unsupportedFormat
            }
        }
    }

    private static func openInvite(_ store: PersistentSignalStore, _ me: Me, _ raw: Data, _ now: Int64) throws -> Outcome? {
        let myKey = me.identity.identityKey.serialize()
        let preKeyType = CiphertextMessage.MessageType.preKey.rawValue
        for record in store.groupRecords() where record.status == GroupRecord.active && owns(record, me: me) {
            for invite in liveInvites(record, now: now) {
                guard let code = SignalFormat.bytes(invite.code),
                      case .control(let type, let body) = WireFormat.open(raw, pairKey: GroupFormat.inviteKey(code: code, ownerKey: myKey)),
                      type == preKeyType,
                      let message = GroupFormat.unframeControl(body),
                      let prekey = try? PreKeySignalMessage(bytes: message) else { continue }
                let peer = SignalFormat.hex(prekey.identityKey.serialize())
                if peer == me.fingerprint { continue }
                return try PeerSessions.open(type: preKeyType, body: message, peer: try address(peer), me: me.address,
                                             store: store) { plain -> Outcome? in
                    guard case .join(let joinCode, let name)? = GroupFormat.decodeControl(plain) else {
                        throw CipherError.unsupportedFormat
                    }
                    guard joinCode == code else { throw CipherError.malformed }
                    guard let outcome = try acceptJoin(store, me, peer, joinCode, name, now) else {
                        throw CipherError.decryptionFailed
                    }
                    return outcome
                }
            }
        }
        return nil
    }

    private static func acceptJoin(_ store: PersistentSignalStore, _ me: Me, _ peer: String, _ code: Data, _ name: String,
                                   _ now: Int64) throws -> Outcome? {
        let codeHex = SignalFormat.hex(code)
        guard let key = memberKey(peer) else { return nil }
        for record in store.groupRecords() where record.status == GroupRecord.active {
            guard let state = currentState(record), state.owner == me.key, !state.closed,
                  let invite = liveInvites(record, now: now).first(where: { $0.code == codeHex }) else { continue }
            if state.contains(key) { return nil }
            let clean = GroupFormat.cleanName(name)
            let existing = record.requests.first { $0.fingerprint == peer }
            let approved = invite.approved.contains(peer) || existing?.approved == true
            var next = record
            if existing != nil {
                next.requests = record.requests.map {
                    guard $0.fingerprint == peer else { return $0 }
                    var request = $0
                    request.name = clean
                    request.approved = approved
                    request.code = codeHex
                    return request
                }
            } else if record.requests.count >= maxRequests {
                throw CipherError.decryptionFailed
            } else {
                next.requests = record.requests
                    + [GroupRequest(fingerprint: peer, name: clean, at: now, approved: approved, code: codeHex)]
            }
            try store.storeGroupRecord(next)
            return .request(group: record.id, fingerprint: peer, name: clean, approved: approved)
        }
        throw CipherError.decryptionFailed
    }

    private static func acceptEpoch(_ store: PersistentSignalStore, _ me: Me, _ owner: String, _ epochNumber: Int64,
                                    _ day: Int64, _ dayKey: Data, _ stateOffset: Int, _ messageOffset: Int?, _ raw: Data,
                                    _ now: Int64, _ welcome: PendingJoin?) throws -> Outcome? {
        let end = messageOffset ?? raw.count
        guard stateOffset > 0, stateOffset < end, end <= raw.count else { throw CipherError.malformed }
        let sealed = Data(raw[(raw.startIndex + stateOffset) ..< (raw.startIndex + end)])
        guard case .group(let body) = WireFormat.open(sealed, pairKey: GroupFormat.stateKey(dayKey)) else {
            throw CipherError.malformed
        }
        guard let state = GroupFormat.decodeState(body) else { throw CipherError.unsupportedFormat }
        let change = try applyEpoch(store, me, owner, epochNumber, day, dayKey, state, body, now, welcome)
        guard let messageOffset else { return change.map(Outcome.epoch) }
        return try carriedText(store, me, state, body, day, dayKey, Data(raw.suffix(from: raw.startIndex + messageOffset)),
                               change)
    }

    private static func applyEpoch(_ store: PersistentSignalStore, _ me: Me, _ owner: String, _ epochNumber: Int64,
                                   _ day: Int64, _ dayKey: Data, _ state: GroupFormat.State, _ body: Data, _ now: Int64,
                                   _ welcome: PendingJoin?) throws -> Change? {
        guard let ownerKey = memberKey(owner) else { throw CipherError.malformed }
        let today = GroupFormat.dayOf(now)
        guard state.owner == ownerKey, state.epoch == epochNumber,
              verify(ownerKey, state.signedMessage(), state.signature),
              day >= state.startDay, day <= today + GroupFormat.futureDays, state.contains(me.key) else {
            throw CipherError.malformed
        }
        let id = SignalFormat.hex(state.group)
        let epoch = GroupEpoch(epoch: state.epoch, state: body, days: [DayKey(day: day, key: dayKey)])
        let status = state.closed ? GroupRecord.closed : GroupRecord.active
        var joins = store.pendingJoins()
        guard let record = store.groupRecord(id) else {
            let candidates = welcome.map { [$0] } ?? joins.filter { $0.owner == owner }
            guard candidates.count == 1, let join = candidates.first, let index = joins.firstIndex(of: join) else { return nil }
            joins.remove(at: index)
            try store.storePendingJoins(joins)
            try store.storeGroupRecord(GroupRecord(id: id, epochs: [epoch], status: status, myName: join.name))
            let others = state.members.filter { $0 != me.key }.map(fingerprintOf)
            return Change(group: id, added: others, removed: [], first: true, closed: state.closed)
        }
        guard let known = try? current(record), let knownState = try? self.state(known),
              knownState.owner == ownerKey, record.status != GroupRecord.left else { return nil }
        if state.epoch <= known.epoch {
            guard let same = record.epochs.first(where: { $0.epoch == state.epoch }) else {
                if linked(record, state, body) {
                    var next = record
                    next.epochs = (record.epochs + [epoch]).sorted { $0.epoch < $1.epoch }
                    try store.storeGroupRecord(next)
                }
                return nil
            }
            guard same.state == body, !same.days.contains(where: { $0.day <= day }) else { return nil }
            var updated = same
            updated.days = (same.days + [DayKey(day: day, key: dayKey)]).sorted { $0.day < $1.day }
            try store.storeGroupRecord(withEpoch(record, updated))
            return nil
        }
        if state.epoch == known.epoch + 1 && state.previous != knownState.hash() { return nil }
        let added = state.members.filter { !knownState.contains($0) && $0 != me.key }.map(fingerprintOf)
        let removed = knownState.members.filter { !state.contains($0) }.map(fingerprintOf)
        try dropChains(store, me, record.chains)
        if let welcome, let index = joins.firstIndex(of: welcome) {
            joins.remove(at: index)
            try store.storePendingJoins(joins)
        }
        var next = record
        next.epochs.append(epoch)
        next.status = status
        next.chains = []
        next.departures = record.departures.filter { memberKey($0).map(state.contains) ?? false }
        try store.storeGroupRecord(next)
        return Change(group: id, added: added, removed: removed, first: false, closed: state.closed)
    }

    private static func linked(_ record: GroupRecord, _ state: GroupFormat.State, _ stateBytes: Data) -> Bool {
        let before = record.epochs.first { $0.epoch == state.epoch - 1 }
        let after = record.epochs.first { $0.epoch == state.epoch + 1 }.flatMap { GroupFormat.decodeState($0.state) }
        return (before.map { state.previous == GroupFormat.hash($0.state) } ?? true)
            && (after.map { $0.previous == GroupFormat.hash(stateBytes) } ?? true)
    }

    private static func carriedText(_ store: PersistentSignalStore, _ me: Me, _ state: GroupFormat.State, _ stateBytes: Data,
                                    _ day: Int64, _ dayKey: Data, _ message: Data, _ change: Change?) throws -> Outcome {
        let id = SignalFormat.hex(state.group)
        guard let record = store.groupRecord(id), record.status != GroupRecord.left,
              let epoch = record.epochs.first(where: { $0.epoch == state.epoch && $0.state == stateBytes }),
              case .group(let body) = WireFormat.open(message, pairKey: GroupFormat.maskKey(dayKey)) else {
            throw CipherError.malformed
        }
        let container = try GroupFormat.decodeContainer(body)
        guard container.sender?.index == 0, container.leave == nil,
              case .text(_, let sender, let name, let text, _)? = try receive(store, me, id, epoch.epoch, state, day, dayKey,
                                                                              container) else {
            throw CipherError.malformed
        }
        return .text(group: id, sender: sender, name: name, text: text, change: change)
    }

    private static func forEachCandidate<T>(_ store: PersistentSignalStore, _ now: Int64,
                                           _ body: (Candidate) throws -> T?) rethrows -> T? {
        let today = GroupFormat.dayOf(now)
        let floor = today - GroupFormat.retentionDays
        for record in store.groupRecords() {
            for epoch in record.epochs.sorted(by: { $0.epoch > $1.epoch }) {
                guard let earliest = epoch.days.map(\.day).min(), let state = GroupFormat.decodeState(epoch.state) else { continue }
                let first = max(state.startDay, floor, earliest)
                let last = today + GroupFormat.futureDays
                if first > last { continue }
                let keys = dayKeys(epoch, first: first, last: last)
                for day in order(first: first, last: last, today: today) {
                    guard let key = keys[day] else { continue }
                    if let found = try body(Candidate(record: record, epoch: epoch, state: state, day: day, key: key)) {
                        return found
                    }
                }
            }
        }
        return nil
    }

    private static func openGroup(_ store: PersistentSignalStore, _ me: Me, _ raw: Data, _ now: Int64) throws -> Outcome? {
        let found: (Candidate, GroupFormat.Container)? = try forEachCandidate(store, now) { candidate in
            guard case .group(let body) = WireFormat.open(raw, pairKey: GroupFormat.maskKey(candidate.key)) else { return nil }
            do {
                return (candidate, try GroupFormat.decodeContainer(body))
            } catch CipherError.unsupportedFormat {
                throw CipherError.unsupportedFormat
            } catch {
                return nil
            }
        }
        guard let (candidate, container) = found else { return nil }
        return try store.batch {
            try receive(store, me, candidate.record.id, candidate.epoch.epoch, candidate.state, candidate.day, candidate.key,
                        container)
        }
    }

    static func knowsFile(_ store: PersistentSignalStore, header: Data, now: Int64) -> Bool {
        forEachCandidate(store, now) { candidate -> Bool? in
            if case .absent = FileFormat.openHeader(pairKey: GroupFormat.fileKey(candidate.key), header) { return nil }
            return true
        } ?? false
    }

    static func matchFile(_ store: PersistentSignalStore, header: Data, now: Int64) throws -> FileMatch? {
        try forEachCandidate(store, now) { candidate -> FileMatch? in
            let found: FileFormat.Header
            switch FileFormat.openHeader(pairKey: GroupFormat.fileKey(candidate.key), header) {
            case .absent: return nil
            case .unsupported: throw CipherError.unsupportedFormat
            case .found(let header): found = header
            }
            guard found.type == WireFormat.groupType, !found.fromLower else { throw CipherError.unsupportedFormat }
            let container = try GroupFormat.decodeContainer(found.message)
            guard let signer = container.sender, let file = container.file, container.text == nil, container.leave == nil,
                  signer.index < candidate.state.members.count else { throw CipherError.malformed }
            return FileMatch(group: candidate.record.id, sender: fingerprintOf(candidate.state.members[signer.index]),
                             id: found.id, message: found.message, epoch: candidate.epoch.epoch, state: candidate.state,
                             day: candidate.day, key: candidate.key, signer: signer, file: file)
        }
    }

    static func openFile<T>(_ store: PersistentSignalStore, me: Me, match: FileMatch,
                            accepted: (FilePointer) throws -> T) throws -> T {
        try store.batch {
            guard let record = store.groupRecord(match.group),
                  let epoch = record.epochs.first(where: { $0.epoch == match.epoch }) else { throw CipherError.decryptionFailed }
            var admitted = try admit(store, me, record, match.epoch, match.state, match.day, match.key, match.signer, match.file)
            defer { admitted.plain.resetBytes(in: admitted.plain.startIndex ..< admitted.plain.endIndex) }
            let pointer = try FilePointer.decode(admitted.plain)
            guard pointer.id == match.id else { throw CipherError.malformed }
            let result = try accepted(pointer)
            try settle(store, record, epoch, match.day, match.key, admitted)
            return result
        }
    }

    private static func cutoff(_ record: GroupRecord, _ member: Data, after number: Int64) -> Int64? {
        record.epochs.filter { $0.epoch > number }.compactMap { GroupFormat.decodeState($0.state) }
            .filter { $0.closed || !$0.contains(member) }.map(\.startDay).min()
    }

    private static func order(first: Int64, last: Int64, today: Int64) -> [Int64] {
        var out: [Int64] = []
        var day = min(today, last)
        while day >= first {
            out.append(day)
            day -= 1
        }
        day = max(today + 1, first)
        while day <= last {
            out.append(day)
            day += 1
        }
        return out
    }

    private static func receive(_ store: PersistentSignalStore, _ me: Me, _ id: String, _ epochNumber: Int64,
                                _ state: GroupFormat.State, _ day: Int64, _ key: Data,
                                _ container: GroupFormat.Container) throws -> Outcome? {
        guard let record = store.groupRecord(id), let epoch = record.epochs.first(where: { $0.epoch == epochNumber }) else {
            return nil
        }
        if let leave = container.leave {
            guard leave.index < state.members.count else { throw CipherError.malformed }
            let member = state.members[leave.index]
            guard verify(member, try GroupFormat.leaveMessage(group: state.group, epoch: state.epoch, member: member),
                         leave.signature) else { throw CipherError.malformed }
            let fingerprint = fingerprintOf(member)
            if fingerprint == me.fingerprint || state.closed || cutoff(record, member, after: epochNumber) != nil { return nil }
            var next = withEpoch(record, anchored(epoch, day: day, key: key))
            let fresh = !record.departures.contains(fingerprint)
            if fresh { next.departures.append(fingerprint) }
            try store.storeGroupRecord(next)
            return .left(group: id, fingerprint: fingerprint, fresh: fresh)
        }
        guard let sender = container.sender, let text = container.text, container.file == nil else {
            throw CipherError.malformed
        }
        var admitted = try admit(store, me, record, epochNumber, state, day, key, sender, text.message)
        defer { admitted.plain.resetBytes(in: admitted.plain.startIndex ..< admitted.plain.endIndex) }
        guard let body = Deflate.text(admitted.plain, deflated: text.deflate, limit: SignalWire.maxMessageBytes) else {
            throw CipherError.decryptionFailed
        }
        try settle(store, record, epoch, day, key, admitted)
        return .text(group: id, sender: admitted.fingerprint, name: admitted.name, text: body)
    }

    private static func admit(_ store: PersistentSignalStore, _ me: Me, _ record: GroupRecord, _ epochNumber: Int64,
                              _ state: GroupFormat.State, _ day: Int64, _ key: Data, _ sender: GroupFormat.Sender,
                              _ payload: Data) throws -> Admitted {
        guard sender.index < state.members.count else { throw CipherError.malformed }
        let member = state.members[sender.index]
        let fingerprint = fingerprintOf(member)
        let signed = try GroupFormat.senderMessage(group: state.group, epoch: state.epoch, day: day, member: member,
                                                   name: sender.name, distribution: sender.distribution)
        guard verify(member, signed, sender.signature),
              let distribution = try? SenderKeyDistributionMessage(bytes: sender.distribution),
              let message = try? SenderKeyMessage(bytes: payload) else { throw CipherError.malformed }
        let expected = GroupFormat.distributionId(key)
        guard distribution.distributionId == expected, message.distributionId == expected,
              distribution.chainId == message.chainId, distribution.iteration == 0,
              message.iteration < chainLimit else { throw CipherError.malformed }
        if fingerprint == me.fingerprint { throw CipherError.decryptionFailed }
        if state.closed || cutoff(record, member, after: epochNumber).map({ day > $0 }) == true {
            throw CipherError.decryptionFailed
        }
        let from = try address(fingerprint)
        let held = store.senderKeyBytes(from)
        try processSenderKeyDistributionMessage(distribution, from: from, store: store, context: ctx)
        var plain = try groupDecrypt(payload, from: from, store: store, context: ctx)
        guard store.senderKeyBytes(from) <= max(held, senderKeyBudget) else {
            plain.resetBytes(in: plain.startIndex ..< plain.endIndex)
            throw CipherError.decryptionFailed
        }
        return Admitted(fingerprint: fingerprint, name: GroupFormat.cleanName(sender.name), plain: plain)
    }

    private static func settle(_ store: PersistentSignalStore, _ record: GroupRecord, _ epoch: GroupEpoch, _ day: Int64,
                               _ key: Data, _ admitted: Admitted) throws {
        var next = withEpoch(record, anchored(epoch, day: day, key: key))
        if next.names[admitted.fingerprint] != admitted.name { next.names[admitted.fingerprint] = admitted.name }
        try store.storeGroupRecord(next)
    }

    static func send<T>(_ initial: PersistentSignalStore, me: Me, id: String, plain: Data, deflate: Bool, now: Int64,
                        reload: () -> PersistentSignalStore, armor: (Sealing) throws -> T,
                        fits: (T) -> Bool) throws -> (value: T, update: Update?) {
        var store = initial
        let carried = try carry(store, me: me, id: id, plain: plain, deflate: deflate, now: now, armor: armor, fits: fits)
        if store.needsReload { store = reload() }
        if let carried { return (carried.value, carried.update) }
        return (try store.batch { try armor(try encrypt(store, me: me, id: id, plain: plain, deflate: deflate, now: now)) }, nil)
    }

    private static func due(_ record: GroupRecord, _ me: Me, now: Int64) -> Bool {
        guard record.status == GroupRecord.active, !record.closing, let state = currentState(record), state.owner == me.key,
              !state.closed else { return false }
        return pending(record) || GroupFormat.dayOf(now) - state.startDay >= rotationDays
    }

    private static func carry<T>(_ store: PersistentSignalStore, me: Me, id: String, plain: Data, deflate: Bool, now: Int64,
                                 armor: (Sealing) throws -> T, fits: (T) -> Bool) throws -> (value: T, update: Update)? {
        guard let record = store.groupRecord(id), due(record, me, now: now) else { return nil }
        let draft: Draft
        do {
            draft = try self.draft(store, me, id, now)
        } catch GroupError.full {
            return nil
        }
        guard !draft.recipients.isEmpty else { return nil }
        do {
            for peer in draft.recipients {
                guard try probe(store, me, peer, carrier: true) <= GroupFormat.slotSize else { return nil }
            }
        } catch GroupError.unreachable {
            return nil
        }
        let stateOffset = draft.recipients.count * GroupFormat.slotSize
        let messageOffset = stateOffset + draft.sealedState.count
        let sent: (value: T, change: Change)
        do {
            sent = try store.batch {
                var prefix = Data()
                for peer in draft.recipients {
                    prefix.append(try slot(store, me, peer, draft.next, draft.today, draft.dayKey, stateOffset, GroupFormat.slotSize,
                                           draft.codes[peer], messageOffset))
                }
                prefix.append(draft.sealedState)
                let change = try commit(store, me, draft, [])
                let sealed = try sealAsMember(store, me: me, id: id, plain: plain, now: now) { sender, message in
                    try GroupFormat.encodeContainer(sender: sender, text: GroupFormat.Text(deflate: deflate, message: message),
                                                    leave: nil)
                }
                let value = try armor(Sealing(body: sealed.body, mask: GroupFormat.maskKey(sealed.key), prefix: prefix))
                guard fits(value) else { throw NoRoom() }
                return (value, change)
            }
        } catch is NoRoom {
            return nil
        } catch GroupError.unreachable {
            return nil
        }
        let tokens = (try? reissue(store, me, draft)) ?? []
        return (sent.value, Update(tokens: tokens, change: sent.change))
    }

    private static func reissue(_ store: PersistentSignalStore, _ me: Me, _ draft: Draft) throws -> [Data] {
        var sizes: [String: Int] = [:]
        for peer in draft.recipients { sizes[peer] = try probe(store, me, peer) }
        return try store.batch {
            let tokens = try self.tokens(store, me, draft, sizes)
            if var record = store.groupRecord(draft.record.id) {
                record.updates = tokens.map(WireFormat.token)
                try store.storeGroupRecord(record)
            }
            return tokens
        }
    }

    static func encrypt(_ store: PersistentSignalStore, me: Me, id: String, plain: Data, deflate: Bool,
                        now: Int64) throws -> Sealing {
        let sealed = try sealAsMember(store, me: me, id: id, plain: plain, now: now) { sender, message in
            try GroupFormat.encodeContainer(sender: sender, text: GroupFormat.Text(deflate: deflate, message: message), leave: nil)
        }
        return Sealing(body: sealed.body, mask: GroupFormat.maskKey(sealed.key))
    }

    static func sealFile(_ store: PersistentSignalStore, me: Me, id: String, pointer: FilePointer, now: Int64) throws -> Data {
        var plain = pointer.encoded()
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        let sealed = try sealAsMember(store, me: me, id: id, plain: plain, now: now) { sender, message in
            try GroupFormat.encodeContainer(sender: sender, text: nil, leave: nil, file: message)
        }
        return try FileFormat.sealHeader(pairKey: GroupFormat.fileKey(sealed.key), id: pointer.id, fromLower: false,
                                         type: WireFormat.groupType, message: sealed.body)
    }

    private static func sealAsMember(_ store: PersistentSignalStore, me: Me, id: String, plain: Data, now: Int64,
                                     records: (GroupFormat.Sender, Data) throws -> Data) throws -> (body: Data, key: Data) {
        guard let record = store.groupRecord(id), record.status == GroupRecord.active else { throw GroupError.notMember }
        let epoch = try current(record)
        let state = try self.state(epoch)
        guard !state.closed, let index = state.index(of: me.key) else { throw GroupError.notMember }
        let day = max(GroupFormat.dayOf(now), state.startDay)
        guard let key = dayKey(epoch, day: day) else { throw CipherError.malformed }
        let distributionId = GroupFormat.distributionId(key)
        let stale = record.chains.filter { $0.epoch != epoch.epoch || $0.day != day || $0.sent >= chainLimit }
        try dropChains(store, me, stale)
        var chain: OwnChain
        if let kept = record.chains.first(where: { !stale.contains($0) }) {
            chain = kept
        } else {
            try store.removeSenderKey(me.address, distributionId: distributionId)
            let distribution = try SenderKeyDistributionMessage(from: me.address, distributionId: distributionId,
                                                                store: store, context: ctx)
            chain = OwnChain(epoch: epoch.epoch, day: day, distribution: distribution.serialize())
        }
        let message = try groupEncrypt(plain, from: me.address, distributionId: distributionId, store: store,
                                       context: ctx).serialize()
        let signature = me.sign(try GroupFormat.senderMessage(group: state.group, epoch: state.epoch, day: day,
                                                              member: me.key, name: record.myName,
                                                              distribution: chain.distribution))
        let body = try records(GroupFormat.Sender(index: index, name: record.myName, distribution: chain.distribution,
                                                  signature: signature), message)
        chain.sent += 1
        var next = withEpoch(record, anchored(epoch, day: day, key: key))
        next.chains = [chain]
        try store.storeGroupRecord(next)
        return (body, key)
    }

    static func leave(_ store: PersistentSignalStore, me: Me, id: String, now: Int64) throws -> Sealing? {
        guard let record = store.groupRecord(id) else { return nil }
        let epoch = try current(record)
        let state = try self.state(epoch)
        if state.owner == me.key && record.status == GroupRecord.active && !state.closed { throw GroupError.notMember }
        let index = state.index(of: me.key)
        let day = max(GroupFormat.dayOf(now), state.startDay)
        var sealing: Sealing?
        if record.status == GroupRecord.active, let index, let key = dayKey(epoch, day: day) {
            let signature = me.sign(try GroupFormat.leaveMessage(group: state.group, epoch: state.epoch, member: me.key))
            sealing = Sealing(body: try GroupFormat.encodeContainer(
                sender: nil, text: nil, leave: GroupFormat.Leave(index: index, signature: signature)),
                              mask: GroupFormat.maskKey(key))
        }
        try dropChains(store, me, record.chains)
        var next = record
        next.status = GroupRecord.left
        next.epochs = record.epochs.map {
            var emptied = $0
            emptied.days = []
            return emptied
        }
        next.chains = []
        next.invites = []
        next.requests = []
        next.removals = []
        next.departures = []
        next.updates = []
        try store.storeGroupRecord(next)
        return sealing
    }

    static func forget(_ store: PersistentSignalStore, me: Me, id: String) throws {
        guard let record = store.groupRecord(id) else { return }
        try dropChains(store, me, record.chains)
        try store.removeGroupRecord(id)
    }

    static func approve(_ store: PersistentSignalStore, me: Me, id: String, fingerprint: String, approved: Bool) throws {
        var record = try owned(store, me, id)
        if approved {
            record.requests = record.requests.map {
                guard $0.fingerprint == fingerprint else { return $0 }
                var request = $0
                request.approved = true
                return request
            }
        } else {
            record.requests.removeAll { $0.fingerprint == fingerprint }
        }
        try store.storeGroupRecord(record)
    }

    static func markRemoval(_ store: PersistentSignalStore, me: Me, id: String, fingerprint: String, removed: Bool) throws {
        var record = try owned(store, me, id)
        if fingerprint == me.fingerprint { return }
        if removed {
            if !record.removals.contains(fingerprint) { record.removals.append(fingerprint) }
        } else {
            record.removals.removeAll { $0 == fingerprint }
        }
        try store.storeGroupRecord(record)
    }

    static func plan(_ store: PersistentSignalStore, me: Me, id: String, rename: String? = nil, closing: Bool? = nil,
                     rekey: Bool? = nil) throws {
        var record = try owned(store, me, id)
        if let rename {
            let clean = GroupFormat.cleanName(rename)
            if !clean.isEmpty { record.rename = clean }
        }
        if let closing { record.closing = closing }
        if let rekey { record.rekey = rekey }
        try store.storeGroupRecord(record)
    }

    static func pending(_ record: GroupRecord) -> Bool {
        record.requests.contains { $0.approved } || !record.removals.isEmpty || !record.departures.isEmpty
            || record.rename != nil || record.closing || record.rekey
    }

    static func members(_ record: GroupRecord, me: Me) throws -> [Data] {
        let state = try self.state(current(record))
        let leaving = (record.removals + record.departures).compactMap(memberKey)
        let kept = state.members.filter { !leaving.contains($0) }
        let joining = record.requests.filter(\.approved).compactMap { memberKey($0.fingerprint) }.filter { !kept.contains($0) }
        let all = kept + joining
        guard all.first == me.key else { throw GroupError.notMember }
        var unique: [Data] = []
        for member in all where !unique.contains(member) { unique.append(member) }
        return unique
    }

    static func update(_ store: PersistentSignalStore, me: Me, id: String, now: Int64) throws -> Update {
        let draft = try self.draft(store, me, id, now)
        var sizes: [String: Int] = [:]
        for peer in draft.recipients { sizes[peer] = try probe(store, me, peer) }
        return try store.batch {
            let tokens = try self.tokens(store, me, draft, sizes)
            return Update(tokens: tokens, change: try commit(store, me, draft, tokens))
        }
    }

    private static func draft(_ store: PersistentSignalStore, _ me: Me, _ id: String, _ now: Int64) throws -> Draft {
        let record = try owned(store, me, id)
        let epoch = try current(record)
        let state = try self.state(epoch)
        let members = try self.members(record, me: me)
        guard members.count <= GroupFormat.maxMembers else { throw GroupError.full }
        let today = GroupFormat.dayOf(now)
        let next = epoch.epoch + (record.restored ? restoreJump : 1)
        let body = try GroupFormat.stateBody(group: state.group, epoch: next, previous: state.hash(), startDay: today,
                                             flags: record.closing ? GroupFormat.flagClosed : 0,
                                             name: record.rename ?? state.name, members: members)
        let stateBytes = body + me.sign(GroupFormat.stateSigningMessage(body))
        let dayKey = randomBytes(GroupFormat.dayKeySize)
        let sealedState = try WireFormat.seal(stateBytes, type: WireFormat.groupType, deflate: false, padded: false,
                                              pairKey: GroupFormat.stateKey(dayKey))
        var codes: [String: String] = [:]
        for request in record.requests where request.approved && !request.code.isEmpty { codes[request.fingerprint] = request.code }
        return Draft(record: record, state: state, members: members, next: next, today: today, stateBytes: stateBytes,
                     dayKey: dayKey, sealedState: sealedState, recipients: members.dropFirst().map(fingerprintOf), codes: codes)
    }

    private static func tokens(_ store: PersistentSignalStore, _ me: Me, _ draft: Draft, _ sizes: [String: Int]) throws -> [Data] {
        let compact = draft.recipients.filter { sizes[$0, default: 0] <= GroupFormat.slotSize }
        let large = draft.recipients.filter { sizes[$0, default: 0] > GroupFormat.slotSize }
        let perToken = max(slotsPerToken(draft.sealedState.count), 1)
        var out: [Data] = []
        var start = 0
        while start < compact.count {
            let chunk = compact[start ..< min(start + perToken, compact.count)]
            let offset = chunk.count * GroupFormat.slotSize
            var token = Data()
            for peer in chunk {
                token.append(try slot(store, me, peer, draft.next, draft.today, draft.dayKey, offset, GroupFormat.slotSize,
                                      draft.codes[peer]))
            }
            token.append(draft.sealedState)
            out.append(token)
            start += perToken
        }
        for peer in large {
            let size = sizes[peer, default: 0]
            let cell = try slot(store, me, peer, draft.next, draft.today, draft.dayKey, size, nil, draft.codes[peer])
            guard cell.count == size else { throw NoRoom() }
            out.append(cell + draft.sealedState)
        }
        return out
    }

    private static func commit(_ store: PersistentSignalStore, _ me: Me, _ draft: Draft, _ tokens: [Data]) throws -> Change {
        let record = draft.record
        let joined = record.requests.filter { request in
            request.approved && (memberKey(request.fingerprint).map { draft.members.contains($0) } ?? false)
        }
        var updated = record
        for request in joined { updated.names[request.fingerprint] = request.name }
        try dropChains(store, me, record.chains)
        updated.epochs.append(GroupEpoch(epoch: draft.next, state: draft.stateBytes,
                                         days: [DayKey(day: draft.today, key: draft.dayKey)]))
        updated.status = record.closing ? GroupRecord.closed : GroupRecord.active
        updated.requests = record.requests.filter { request in !joined.contains { $0.fingerprint == request.fingerprint } }
        updated.removals = []
        updated.departures = []
        updated.rename = nil
        updated.closing = false
        updated.rekey = false
        updated.updates = tokens.map(WireFormat.token)
        updated.chains = []
        updated.restored = false
        updated.invites = record.closing ? [] : record.invites
        try store.storeGroupRecord(updated)
        let added = draft.members.filter { !draft.state.contains($0) }.map(fingerprintOf)
        let removed = draft.state.members.filter { !draft.members.contains($0) }.map(fingerprintOf)
        return Change(group: record.id, added: added, removed: removed, first: false, closed: record.closing)
    }

    private static func slotsPerToken(_ stateSize: Int) -> Int {
        var count = GroupFormat.maxMembers
        while count > 1,
              WireFormat.token(Data(count: count * GroupFormat.slotSize + stateSize)).count > GroupFormat.maxTokenChars {
            count -= 1
        }
        return count
    }

    private static func probe(_ store: PersistentSignalStore, _ me: Me, _ peer: String, carrier: Bool = false) throws -> Int {
        let sample = try GroupFormat.encodeEpoch(epoch: 0, day: 0, dayKey: Data(count: GroupFormat.dayKeySize), stateOffset: 0,
                                                 messageOffset: carrier ? 0 : nil)
        do {
            let ciphertext = try PeerSessions.trialEncrypt(sample, peer: try address(peer), me: me.address, store: store)
            return WireFormat.saltLength + 2 + 2 + ciphertext.serialize().count
        } catch SignalServiceError.sessionLost {
            throw GroupError.unreachable(peer)
        }
    }

    private static func slot(_ store: PersistentSignalStore, _ me: Me, _ peer: String, _ epoch: Int64, _ day: Int64,
                             _ dayKey: Data, _ stateOffset: Int, _ fixed: Int?, _ code: String?,
                             _ messageOffset: Int? = nil) throws -> Data {
        let peerAddress = try address(peer)
        do {
            try PeerSessions.ensure(peer: peerAddress, me: me.address, store: store)
        } catch SignalServiceError.sessionLost {
            throw GroupError.unreachable(peer)
        }
        let ciphertext = try signalEncrypt(message: try GroupFormat.encodeEpoch(epoch: epoch, day: day, dayKey: dayKey,
                                                                                stateOffset: stateOffset,
                                                                                messageOffset: messageOffset),
                                           for: peerAddress, localAddress: me.address, sessionStore: store,
                                           identityStore: store, context: ctx)
        guard let body = GroupFormat.frameControl(ciphertext.serialize(), sealedSize: fixed) else { throw NoRoom() }
        let pair = try SignalWire.pairSecret(store: store, myFingerprint: me.fingerprint, peerFingerprint: peer)
        let mask = code.flatMap(SignalFormat.bytes).map { GroupFormat.welcomeKey(pairKey: pair, code: $0) } ?? pair
        return try WireFormat.seal(body, type: ciphertext.messageType.rawValue, deflate: false, padded: false,
                                   pairKey: mask, control: true)
    }

    static func maintain(_ store: PersistentSignalStore, me: Me, now: Int64) throws {
        let today = GroupFormat.dayOf(now)
        let floor = today - GroupFormat.retentionDays
        var keep = Set<UUID>()
        for record in store.groupRecords() {
            let sorted = record.epochs.sorted { $0.epoch < $1.epoch }
            if sorted.isEmpty { continue }
            var epochs: [GroupEpoch] = []
            for (index, epoch) in sorted.enumerated() {
                if index + 1 < sorted.count, let successor = GroupFormat.decodeState(sorted[index + 1].state)?.startDay,
                   successor + GroupFormat.futureDays < floor { continue }
                var kept = epoch
                kept.days = trimmed(epoch.days, floor: floor)
                epochs.append(kept)
            }
            for epoch in epochs { for day in epoch.days { keep.insert(GroupFormat.distributionId(day.key)) } }
            let staleChains = record.chains.filter { $0.day < today }
            try dropChains(store, me, staleChains)
            var next = record
            next.epochs = epochs
            next.chains = record.chains.filter { !staleChains.contains($0) }
            next.invites = liveInvites(record, now: now)
            next.requests = record.requests.filter { isLive($0.at, now: now) }
            if next != record { try store.storeGroupRecord(next) }
        }
        let joins = store.pendingJoins()
        let live = joins.filter { isLive($0.at, now: now) }
        if live.count != joins.count { try store.storePendingJoins(live) }
        try store.retainSenderKeys(keep)
    }

    private static func trimmed(_ days: [DayKey], floor: Int64) -> [DayKey] {
        let kept = days.filter { $0.day >= floor }
        guard kept.count != days.count, let oldest = days.filter({ $0.day < floor }).max(by: { $0.day < $1.day }) else {
            return days
        }
        if kept.contains(where: { $0.day == floor }) { return kept }
        return ([DayKey(day: floor, key: GroupFormat.advance(oldest.key, steps: floor - oldest.day))] + kept)
            .sorted { $0.day < $1.day }
    }
}
