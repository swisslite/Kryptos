import SwiftUI

struct SessionsView: View {
    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var lock: LockGate
    @State private var showMyKey = false
    @State private var showAdd = false
    @State private var showProfiles = false
    @State private var confirmWipeAll = false
    @State private var confirmWipeContacts = false
    @State private var confirmDeleteContact: Contact?
    @State private var confirmClearChat: Contact?
    @State private var renameTarget: Contact?
    @State private var renameText = ""
    @State private var switchFailed = false
    @State private var showHowTo = false
    @State private var showNewGroup = false
    @State private var joinInvite: JoinInvite?
    @State private var pendingInvite: JoinInvite?
    @State private var created: (id: String, invite: String)?
    @State private var requestTokens: GroupTokens?
    @State private var tokens: GroupTokens?
    @State private var openGroup: String?
    @State private var confirmClearGroup: GroupView?

    private struct JoinInvite: Identifiable {
        let id = UUID()
        let text: String
        let name: String
    }

    private enum Entry: Identifiable {
        case group(GroupView)
        case contact(Contact)

        var id: String {
            switch self {
            case .group(let group): return group.chat
            case .contact(let contact): return contact.fingerprint
            }
        }
    }

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        if switchFailed || (signal.hasBooted && !signal.isLoaded && !signal.keyMaterialLost) {
                            switchFailedCard
                        }
                        if signal.keyMaterialLost { keyLostCard }
                        ForEach(signal.pendingJoins) { PendingJoinCell(join: $0) }
                        if signal.contacts.isEmpty && signal.groups.isEmpty && signal.pendingJoins.isEmpty {
                            engineCard
                            emptyCard
                        } else {
                            ForEach(orderedEntries) { entry in
                                switch entry {
                                case .group(let group):
                                    GroupCell(group: group,
                                              autoDelete: signal.autoDeleteInterval(for: group.chat) != nil,
                                              pinned: signal.pinned.contains(group.chat),
                                              onPin: { signal.setPinned(!signal.pinned.contains(group.chat), chat: group.chat) },
                                              onClear: { confirmClearChat = nil; confirmDeleteContact = nil; confirmClearGroup = group })
                                case .contact(let contact):
                                    ContactCell(contact: contact,
                                                autoDelete: signal.autoDeleteInterval(for: contact.fingerprint) != nil,
                                                pinned: signal.pinned.contains(contact.fingerprint),
                                                verified: signal.verified.contains(contact.fingerprint),
                                                onPin: { signal.setPinned(!signal.pinned.contains($0.fingerprint), for: $0) },
                                                onRename: { renameText = $0.displayName; renameTarget = $0 },
                                                onClear: { confirmDeleteContact = nil; confirmClearChat = $0 },
                                                onDelete: { confirmClearChat = nil; confirmDeleteContact = $0 })
                                }
                            }
                        }
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Chats")
            .navigationDestination(isPresented: $showHowTo) { HowToView() }
            .navigationDestination(item: $openGroup) { GroupChatView(groupID: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { showMyKey = true } label: { Image(systemName: "qrcode") }
                }
                ToolbarItem(placement: .principal) {
                    Menu {
                        ForEach(signal.profiles) { p in
                            Button { switchFailed = !signal.switchTo(p.id) } label: {
                                Label(p.name, systemImage: p.id == signal.currentID ? "checkmark" : "person")
                            }
                        }
                        Divider()
                        Button { showProfiles = true } label: { Label("Manage profiles…", systemImage: "person.crop.circle.badge.plus") }
                    } label: {
                        HStack(spacing: 4) {
                            Text(signal.currentProfile?.name ?? "Chats").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                                .lineLimit(1)
                            Image(systemName: "chevron.down").font(.caption2).foregroundStyle(KTheme.textSecondary)
                        }
                        .frame(maxWidth: KTheme.barTitleWidth)
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button { showAdd = true } label: { Label("Add contact", systemImage: "person.badge.plus") }
                        Button { showNewGroup = true } label: { Label("Create group", systemImage: "person.3") }
                        Button { joinInvite = JoinInvite(text: "", name: "") } label: {
                            Label("Join a group", systemImage: "person.badge.key")
                        }
                        if !signal.contacts.isEmpty {
                            Divider()
                            Button(role: .destructive) { confirmWipeAll = true } label: {
                                Label("Clear all chats", systemImage: "trash")
                            }
                            Button(role: .destructive) { confirmWipeContacts = true } label: {
                                Label("Delete contacts & chats", systemImage: "person.2.slash")
                            }
                        }
                    } label: { Image(systemName: "ellipsis.circle") }
                    .confirmationDialog("Delete every conversation? Contacts stay, message history is deleted. This can't be undone.",
                                        isPresented: $confirmWipeAll, titleVisibility: .visible) {
                        Button("Clear all chats", role: .destructive) { signal.wipeAllChats() }
                    }
                    .confirmationDialog("Delete every contact and conversation? Their keys and sessions are erased from this device; your own key stays. This can't be undone.",
                                        isPresented: $confirmWipeContacts, titleVisibility: .visible) {
                        Button("Delete contacts & chats", role: .destructive) { signal.wipeContactsAndChats() }
                    }
                }
            }
            .sheet(isPresented: $showMyKey) { MyKeyView().softScrollEdges() }
            .sheet(isPresented: $showAdd, onDismiss: afterAdd) {
                AddContactView(onInvite: { pendingInvite = JoinInvite(text: $0, name: $1) }).softScrollEdges()
            }
            .sheet(isPresented: $showNewGroup, onDismiss: afterNewGroup) {
                NewGroupView { id, invite in created = (id, invite) }.softScrollEdges()
            }
            .sheet(item: $joinInvite, onDismiss: afterJoin) { invite in
                JoinGroupView(initial: invite.text, initialName: invite.name) { request in
                    requestTokens = GroupTokens(kind: .request, tokens: [request])
                }
                .softScrollEdges()
            }
            .sheet(item: $tokens) { GroupTokensView(tokens: $0).softScrollEdges() }
            .sheet(isPresented: $showProfiles) { ProfilesView().softScrollEdges() }
            .alert("Rename contact",
                   isPresented: presenting($renameTarget),
                   presenting: renameTarget) { target in
                TextField("Name", text: $renameText)
                Button("Save") { signal.renameContact(target, to: renameText) }
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog("Delete this conversation? This can't be undone.",
                                isPresented: presenting($confirmClearChat), titleVisibility: .visible,
                                presenting: confirmClearChat) { target in
                Button("Clear chat", role: .destructive) { signal.clearChat(target) }
            }
            .confirmationDialog("Delete this contact and your conversation? Their key and session are erased from this device; your own key stays. This can't be undone.",
                                isPresented: presenting($confirmDeleteContact), titleVisibility: .visible,
                                presenting: confirmDeleteContact) { target in
                Button("Delete contact & chat", role: .destructive) { signal.removeContact(target) }
            }
            .confirmationDialog("Delete this conversation? This can't be undone.",
                                isPresented: presenting($confirmClearGroup), titleVisibility: .visible,
                                presenting: confirmClearGroup) { target in
                Button("Clear chat", role: .destructive) { signal.clearChat(chat: target.chat) }
            }
        }
        .onAppear { signal.reloadCurrentFromDisk() }
        .onChange(of: lock.isLocked) { _, locked in
            guard locked else { return }
            showMyKey = false
            showAdd = false
            showProfiles = false
            renameTarget = nil
            confirmClearChat = nil
            confirmDeleteContact = nil
            showNewGroup = false
            joinInvite = nil
            tokens = nil
            pendingInvite = nil
            created = nil
            requestTokens = nil
            confirmClearGroup = nil
        }
    }

    private func presenting<T>(_ target: Binding<T?>) -> Binding<Bool> {
        Binding(get: { target.wrappedValue != nil },
                set: { if !$0 { target.wrappedValue = nil } })
    }

    private var orderedEntries: [Entry] {
        let entries = signal.groups.map(Entry.group) + signal.contacts.map(Entry.contact)
        let pinned = signal.pinned
        guard !pinned.isEmpty else { return entries }
        return entries.filter { pinned.contains($0.id) } + entries.filter { !pinned.contains($0.id) }
    }

    private func afterAdd() {
        guard let pendingInvite else { return }
        self.pendingInvite = nil
        joinInvite = pendingInvite
    }

    private func afterNewGroup() {
        guard let created else { return }
        self.created = nil
        openGroup = created.id
        tokens = GroupTokens(kind: .invite, tokens: [created.invite])
    }

    private func afterJoin() {
        guard let requestTokens else { return }
        self.requestTokens = nil
        tokens = requestTokens
    }

    private var engineCard: some View {
        HStack(spacing: 12) {
            Image(systemName: "checkmark.seal.fill")
                .foregroundStyle(Color(red: 0.2, green: 0.72, blue: 0.45))
            VStack(alignment: .leading, spacing: 2) {
                Text("Signal engine").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                Text("Chats run on the official libsignal.")
                    .font(.kBody()).foregroundStyle(KTheme.textSecondary)
            }
            Spacer(minLength: 0)
        }
        .glassCard()
    }

    private var switchFailedCard: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
            Text("Secure storage is unavailable right now. Try again in a moment.")
                .font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous)
            .fill(KTheme.danger.opacity(0.12)))
    }

    private var keyLostCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
                Text("This profile's key is gone").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                Spacer(minLength: 0)
            }
            Text("The data saved for this profile can no longer be decrypted. Open the profile menu above, choose Manage profiles and regenerate the key to use this profile again — the old contacts and messages cannot be recovered.")
                .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Button { showProfiles = true } label: {
                Label("Manage profiles…", systemImage: "person.crop.circle.badge.plus")
            }
            .buttonStyle(SecondaryButtonStyle(accent: true))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
    }

    private var emptyCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            Image(systemName: "bubble.left.and.bubble.right.fill")
                .font(.system(size: 26, weight: .semibold)).foregroundStyle(KTheme.accent)
            Text("No conversations yet").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
            Text("To start a conversation, you need to exchange keys with your contact and set up Kryptos in other apps. A step-by-step guide is in the “[How to use](kryptos://howto)” section")
                .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                .tint(KTheme.accent)
                .environment(\.openURL, OpenURLAction { url in
                    guard url.scheme == "kryptos", url.host == "howto" else { return .systemAction }
                    showHowTo = true
                    return .handled
                })
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
    }
}

private struct ContactCell: View {
    let contact: Contact
    let autoDelete: Bool
    let pinned: Bool
    let verified: Bool
    let onPin: (Contact) -> Void
    let onRename: (Contact) -> Void
    let onClear: (Contact) -> Void
    let onDelete: (Contact) -> Void

    private let shape = RoundedRectangle(cornerRadius: KTheme.corner, style: .continuous)

    var body: some View {
        NavigationLink { ChatView(contact: contact) } label: {
            row
                .contentShape(shape)
                .contentShape(.contextMenuPreview, shape)
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button { onPin(contact) } label: {
                Label(pinned ? "Unpin chat" : "Pin chat", systemImage: pinned ? "pin.slash" : "pin")
            }
            Button { onRename(contact) } label: {
                Label("Rename", systemImage: "pencil")
            }
            Button(role: .destructive) { onClear(contact) } label: {
                Label("Clear chat", systemImage: "trash")
            }
            Button(role: .destructive) { onDelete(contact) } label: {
                Label("Delete contact & chat", systemImage: "person.badge.minus")
            }
        }
    }

    private var row: some View {
        HStack(spacing: 14) {
            ZStack {
                Circle()
                    .fill(LinearGradient(colors: [KTheme.accent.opacity(0.26), KTheme.accent.opacity(0.12)],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                    .frame(width: 44, height: 44)
                    .overlay(Circle().strokeBorder(KTheme.accent.opacity(0.25), lineWidth: 1))
                Text(String(contact.displayName.prefix(1)).uppercased())
                    .font(.kHeadline()).foregroundStyle(KTheme.accent)
                    .dynamicTypeSize(...DynamicTypeSize.large)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(contact.displayName).font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                ShortSafetyCode(fingerprint: contact.fingerprint, verified: verified)
                    .font(.kMono())
                    .foregroundStyle(KTheme.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .dynamicTypeSize(...DynamicTypeSize.large)
            }
            Spacer(minLength: 0)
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
