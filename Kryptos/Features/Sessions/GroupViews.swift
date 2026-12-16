import SwiftUI
import CipherCore

struct GroupTokens: Identifiable {
    enum Kind {
        case invite
        case request
        case update
        case leave
    }

    let id = UUID()
    let kind: Kind
    let tokens: [String]

    var title: LocalizedStringKey {
        switch kind {
        case .invite: return "Group invitation"
        case .request: return "Join request"
        case .update: return "Group update"
        case .leave: return "Leave group"
        }
    }
}

enum GroupText {
    @MainActor
    static func name(_ fingerprint: String, in group: GroupView?, signal: SignalService) -> String {
        if group?.members.contains(where: { $0.fingerprint == fingerprint && $0.me }) == true {
            return String(localized: "You")
        }
        return GroupWire.memberLabel(fingerprint, contacts: signal.contacts, names: group?.names ?? [:])
    }

    static func status(_ group: GroupView) -> String? {
        switch group.status {
        case GroupRecord.left: return String(localized: "You left the group")
        case GroupRecord.closed: return String(localized: "The group is closed")
        default: return nil
        }
    }

    static func subtitle(_ group: GroupView) -> String {
        status(group) ?? String(localized: "Members: \(group.members.count)")
    }

    static func event(_ code: String, me: String, name: (String) -> String) -> String {
        func names(_ rest: Substring) -> String {
            rest.split(separator: ",").map { name(String($0)) }.joined(separator: ", ")
        }
        switch code {
        case GroupEvents.created: return String(localized: "Group created")
        case GroupEvents.joined: return String(localized: "You joined the group")
        case GroupEvents.closed: return String(localized: "The group is closed")
        case GroupEvents.rekeyed: return String(localized: "Group keys refreshed")
        default: break
        }
        if code.hasPrefix(GroupEvents.added) {
            return String(localized: "Added: \(names(code.dropFirst(GroupEvents.added.count)))")
        }
        if code.hasPrefix(GroupEvents.removed) {
            return String(localized: "Removed: \(names(code.dropFirst(GroupEvents.removed.count)))")
        }
        if code.hasPrefix(GroupEvents.left) {
            let who = String(code.dropFirst(GroupEvents.left.count))
            return who == me ? String(localized: "You left the group") : String(localized: "Left the group: \(name(who))")
        }
        return ""
    }

    @MainActor
    static func failure(_ error: Error, in group: GroupView?, signal: SignalService) -> String {
        switch error {
        case GroupError.full: return String(localized: "A group can have at most 15 members")
        case GroupError.unreachable(let fingerprint):
            return String(localized: "No session with member \(name(fingerprint, in: group, signal: signal))")
        case GroupError.notMember: return String(localized: "You are not a member of this group")
        case SignalServiceError.storageUnavailable: return SignalServiceError.storageUnavailable.errorDescription ?? ""
        default: return String(localized: "Could not encrypt the message.")
        }
    }
}

struct GroupAvatar: View {
    var size: CGFloat = 44

    var body: some View {
        ZStack {
            Circle()
                .fill(LinearGradient(colors: [KTheme.accent.opacity(0.26), KTheme.accent.opacity(0.12)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
                .frame(width: size, height: size)
                .overlay(Circle().strokeBorder(KTheme.accent.opacity(0.25), lineWidth: 1))
            Image(systemName: "person.3.fill")
                .font(.system(size: size * 0.32, weight: .semibold)).foregroundStyle(KTheme.accent)
        }
    }
}

struct GroupCell: View {
    let group: GroupView
    let autoDelete: Bool
    let pinned: Bool
    let onPin: () -> Void
    let onClear: () -> Void

    private let shape = RoundedRectangle(cornerRadius: KTheme.corner, style: .continuous)

    var body: some View {
        NavigationLink { GroupChatView(groupID: group.id) } label: {
            row
                .contentShape(shape)
                .contentShape(.contextMenuPreview, shape)
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button(action: onPin) {
                Label(pinned ? "Unpin chat" : "Pin chat", systemImage: pinned ? "pin.slash" : "pin")
            }
            Button(role: .destructive, action: onClear) {
                Label("Clear chat", systemImage: "trash")
            }
        }
    }

    private var attention: Bool {
        group.isOwner && (group.updatePending || group.requests.contains { !$0.approved })
    }

    private var row: some View {
        HStack(spacing: 14) {
            GroupAvatar()
            VStack(alignment: .leading, spacing: 2) {
                Text(group.name).font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                Text(GroupText.subtitle(group)).font(.kLabel()).foregroundStyle(KTheme.textSecondary).lineLimit(1)
            }
            Spacer(minLength: 0)
            if attention {
                Circle().fill(KTheme.accent).frame(width: 9, height: 9)
            }
            if pinned {
                Image(systemName: "pin.fill").font(.footnote).foregroundStyle(KTheme.textSecondary)
            }
            if autoDelete {
                Image(systemName: "timer").font(.footnote).foregroundStyle(KTheme.accent)
            }
            Image(systemName: "chevron.forward").font(.footnote.weight(.bold)).foregroundStyle(KTheme.textSecondary)
        }
        .glassCard()
    }
}

struct PendingJoinCell: View {
    @EnvironmentObject private var signal: SignalService
    let join: PendingJoinView

    var body: some View {
        HStack(spacing: 14) {
            ZStack {
                Circle().fill(KTheme.fieldFill).frame(width: 44, height: 44)
                Image(systemName: "hourglass").font(.system(size: 18, weight: .semibold)).foregroundStyle(KTheme.textSecondary)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(signal.title(of: join.owner)).font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                Text("Awaiting approval").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
            }
            Spacer(minLength: 0)
            Button {
                try? signal.cancelJoin(owner: join.owner, code: join.code)
            } label: {
                Image(systemName: "xmark").font(.system(size: 15, weight: .semibold)).foregroundStyle(KTheme.textSecondary)
                    .frame(width: 36, height: 36)
            }
            .accessibilityLabel(Text("Cancel"))
        }
        .glassCard()
    }
}

private struct FieldLabel: View {
    let text: LocalizedStringKey

    init(_ text: LocalizedStringKey) {
        self.text = text
    }

    var body: some View {
        Text(text).font(.kLabel()).foregroundStyle(KTheme.textSecondary).textCase(.uppercase)
    }
}

private struct ErrorBanner: View {
    let text: String

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
            Text(text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(KTheme.danger.opacity(0.12)))
    }
}

private struct ContactPicker: View {
    let contacts: [Contact]
    let chosen: Set<String>
    let excluded: Set<String>
    let onToggle: (String) -> Void

    var body: some View {
        let available = contacts.filter { !excluded.contains($0.fingerprint) }
        if !available.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                FieldLabel("Members")
                ForEach(available) { contact in
                    Button { onToggle(contact.fingerprint) } label: {
                        HStack(spacing: 12) {
                            Text(contact.displayName).font(.kBody()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                            Spacer(minLength: 0)
                            Image(systemName: chosen.contains(contact.fingerprint) ? "checkmark.circle.fill" : "circle")
                                .font(.system(size: 21))
                                .foregroundStyle(chosen.contains(contact.fingerprint) ? KTheme.accent : KTheme.textSecondary)
                        }
                        .padding(.vertical, 9)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .glassCard()
        }
    }
}

struct NewGroupView: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.dismiss) private var dismiss
    let onCreated: (String, String) -> Void

    @State private var name = ""
    @State private var myName = ""
    @State private var chosen: Set<String> = []
    @State private var errorText: String?
    @State private var busy = false

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        VStack(alignment: .leading, spacing: 14) {
                            FieldLabel("Group name")
                            TextField("Group name", text: $name)
                                .padding(12).background(FieldBackground())
                            FieldLabel("Your name in the group")
                            TextField("Your name in the group", text: $myName)
                                .padding(12).background(FieldBackground())
                        }
                        .glassCard()
                        ContactPicker(contacts: signal.contacts, chosen: chosen, excluded: []) { fingerprint in
                            errorText = nil
                            if chosen.contains(fingerprint) {
                                chosen.remove(fingerprint)
                            } else if chosen.count >= GroupFormat.maxMembers - 1 {
                                errorText = String(localized: "A group can have at most 15 members")
                            } else {
                                chosen.insert(fingerprint)
                            }
                        }
                        if let errorText { ErrorBanner(text: errorText) }
                        Button(action: create) {
                            Label("Create", systemImage: busy ? "hourglass" : "person.3.fill")
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(busy || GroupFormat.cleanName(name).isEmpty)
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Create group")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Cancel") { dismiss() } } }
        }
    }

    private func create() {
        guard !busy else { return }
        busy = true
        errorText = nil
        let members = signal.contacts.map(\.fingerprint).filter { chosen.contains($0) }
        Task { @MainActor in
            await Task.yield()
            defer { busy = false }
            do {
                let created = try signal.createGroup(name: name, myName: myName, invitees: members)
                onCreated(created.id, created.invite)
                dismiss()
            } catch {
                errorText = GroupText.failure(error, in: nil, signal: signal)
            }
        }
    }
}

struct JoinGroupView: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.dismiss) private var dismiss
    let onJoined: (String) -> Void

    @State private var invite: String
    @State private var ownerName: String
    @State private var myName = ""
    @State private var errorText: String?
    @State private var busy = false
    @State private var showScanner = false
    @State private var cameraDenied = false

    init(initial: String, initialName: String, onJoined: @escaping (String) -> Void) {
        _invite = State(initialValue: initial)
        _ownerName = State(initialValue: initialName)
        self.onJoined = onJoined
    }

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        VStack(alignment: .leading, spacing: 14) {
                            FieldLabel("CONTACT NAME")
                            TextField("e.g. Alice", text: $ownerName)
                                .padding(12).background(FieldBackground())
                            FieldLabel("Your name in the group")
                            TextField("Your name in the group", text: $myName)
                                .padding(12).background(FieldBackground())
                            FieldLabel("Group invitation")
                            TextEditor(text: $invite)
                                .font(.kMono()).frame(minHeight: 90).scrollContentBackground(.hidden)
                                .padding(8).background(FieldBackground())
                            Button {
                                errorText = nil
                                CameraAccess.request { granted in
                                    cameraDenied = !granted
                                    showScanner = granted
                                }
                            } label: {
                                Label("Scan QR", systemImage: "qrcode.viewfinder")
                            }
                            .buttonStyle(SecondaryButtonStyle(accent: true))
                            Button {
                                errorText = nil
                                guard let text = UIPasteboard.general.string, !text.isEmpty else {
                                    errorText = String(localized: "Clipboard is empty.")
                                    return
                                }
                                invite = text
                            } label: {
                                Label("Paste", systemImage: "doc.on.clipboard")
                            }
                            .buttonStyle(SecondaryButtonStyle(accent: true))
                            if cameraDenied { CameraDeniedNote() }
                        }
                        .glassCard()
                        if let errorText { ErrorBanner(text: errorText) }
                        Button(action: join) {
                            Label("Join a group", systemImage: busy ? "hourglass" : "person.badge.key.fill")
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(busy || invite.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Join a group")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Cancel") { dismiss() } } }
            .qrScanner(isPresented: $showScanner) { value in
                if let found = SignalService.groupInvite(scanned: value) {
                    invite = found
                } else {
                    errorText = SignalServiceError.unreadableScan.errorDescription
                }
            }
        }
    }

    private func join() {
        guard !busy else { return }
        busy = true
        errorText = nil
        let text = invite
        Task { @MainActor in
            await Task.yield()
            defer { busy = false }
            do {
                let request = try signal.joinGroup(text, ownerName: ownerName, myName: myName)
                onJoined(request)
                dismiss()
            } catch GroupError.ownInvite {
                errorText = String(localized: "This is your own invitation")
            } catch SignalServiceError.storageUnavailable {
                errorText = SignalServiceError.storageUnavailable.errorDescription
            } catch SignalServiceError.sessionLost {
                errorText = SignalServiceError.sessionLost.errorDescription
            } catch {
                errorText = String(localized: "No Kryptos message found in the text.")
            }
        }
    }
}

struct GroupTokensView: View {
    @Environment(\.dismiss) private var dismiss
    let tokens: GroupTokens

    private var invitePayload: Data? {
        guard tokens.kind == .invite, let token = tokens.tokens.first else { return nil }
        return SignalService.groupInviteQR(token)
    }

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        ForEach(Array(tokens.tokens.enumerated()), id: \.offset) { index, token in
                            VStack(alignment: .leading, spacing: 12) {
                                if tokens.tokens.count > 1 {
                                    FieldLabel("Message \(index + 1) of \(tokens.tokens.count)")
                                }
                                Text(token)
                                    .font(.kMono()).foregroundStyle(KTheme.textSecondary)
                                    .lineLimit(3)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                HStack(spacing: 10) {
                                    Button { Clipboard.copyCipher(token) } label: {
                                        Label("Copy", systemImage: "doc.on.doc")
                                    }
                                    .buttonStyle(SecondaryButtonStyle(accent: true))
                                    ShareLink(item: token) {
                                        Label("Share", systemImage: "square.and.arrow.up")
                                    }
                                    .buttonStyle(SecondaryButtonStyle(accent: true))
                                }
                            }
                            .glassCard()
                        }
                        if let invitePayload { QRPanel(payload: invitePayload) }
                    }
                    .padding(20)
                }
            }
            .navigationTitle(tokens.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
    }
}

struct GroupChatView: View {
    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var lock: LockGate
    @EnvironmentObject private var files: FileCenter
    @ObservedObject private var jobs = FileJobs.shared
    @Environment(\.dismiss) private var dismiss
    let groupID: String

    private struct SentCipher {
        let id = UUID()
        let text: String
        let hidden: Bool
    }

    private static let bannerSeconds: Double = 7

    @FocusState private var composerFocused: Bool
    @State private var lastCipher: SentCipher?
    @State private var errorText: String?
    @State private var confirmClear = false
    @State private var showInfo = false
    @State private var sending = false
    @State private var tokens: GroupTokens?
    @State private var pendingTokens: GroupTokens?
    @State private var pendingUpdate = false
    @State private var purgeTimer = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    private var group: GroupView? { signal.groups.first { $0.id == groupID } }
    private var chat: String { ChatID.group(groupID) }
    private var msgs: [ChatMessage] { signal.messages[chat] ?? [] }
    private var currentPreset: AutoDeletePreset { AutoDeletePreset.matching(signal.autoDeleteInterval(for: chat)) }

    var body: some View {
        ZStack {
            ScreenBackground()
            if #available(iOS 26.0, *) {
                messageList.safeAreaBar(edge: .bottom, spacing: 0) { composer }
            } else {
                VStack(spacing: 0) {
                    messageList
                    composer
                }
            }
        }
        .navigationTitle(group?.name ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Button { showInfo = true } label: {
                    VStack(spacing: 1) {
                        Text(group?.name ?? "").font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                        if let group {
                            Text(GroupText.subtitle(group)).font(.system(size: 11)).foregroundStyle(KTheme.textSecondary)
                                .lineLimit(1)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button { showInfo = true } label: { Label("Members", systemImage: "person.3") }
                    Menu {
                        ForEach(AutoDeletePreset.allCases) { preset in
                            Button { signal.setAutoDelete(preset.seconds, chat: chat) } label: {
                                Label(preset.title, systemImage: currentPreset == preset ? "checkmark" : "timer")
                            }
                        }
                    } label: { Label("Disappearing messages", systemImage: "timer") }
                    Button(role: .destructive) { confirmClear = true } label: {
                        Label("Clear chat", systemImage: "trash")
                    }
                } label: { Image(systemName: "ellipsis.circle") }
                .confirmationDialog("Delete this conversation? This can't be undone.",
                                    isPresented: $confirmClear, titleVisibility: .visible) {
                    Button("Clear chat", role: .destructive) { signal.clearChat(chat: chat) }
                }
            }
        }
        .sheet(isPresented: $showInfo, onDismiss: afterInfo) {
            if let group {
                GroupInfoView(groupID: group.id, onTokens: { produced in
                    pendingTokens = produced
                    showInfo = false
                }, onSendUpdate: {
                    pendingUpdate = true
                    showInfo = false
                })
                .softScrollEdges()
            }
        }
        .sheet(item: $tokens) { GroupTokensView(tokens: $0).softScrollEdges() }
        .onAppear { signal.reloadCurrentFromDisk() }
        .onReceive(purgeTimer) { _ in signal.purgeExpiredMessages() }
        .onChange(of: lock.isLocked) { _, locked in
            if locked {
                showInfo = false
                tokens = nil
                pendingTokens = nil
                pendingUpdate = false
            }
        }
        .onChange(of: signal.groups) { _, list in
            if signal.isLoaded, !list.contains(where: { $0.id == groupID }) { dismiss() }
        }
    }

    private func afterInfo() {
        if pendingUpdate {
            pendingUpdate = false
            sendUpdate()
        }
        guard let pendingTokens else { return }
        self.pendingTokens = nil
        tokens = pendingTokens
    }

    private func name(_ fingerprint: String) -> String {
        GroupText.name(fingerprint, in: group, signal: signal)
    }

    private var messageList: some View {
        ChatTimeline(messages: msgs, delete: delete, onTap: { composerFocused = false }) {
            if currentPreset != .off { autoDeleteHint }
        } row: { message, remove in
            row(message, remove: remove)
        }
        .safeAreaInset(edge: .top, spacing: 0) { banner }
    }

    @ViewBuilder
    private var banner: some View {
        if let group, group.isOwner, group.active {
            let waiting = group.requests.filter { !$0.approved }.count
            if group.updatePending {
                bannerRow(Text("The group update needs to be sent"), icon: "paperplane.fill", action: sendUpdate)
                    .disabled(sending)
            } else if waiting > 0 {
                bannerRow(Text("Join requests") + Text(verbatim: ": \(waiting)"), icon: "chevron.forward") { showInfo = true }
            }
        }
    }

    private func bannerRow(_ text: Text, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                text.font(.kBody()).foregroundStyle(KTheme.textPrimary)
                Spacer(minLength: 0)
                Image(systemName: icon).foregroundStyle(KTheme.accent)
            }
            .padding(.horizontal, 14).padding(.vertical, 11)
            .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(KTheme.accent.opacity(0.12)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 12)
        .padding(.top, 6)
    }

    private var autoDeleteHint: some View {
        HStack(spacing: 6) {
            Image(systemName: "timer").font(.caption2)
            Text("New messages disappear after \(currentPreset.title).")
        }
        .font(.kLabel()).foregroundStyle(KTheme.textSecondary)
        .padding(.horizontal, 12).padding(.vertical, 6)
        .background(Capsule().fill(.ultraThinMaterial))
    }

    @ViewBuilder
    private func row(_ message: ChatMessage, remove: @escaping (ChatMessage) -> Void) -> some View {
        if let event = message.event {
            Text(GroupText.event(event, me: signal.myFingerprint, name: name))
                .font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 4)
        } else if let sender = message.sender, !message.mine {
            VStack(alignment: .leading, spacing: 2) {
                Text(name(sender)).font(.kLabel()).foregroundStyle(KTheme.accent).lineLimit(1)
                    .padding(.leading, 12)
                content(message, remove: remove)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            content(message, remove: remove)
        }
    }

    @ViewBuilder
    private func content(_ message: ChatMessage, remove: @escaping (ChatMessage) -> Void) -> some View {
        if let file = message.file {
            HStack {
                if message.mine { Spacer(minLength: 40) }
                FileBubble(profileID: signal.currentID, file: file, mine: message.mine,
                           fill: message.mine ? AnyShapeStyle(KTheme.accentGradient) : AnyShapeStyle(ChatBubble.incomingFill)) {
                    composerFocused = false
                    files.show(SignalService.OpenedFile(profileID: signal.currentID, chat: chat,
                                                        title: signal.title(of: chat, sender: message.sender, mine: message.mine),
                                                        message: message, file: file))
                } onDelete: {
                    remove(message)
                }
                if !message.mine { Spacer(minLength: 40) }
            }
        } else {
            ChatBubble(text: message.text, mine: message.mine) { remove(message) }
        }
    }

    private func attach(gallery: Bool) {
        errorText = nil
        composerFocused = false
        let profileID = signal.currentID
        let chat = chat
        Task {
            let origins = gallery ? await FilePresenter.media() : await FilePresenter.documents()
            guard !origins.isEmpty else { return }
            let outcome = await files.exchange(origins, profileID: profileID, contact: chat, signal: signal)
            errorText = outcome.error
            await files.deliver(outcome.sealed)
        }
    }

    private func delete(_ message: ChatMessage) -> Bool {
        let before = msgs.count
        signal.deleteMessage(message, chat: chat)
        return msgs.count < before
    }

    @ViewBuilder
    private var composer: some View {
        VStack(spacing: 0) {
            if let errorText {
                Text(errorText).font(.kBody()).foregroundStyle(KTheme.danger)
                    .padding(.horizontal, 16).padding(.bottom, 6)
            }
            if let lastCipher {
                SentCipherBanner(text: lastCipher.text, hidden: lastCipher.hidden) { self.lastCipher = nil }
                    .task(id: lastCipher.id) {
                        do {
                            try await Task.sleep(for: .seconds(Self.bannerSeconds))
                        } catch {
                            return
                        }
                        self.lastCipher = nil
                    }
            }
            ForEach(jobs.active.filter { $0.profileID == signal.currentID && $0.contact == chat }) { job in
                FileJobCard(job: job).padding(.horizontal, 12).padding(.bottom, 4)
            }
            if signal.canWrite(chat) {
                ChatInputBar(focused: $composerFocused, onPaste: decryptClipboard, onAttach: attach, onSend: encrypt)
            } else {
                Text(group.flatMap(GroupText.status) ?? String(localized: "You are not a member of this group"))
                    .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 20).padding(.vertical, 16)
            }
        }
        .contentShape(Rectangle())
    }

    private func sendUpdate() {
        guard !sending else { return }
        sending = true
        errorText = nil
        Task { @MainActor in
            await Task.yield()
            defer { sending = false }
            do {
                let produced = try signal.sendGroupUpdate(groupID)
                if !produced.isEmpty { tokens = GroupTokens(kind: .update, tokens: produced) }
            } catch {
                errorText = GroupText.failure(error, in: group, signal: signal)
            }
        }
    }

    private func encrypt(_ raw: String) async -> Bool {
        errorText = nil
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return false }
        do {
            let sent = try await signal.encryptGroup(text, id: groupID)
            Clipboard.copyCipher(sent.cipher)
            lastCipher = SentCipher(text: sent.cipher, hidden: sent.hidden)
            return true
        } catch GroupError.notMember {
            errorText = String(localized: "You are not a member of this group")
        } catch SignalServiceError.storageUnavailable {
            errorText = SignalServiceError.storageUnavailable.errorDescription
        } catch {
            errorText = String(localized: "Could not encrypt the message.")
        }
        return false
    }

    private func decryptClipboard() async {
        errorText = nil
        guard let clip = UIPasteboard.general.string, !clip.isEmpty else {
            errorText = String(localized: "Clipboard is empty.")
            return
        }
        let changeCount = UIPasteboard.general.changeCount
        let probe = await Task.detached(priority: .userInitiated) { SignalWire.Probe(clip) }.value
        do {
            let opened = try signal.open(clip, probe: probe)
            if PrivacyConfig.clipboardClearOnDecrypt { Clipboard.clearIfUnchanged(since: changeCount) }
            if case .text(let from, let title, _, _, _) = opened, from != chat {
                errorText = SignalServiceError.decryptedForOtherContact(title).errorDescription
            }
        } catch {
            errorText = ChatView.decryptFailureMessage(for: error, encrypted: !probe.candidates.isEmpty)
        }
    }
}

struct GroupInfoView: View {
    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var lock: LockGate
    @Environment(\.dismiss) private var dismiss
    let groupID: String
    let onTokens: (GroupTokens) -> Void
    let onSendUpdate: () -> Void

    private enum Action: Identifiable {
        case close
        case leave
        case delete

        var id: Self { self }

        var title: LocalizedStringKey {
            switch self {
            case .close: return "Close group"
            case .leave: return "Leave group"
            case .delete: return "Delete group"
            }
        }

        var message: LocalizedStringKey {
            switch self {
            case .close: return "Members will no longer be able to write to the group."
            case .leave: return "The group keys on this device will be deleted."
            case .delete: return "The group chat and its keys will be deleted from this device."
            }
        }
    }

    @State private var comparing: Contact?
    @State private var inviting = false
    @State private var renaming = false
    @State private var renameText = ""
    @State private var confirm: Action?
    @State private var errorText: String?

    private var group: GroupView? { signal.groups.first { $0.id == groupID } }

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                if let group {
                    ScrollView {
                        VStack(spacing: 16) {
                            if group.isOwner, group.active, group.keysAgeDays >= GroupFormat.retentionDays {
                                notice(String(localized: "The group keys have not been refreshed for over 30 days"))
                            }
                            if let status = GroupText.status(group) { notice(status) }
                            members(group)
                            if group.isOwner, group.active, !group.requests.isEmpty { requests(group) }
                            actions(group)
                            if let errorText { ErrorBanner(text: errorText) }
                        }
                        .padding(20)
                    }
                }
            }
            .navigationTitle(group?.name ?? "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
            .sheet(item: $comparing) { CompareKeysView(contact: $0).softScrollEdges() }
            .sheet(isPresented: $inviting) {
                if let group {
                    GroupInviteView(group: group) { invite in
                        onTokens(GroupTokens(kind: .invite, tokens: [invite]))
                    }
                    .softScrollEdges()
                }
            }
            .alert("Rename group", isPresented: $renaming) {
                TextField("Group name", text: $renameText)
                Button("Save") { perform { try signal.renameGroup(groupID, to: renameText) } }
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog(confirm?.title ?? "", isPresented: Binding(get: { confirm != nil },
                                                                           set: { if !$0 { confirm = nil } }),
                                titleVisibility: .visible, presenting: confirm) { action in
                Button(action.title, role: .destructive) { run(action) }
            } message: { action in
                Text(action.message)
            }
            .onChange(of: lock.isLocked) { _, locked in
                if locked {
                    comparing = nil
                    inviting = false
                    renaming = false
                    confirm = nil
                }
            }
        }
    }

    private func notice(_ text: String) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(KTheme.accent)
            Text(text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(KTheme.accent.opacity(0.12)))
    }

    private func name(_ fingerprint: String) -> String {
        GroupText.name(fingerprint, in: group, signal: signal)
    }

    private func members(_ group: GroupView) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            FieldLabel("Members: \(group.members.count)")
            ForEach(group.members) { member in
                memberRow(member, in: group)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
    }

    private func memberRow(_ member: GroupMemberView, in group: GroupView) -> some View {
        let displayName = name(member.fingerprint)
        var notes: [String] = []
        if member.owner { notes.append(String(localized: "Owner")) }
        if group.removals.contains(member.fingerprint) { notes.append(String(localized: "Being removed")) }
        if group.departures.contains(member.fingerprint) { notes.append(String(localized: "Leaving the group")) }
        if !member.me, !signal.verified.contains(member.fingerprint),
           !signal.contacts.contains(where: { $0.fingerprint == member.fingerprint }) {
            notes.append(String(localized: "Key not verified"))
        }
        let removing = group.removals.contains(member.fingerprint)
        return HStack(spacing: 12) {
            Button {
                if !member.me { comparing = Contact(fingerprint: member.fingerprint, displayName: displayName) }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(displayName).font(.kBody().weight(.medium)).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                    if !notes.isEmpty {
                        Text(verbatim: notes.joined(separator: " \u{00B7} ")).font(.kLabel())
                            .foregroundStyle(KTheme.textSecondary).lineLimit(1)
                    }
                    if !member.me {
                        ShortSafetyCode(fingerprint: member.fingerprint, verified: signal.verified.contains(member.fingerprint))
                            .font(.system(size: 10, design: .monospaced)).foregroundStyle(KTheme.textSecondary)
                            .lineLimit(1).minimumScaleFactor(0.8)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if group.isOwner, group.active, !member.me {
                Menu {
                    Button(role: removing ? nil : .destructive) {
                        perform { try signal.setGroupRemoval(groupID, fingerprint: member.fingerprint, removed: !removing) }
                    } label: {
                        Label(removing ? "Keep in group" : "Remove from group", systemImage: removing ? "checkmark" : "xmark")
                    }
                } label: {
                    Image(systemName: "ellipsis").font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(KTheme.textSecondary).frame(width: 36, height: 36)
                }
            }
        }
        .padding(.vertical, 6)
    }

    private func requests(_ group: GroupView) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            FieldLabel("Join requests")
            ForEach(group.requests, id: \.fingerprint) { request in
                VStack(alignment: .leading, spacing: 6) {
                    Text(GroupWire.memberLabel(request.fingerprint, contacts: signal.contacts,
                                               names: [request.fingerprint: request.name]))
                        .font(.kBody().weight(.medium)).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                    ShortSafetyCode(fingerprint: request.fingerprint, verified: signal.verified.contains(request.fingerprint))
                        .font(.system(size: 10, design: .monospaced)).foregroundStyle(KTheme.textSecondary)
                        .lineLimit(1).minimumScaleFactor(0.8)
                    if request.approved {
                        Text("Accepted").font(.kLabel()).foregroundStyle(Color(red: 0.2, green: 0.72, blue: 0.45))
                        Button(role: .destructive) {
                            perform { try signal.answerJoin(groupID, fingerprint: request.fingerprint, approved: false) }
                        } label: {
                            Text("Decline").foregroundStyle(KTheme.danger)
                        }
                        .buttonStyle(SecondaryButtonStyle())
                    } else {
                        HStack(spacing: 10) {
                            Button("Accept") {
                                perform { try signal.answerJoin(groupID, fingerprint: request.fingerprint, approved: true) }
                            }
                            .buttonStyle(SecondaryButtonStyle(accent: true))
                            Button(role: .destructive) {
                                perform { try signal.answerJoin(groupID, fingerprint: request.fingerprint, approved: false) }
                            } label: {
                                Text("Decline").foregroundStyle(KTheme.danger)
                            }
                            .buttonStyle(SecondaryButtonStyle())
                        }
                    }
                }
                .padding(.vertical, 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
    }

    @ViewBuilder
    private func actions(_ group: GroupView) -> some View {
        if group.isOwner, group.active {
            Button(action: onSendUpdate) { Label("Send update", systemImage: "paperplane.fill") }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(!group.updatePending)
            Button { inviting = true } label: { Label("Invite", systemImage: "person.badge.plus") }
                .buttonStyle(SecondaryButtonStyle(accent: true))
            if group.canResend { resendButton }
            Button { perform { try signal.refreshGroupKeys(groupID) } } label: {
                Label("Refresh keys", systemImage: "key.fill")
            }
            .buttonStyle(SecondaryButtonStyle(accent: true))
            Button { renameText = group.name; renaming = true } label: { Label("Rename group", systemImage: "pencil") }
                .buttonStyle(SecondaryButtonStyle(accent: true))
            dangerButton("Close group", icon: "xmark") { confirm = .close }
        } else if group.active {
            dangerButton("Leave group", icon: "rectangle.portrait.and.arrow.right") { confirm = .leave }
        } else {
            if group.canResend { resendButton }
            dangerButton("Delete group", icon: "trash") { confirm = .delete }
        }
    }

    private var resendButton: some View {
        Button {
            let resent = signal.groupUpdateTokens(groupID)
            if !resent.isEmpty { onTokens(GroupTokens(kind: .update, tokens: resent)) }
        } label: { Label("Send the update again", systemImage: "square.and.arrow.up") }
            .buttonStyle(SecondaryButtonStyle(accent: true))
    }

    private func dangerButton(_ title: LocalizedStringKey, icon: String, action: @escaping () -> Void) -> some View {
        Button(role: .destructive, action: action) {
            Label(title, systemImage: icon).foregroundStyle(KTheme.danger)
        }
        .buttonStyle(SecondaryButtonStyle())
    }

    private func perform(_ body: () throws -> Void) {
        errorText = nil
        do {
            try body()
        } catch {
            errorText = GroupText.failure(error, in: group, signal: signal)
        }
    }

    private func run(_ action: Action) {
        errorText = nil
        Task { @MainActor in
            do {
                switch action {
                case .close:
                    try signal.closeGroup(groupID)
                    let produced = try signal.sendGroupUpdate(groupID)
                    if !produced.isEmpty { onTokens(GroupTokens(kind: .update, tokens: produced)) } else { dismiss() }
                case .leave:
                    if let notice = try await signal.leaveGroup(groupID) {
                        onTokens(GroupTokens(kind: .leave, tokens: [notice]))
                    } else {
                        dismiss()
                    }
                case .delete:
                    try signal.deleteGroup(groupID)
                    dismiss()
                }
            } catch {
                errorText = GroupText.failure(error, in: group, signal: signal)
            }
        }
    }
}

struct GroupInviteView: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.dismiss) private var dismiss
    let group: GroupView
    let onInvite: (String) -> Void

    @State private var chosen: Set<String> = []
    @State private var errorText: String?

    var body: some View {
        let members = Set(group.members.map(\.fingerprint))
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        ContactPicker(contacts: signal.contacts, chosen: chosen, excluded: members) { fingerprint in
                            errorText = nil
                            if chosen.contains(fingerprint) {
                                chosen.remove(fingerprint)
                            } else if members.count + chosen.count >= GroupFormat.maxMembers {
                                errorText = String(localized: "A group can have at most 15 members")
                            } else {
                                chosen.insert(fingerprint)
                            }
                        }
                        if let errorText { ErrorBanner(text: errorText) }
                        Button {
                            do {
                                let invitees = signal.contacts.map(\.fingerprint).filter { chosen.contains($0) }
                                let invite = try signal.groupInvite(group.id, invitees: invitees)
                                onInvite(invite)
                                dismiss()
                            } catch {
                                errorText = GroupText.failure(error, in: group, signal: signal)
                            }
                        } label: {
                            Label("Invite", systemImage: "person.badge.plus")
                        }
                        .buttonStyle(PrimaryButtonStyle())
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Invite")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Cancel") { dismiss() } } }
        }
    }
}
