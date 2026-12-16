import SwiftUI
import UIKit
import CipherCore

enum PasswordOutcome: Sendable {
    case done(String)
    case failed(String)
}

struct QuickEncryptView: View {
    enum Mode {
        case encrypt, decrypt
        var title: LocalizedStringKey { self == .encrypt ? "Encrypt" : "Decrypt" }
        var icon: String { self == .encrypt ? "lock.fill" : "lock.open.fill" }
    }

    @EnvironmentObject private var lock: LockGate
    @State private var mode: Mode = .encrypt
    @State private var passphrase = ""
    @State private var input = ""
    @State private var output = ""
    @State private var errorText: String?
    @State private var copied = false
    @State private var autoCopied = false
    @State private var busy = false
    @State private var detect: Task<Void, Never>?

    var body: some View {
        ScreenScaffold("Password",
                       subtitle: "A simple symmetric mode. Anyone who knows the password can decrypt the text.") {
            Picker("", selection: $mode) {
                Text("Encrypt").tag(Mode.encrypt)
                Text("Decrypt").tag(Mode.decrypt)
            }
            .pickerStyle(.segmented)

            inputCard

            if let errorText { banner(errorText) }
            if autoCopied { CopiedBanner() }
            if !output.isEmpty { outputCard }
        }
        .onChange(of: input) { _, newValue in autoDetect(newValue) }
        .onChange(of: lock.isLocked) { _, locked in
            guard locked else { return }
            input = ""
            output = ""
            passphrase = ""
            errorText = nil
            copied = false
            autoCopied = false
            detect?.cancel()
        }
        .animation(.easeInOut(duration: 0.25), value: output)
        .animation(.easeInOut(duration: 0.25), value: errorText)
    }

    private var passphraseTooShort: Bool {
        mode == .encrypt && !passphrase.isEmpty && passphrase.count < Kryptos.minPasswordLength
    }

    private var inputCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            fieldLabel("PASSWORD")
            VStack(alignment: .leading, spacing: 6) {
                SecureField("shared password", text: $passphrase)
                    .font(.kBody())
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .padding(12)
                    .background(FieldBackground(error: passphraseTooShort))
                if passphraseTooShort {
                    FieldError("At least 6 characters")
                }
            }
            .animation(.easeInOut(duration: 0.18), value: passphraseTooShort)

            fieldLabel(mode == .encrypt ? "MESSAGE TEXT" : "ENCRYPTED BLOCK")
            TextEditor(text: $input)
                .font(mode == .encrypt ? .kBody() : .kMono())
                .frame(minHeight: 130)
                .scrollContentBackground(.hidden)
                .padding(8)
                .background(FieldBackground())

            HStack(spacing: 12) {
                Button { paste() } label: {
                    Label("Paste", systemImage: "doc.on.clipboard")
                }
                .buttonStyle(SecondaryButtonStyle(accent: true))

                Button(action: run) {
                    Label(busy ? "Working…" : mode.title, systemImage: busy ? "hourglass" : mode.icon)
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(busy || (mode == .encrypt && passphrase.count < Kryptos.minPasswordLength))
            }
        }
        .glassCard()
    }

    private var outputCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            fieldLabel(mode == .encrypt ? "READY. SEND IT TO YOUR CONTACT." : "DECRYPTED TEXT")
            ScrollView {
                if mode == .encrypt {
                    Text(output)
                        .font(.kMono())
                        .foregroundStyle(KTheme.textPrimary)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    SelectableLinkedText(text: output, color: KTheme.textPrimaryUI, linkColor: KTheme.linkUI)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .frame(maxHeight: 200)

            HStack(spacing: 12) {
                Button { copy() } label: {
                    Label(copied ? "Copied" : "Copy",
                          systemImage: copied ? "checkmark" : "doc.on.doc")
                }
                .buttonStyle(SecondaryButtonStyle(accent: true))

                PlaintextShareButton(text: output, plaintext: mode == .decrypt)
                    .buttonStyle(PrimaryButtonStyle())
            }
        }
        .glassCard()
    }

    private func fieldLabel(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(.kLabel())
            .foregroundStyle(KTheme.textSecondary)
    }

    private func banner(_ text: String) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
            Text(text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous)
            .fill(KTheme.danger.opacity(0.12))
            .overlay(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous)
                .strokeBorder(KTheme.danger.opacity(0.35), lineWidth: 1)))
    }

    private func run() {
        errorText = nil
        copied = false
        autoCopied = false
        guard !passphrase.isEmpty else { errorText = String(localized: "Enter a password."); return }
        guard !input.isEmpty else { errorText = String(localized: "Enter some text."); return }
        let text = input
        let secret = passphrase
        let current = mode
        let pad = PrivacyConfig.lengthPadding
        busy = true
        Task {
            let outcome = await Task.detached(priority: .userInitiated) {
                do {
                    switch current {
                    case .encrypt:
                        return PasswordOutcome.done(try Kryptos.encrypt(text: text, password: secret, pad: pad))
                    case .decrypt:
                        return PasswordOutcome.done(try Kryptos.decrypt(armored: text, password: secret))
                    }
                } catch {
                    return PasswordOutcome.failed(Self.friendlyMessage(for: error, decrypting: current == .decrypt))
                }
            }.value
            busy = false
            switch outcome {
            case .done(let value):
                output = value
                if current == .encrypt {
                    TypingRollbackMarker.bump()
                    Clipboard.copyCipher(value)
                    autoCopied = true
                }
            case .failed(let message):
                output = ""
                errorText = message
            }
        }
    }

    private func paste() {
        if let s = UIPasteboard.general.string { input = s }
    }

    private func copy() {
        if mode == .encrypt { Clipboard.copyCipher(output) } else { Clipboard.copy(output) }
        withAnimation { copied = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
            withAnimation { copied = false }
        }
    }

    private func autoDetect(_ text: String) {
        autoCopied = false
        detect?.cancel()
        guard mode == .encrypt, !text.isEmpty else { return }
        detect = Task { @MainActor in
            let encrypted = await Task.detached(priority: .userInitiated) {
                Kryptos.containsMessage(text)
            }.value
            guard !Task.isCancelled, encrypted, mode == .encrypt, input == text else { return }
            withAnimation { mode = .decrypt }
        }
    }

    nonisolated private static func friendlyMessage(for error: Error, decrypting: Bool) -> String {
        guard decrypting else { return String(localized: "Could not process the message.") }
        switch error as? CipherError {
        case .decryptionFailed:
            return String(localized: """
            Wrong password or corrupted data. Also update Kryptos if it has not been updated, new and old versions \
            are not compatible, all users must update to the latest version.
            """)
        case .notAKryptosMessage:
            return String(localized: """
            No Kryptos message found in the text. Also update Kryptos if it has not been updated, new and old \
            versions are not compatible, all users must update to the latest version.
            """)
        default:
            return String(localized: """
            Could not process the message. Also update Kryptos if it has not been updated, new and old versions \
            are not compatible, all users must update to the latest version.
            """)
        }
    }
}
