import SwiftUI
import UIKit
import Combine
import CipherCore
import LibSignalClient

struct ChatView: View {
    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var lock: LockGate
    @EnvironmentObject private var files: FileCenter
    @ObservedObject private var jobs = FileJobs.shared
    @Environment(\.dismiss) private var dismiss
    let contact: Contact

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
    @State private var confirmDeleteContact = false
    @State private var renaming = false
    @State private var comparing = false
    @State private var renameText = ""
    @State private var purgeTimer = Timer.publish(every: 5, on: .main, in: .common).autoconnect()
    private func delete(_ message: ChatMessage) -> Bool {
        let before = msgs.count
        signal.deleteMessage(message, from: contact)
        return msgs.count < before
    }


    private var live: Contact { signal.contacts.first { $0.fingerprint == contact.fingerprint } ?? contact }
    private var msgs: [ChatMessage] { signal.messages[contact.fingerprint] ?? [] }
    private var currentPreset: AutoDeletePreset { AutoDeletePreset.matching(signal.autoDeleteInterval(for: contact.fingerprint)) }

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
        .navigationTitle(live.displayName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 1) {
                    Text(live.displayName)
                        .font(.kHeadline())
                        .foregroundStyle(KTheme.textPrimary)
                        .lineLimit(1)
                    ShortSafetyCode(fingerprint: live.fingerprint, verified: signal.verified.contains(live.fingerprint))
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundStyle(KTheme.textSecondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                }
                .accessibilityElement(children: .combine)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button { comparing = true } label: {
                        Label("Compare keys", systemImage: "checkmark.shield")
                    }
                    Menu {
                        ForEach(AutoDeletePreset.allCases) { preset in
                            Button { signal.setAutoDelete(preset.seconds, for: contact) } label: {
                                Label(preset.title, systemImage: currentPreset == preset ? "checkmark" : "timer")
                            }
                        }
                    } label: { Label("Disappearing messages", systemImage: "timer") }
                    Button { renameText = live.displayName; renaming = true } label: {
                        Label("Rename contact", systemImage: "pencil")
                    }
                    Button(role: .destructive) { confirmClear = true } label: {
                        Label("Clear chat", systemImage: "trash")
                    }
                    Button(role: .destructive) { confirmDeleteContact = true } label: {
                        Label("Delete contact & chat", systemImage: "person.badge.minus")
                    }
                } label: { Image(systemName: "ellipsis.circle") }
                .confirmationDialog("Delete this conversation? This can't be undone.",
                                    isPresented: $confirmClear, titleVisibility: .visible) {
                    Button("Clear chat", role: .destructive) { signal.clearChat(contact) }
                }
                .confirmationDialog("Delete this contact and your conversation? Their key and session are erased from this device; your own key stays. This can't be undone.",
                                    isPresented: $confirmDeleteContact, titleVisibility: .visible) {
                    Button("Delete contact & chat", role: .destructive) {
                        if signal.removeContact(contact) {
                            dismiss()
                        } else {
                            errorText = String(localized: "Could not delete this contact — try again.")
                        }
                    }
                }
                .alert("Rename contact", isPresented: $renaming) {
                    TextField("Name", text: $renameText)
                    Button("Save") { signal.renameContact(contact, to: renameText) }
                    Button("Cancel", role: .cancel) {}
                }
            }
        }
        .sheet(isPresented: $comparing) { CompareKeysView(contact: live).softScrollEdges() }
        .onAppear { signal.reloadCurrentFromDisk() }
        .onReceive(purgeTimer) { _ in signal.purgeExpiredMessages() }
        .onChange(of: lock.isLocked) { _, locked in
            if locked {
                renaming = false
                comparing = false
            }
        }
        .onChange(of: signal.contacts) { _, list in
            if signal.isLoaded, !list.contains(where: { $0.fingerprint == contact.fingerprint }) { dismiss() }
        }
    }

    private var messageList: some View {
        ChatTimeline(messages: msgs, delete: delete, onTap: { composerFocused = false }) {
            if msgs.isEmpty { hint }
            if currentPreset != .off { autoDeleteHint }
        } row: { message, remove in
            row(message, remove: remove)
        }
    }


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
            ForEach(jobs.active.filter { $0.profileID == signal.currentID && $0.contact == contact.fingerprint }) { job in
                FileJobCard(job: job).padding(.horizontal, 12).padding(.bottom, 4)
            }
            ChatInputBar(focused: $composerFocused, onPaste: decryptClipboard, onAttach: attach, onSend: encrypt)
        }
        .contentShape(Rectangle())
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

    private var hint: some View {
        Text("Your chat history with your contact will be stored here. You can also encrypt and decrypt a message here.")
            .font(.kMono()).foregroundStyle(KTheme.textSecondary)
            .multilineTextAlignment(.center).padding(.vertical, 8)
    }

    @ViewBuilder
    private func row(_ m: ChatMessage, remove: @escaping (ChatMessage) -> Void) -> some View {
        if let file = m.file {
            HStack {
                if m.mine { Spacer(minLength: 40) }
                FileBubble(profileID: signal.currentID, file: file, mine: m.mine,
                           fill: m.mine ? AnyShapeStyle(KTheme.accentGradient) : AnyShapeStyle(ChatBubble.incomingFill)) {
                    composerFocused = false
                    files.show(SignalService.OpenedFile(profileID: signal.currentID, chat: live.fingerprint, title: live.displayName,
                                                        message: m, file: file))
                } onDelete: {
                    remove(m)
                }
                if !m.mine { Spacer(minLength: 40) }
            }
        } else {
            ChatBubble(text: m.text, mine: m.mine) { remove(m) }
        }
    }

    private func attach(gallery: Bool) {
        errorText = nil
        composerFocused = false
        let profileID = signal.currentID
        Task {
            let origins = gallery ? await FilePresenter.media() : await FilePresenter.documents()
            guard !origins.isEmpty else { return }
            let outcome = await files.exchange(origins, profileID: profileID, contact: contact.fingerprint, signal: signal)
            errorText = outcome.error
            await files.deliver(outcome.sealed)
        }
    }

    private func encrypt(_ raw: String) async -> Bool {
        errorText = nil
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return false }
        do {
            let sent = try await signal.encrypt(text, to: contact)
            Clipboard.copyCipher(sent.cipher)
            lastCipher = SentCipher(text: sent.cipher, hidden: sent.hidden)
            return true
        } catch {
            errorText = (error as? SignalServiceError)?.errorDescription
                ?? String(localized: "Could not encrypt the message.")
            return false
        }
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
            _ = try signal.decrypt(clip, from: contact, probe: probe)
            if PrivacyConfig.clipboardClearOnDecrypt { Clipboard.clearIfUnchanged(since: changeCount) }
        } catch {
            if case SignalServiceError.decryptedForOtherContact = error {
                errorText = ChatView.decryptFailureMessage(for: error, encrypted: true)
                return
            }
            guard let opened = try? signal.openGroupMessage(clip, probe: probe) else {
                errorText = ChatView.decryptFailureMessage(for: error, encrypted: !probe.candidates.isEmpty)
                return
            }
            if PrivacyConfig.clipboardClearOnDecrypt { Clipboard.clearIfUnchanged(since: changeCount) }
            if case .text(_, let title, _, _, _) = opened {
                errorText = SignalServiceError.decryptedForOtherContact(title).errorDescription
            }
        }
    }

    static func decryptFailureMessage(for error: Error, encrypted: Bool) -> String {
        if !encrypted {
            return String(localized: """
            The clipboard has no ciphertext. Copy the encrypted message. Also update Kryptos if it has not been \
            updated, new and old versions are not compatible, all users must update to the latest version.
            """)
        }
        switch error {
        case CipherError.unsupportedFormat:
            return String(localized: "This message was made by a newer version of Kryptos. Update the app to read it.")
        case SignalServiceError.sessionLost, SignalError.sessionNotFound:
            return String(localized: "The secure session with this contact is gone. Exchange keys with the other person again.")
        case SignalServiceError.decryptedForOtherContact(let name):
            return String(localized: "This message is from another contact: \(name).")
        case SignalError.duplicatedMessage:
            return String(localized: "This message has already been decrypted.")
        case SignalError.invalidKeyIdentifier:
            return String(localized: """
            The message was encrypted with a key that has already been used or has expired. Exchange keys \
            with your contact again.
            """)
        default:
            return String(localized: """
            Could not decrypt. If every message fails to decrypt, exchange keys with the contact again. Also update \
            Kryptos if it has not been updated, new and old versions are not compatible, all users must update to \
            the latest version.
            """)
        }
    }
}


struct ChatInputBar: View {
    let focused: FocusState<Bool>.Binding
    let onPaste: () async -> Void
    let onAttach: ((Bool) -> Void)?
    let onSend: (String) async -> Bool

    @EnvironmentObject private var lock: LockGate
    @State private var draft = ""
    @State private var busy = false

    var body: some View {
        let empty = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return HStack(spacing: 10) {
            Button {
                guard !busy else { return }
                busy = true
                Task { await onPaste(); busy = false }
            } label: {
                Image(systemName: "tray.and.arrow.down.fill")
                    .font(.system(size: 19, weight: .semibold)).foregroundStyle(KTheme.accent)
                    .frame(width: 48, height: 48)
            }
            .glassSurface(Circle(), interactive: true)
            .disabled(busy)

            TextField("Message", text: $draft, axis: .vertical)
                .focused(focused)
                .lineLimit(1 ... 4)
                .padding(.leading, 18).padding(.trailing, onAttach == nil ? 18 : 46).padding(.vertical, 14)
                .overlay(alignment: .bottomTrailing) {
                    if let onAttach { FileAttachButton(action: onAttach) }
                }
                .glassSurface(Capsule())

            Button {
                guard !busy else { return }
                busy = true
                let text = draft
                Task {
                    if await onSend(text) { draft = "" }
                    busy = false
                }
            } label: {
                Image(systemName: busy ? "hourglass" : "lock.fill")
                    .font(.system(size: 19, weight: .semibold)).foregroundStyle(.white)
                    .frame(width: 48, height: 48)
            }
            .glassSurface(Circle(), tint: KTheme.accent, interactive: true)
            .onChange(of: lock.isLocked) { _, locked in if locked { draft = "" } }
            .shadow(color: KTheme.accent.opacity(empty ? 0 : 0.35), radius: 10, y: 3)
            .opacity(empty ? 0.55 : 1)
            .disabled(empty || busy)
        }
        .padding(.horizontal, 12)
        .padding(.top, 6)
        .padding(.bottom, 4)
    }
}

struct ChatBubble: View {
    static let incomingFill = Color(light: UIColor.white,
                                    dark: UIColor(red: 0.16, green: 0.17, blue: 0.21, alpha: 1))

    let text: String
    let mine: Bool
    let onDelete: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        return HStack {
            if mine { Spacer(minLength: 40) }
            LinkedText(text: text, color: mine ? .white : KTheme.link)
                .font(.kBody())
                .foregroundStyle(mine ? .white : KTheme.textPrimary)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .background(shape.fill(mine ? AnyShapeStyle(KTheme.accentGradient) : AnyShapeStyle(Self.incomingFill)))
                .overlay { if !mine { shape.strokeBorder(KTheme.hairline, lineWidth: 1) } }
                .shadow(color: .black.opacity(mine ? 0 : 0.06), radius: 3, y: 1)
                .contentShape(shape)
                .contentShape(.contextMenuPreview, shape)
                .contextMenu {
                    Button { Clipboard.copy(text) } label: { Label("Copy", systemImage: "doc.on.doc") }
                    Button(role: .destructive, action: onDelete) {
                        Label("Delete message", systemImage: "trash")
                    }
                }
            if !mine { Spacer(minLength: 40) }
        }
    }
}

struct SentCipherBanner: View {
    let text: String
    let hidden: Bool
    let onClose: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: hidden ? "text.word.spacing" : "checkmark.circle.fill")
                .foregroundStyle(Color(red: 0.2, green: 0.72, blue: 0.45))
            Text(hidden
                 ? "Hidden in text and copied. Send it to your contact."
                 : "Encrypted and copied. Send it to your contact.")
                .font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
            ShareLink(item: text) { Image(systemName: "square.and.arrow.up").foregroundStyle(KTheme.accent) }
            Button(action: onClose) { Image(systemName: "xmark.circle.fill").foregroundStyle(KTheme.textSecondary) }
        }
        .padding(.horizontal, 14).padding(.vertical, 11)
        .glassSurface(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .padding(.horizontal, 12)
        .padding(.bottom, 2)
    }
}
