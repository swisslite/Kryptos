import SwiftUI
import UIKit

struct PGPView: View {
    @EnvironmentObject private var pgp: PGPService
    @EnvironmentObject private var lock: LockGate

    enum Mode { case encrypt, decrypt }
    @State private var mode: Mode = .encrypt
    @State private var recipient: PGPRecipient?
    @State private var input = ""
    @State private var output = ""
    @State private var verification: PGPVerification?
    @State private var errorText: String?
    @State private var showMyKey = false
    @State private var showRecipients = false
    @State private var showKeys = false
    @State private var copied = false
    @State private var autoCopied = false
    @State private var working = false

    var body: some View {
        ScreenScaffold("PGP") {
            if pgp.busy && !pgp.ready {
                generatingCard
            } else {
                identityCard
                keyButtons
                Picker("", selection: $mode) {
                    Text("Encrypt").tag(Mode.encrypt)
                    Text("Decrypt").tag(Mode.decrypt)
                }
                .pickerStyle(.segmented)
                workCard
                if let errorText { banner(errorText) } else if let failure = pgp.failure { banner(failure) }
                if mode == .decrypt, let verification, !output.isEmpty { verificationBanner(verification) }
                if autoCopied { CopiedBanner() }
                if !output.isEmpty { outputCard }
            }
        }
        .sheet(isPresented: $showMyKey) { MyPGPKeyView(armoredKey: pgp.myPublicKey, title: pgp.currentIdentity?.name ?? String(localized: "My key")).softScrollEdges() }
        .sheet(isPresented: $showRecipients) { PGPRecipientsView().environmentObject(pgp).softScrollEdges() }
        .sheet(isPresented: $showKeys) { PGPKeysView().environmentObject(pgp).softScrollEdges() }
        .onChange(of: lock.isLocked) { _, locked in
            guard locked else { return }
            showMyKey = false
            showRecipients = false
            showKeys = false
            input = ""
            output = ""
            verification = nil
            errorText = nil
            copied = false
            autoCopied = false
        }
    }

    private var generatingCard: some View {
        HStack(spacing: 12) {
            ProgressView()
            Text("Generating your PGP keypair…").font(.kBody()).foregroundStyle(KTheme.textSecondary)
            Spacer(minLength: 0)
        }
        .glassCard()
    }

    private var identityCard: some View {
        let shape = RoundedRectangle(cornerRadius: KTheme.corner, style: .continuous)
        return Button { showKeys = true } label: {
            HStack(spacing: 12) {
                Image(systemName: "key.horizontal.fill")
                    .font(.system(size: 20, weight: .semibold)).foregroundStyle(KTheme.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text("YOUR KEY").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                    Text(pgp.currentIdentity?.name ?? String(localized: "My key")).font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                        .lineLimit(1)
                    Text(pgp.currentIdentity?.fingerprint ?? "").font(.kMono()).foregroundStyle(KTheme.textSecondary)
                        .lineLimit(1).minimumScaleFactor(0.5)
                }
                Spacer(minLength: 0)
                HStack(spacing: 4) {
                    Text("Manage").font(.kBody())
                    Image(systemName: "chevron.forward").font(.footnote.weight(.bold))
                }.foregroundStyle(KTheme.accent)
            }
            .glassCard()
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .disabled(pgp.busy)
    }

    private var keyButtons: some View {
        HStack(spacing: 10) {
            keyTile("My keys", icon: "key.fill") { showKeys = true }
            keyTile("Share key", icon: "square.and.arrow.up") { showMyKey = true }
            keyTile("Contacts", icon: "person.2.fill") { showRecipients = true }
        }
    }

    private func keyTile(_ title: LocalizedStringKey, icon: String, action: @escaping () -> Void) -> some View {
        let shape = RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous)
        return Button(action: action) {
            VStack(spacing: 7) {
                Image(systemName: icon).font(.system(size: 19, weight: .semibold)).foregroundStyle(KTheme.accent)
                Text(title).font(.kLabel()).foregroundStyle(KTheme.textPrimary)
                    .lineLimit(1).minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 14)
            .background(shape.fill(.ultraThinMaterial))
            .overlay(shape.strokeBorder(KTheme.hairline, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }

    private var workCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            if mode == .encrypt {
                fieldLabel("RECIPIENT")
                Menu {
                    ForEach(pgp.recipients) { r in Button(r.name) { recipient = r } }
                } label: {
                    HStack {
                        Text(recipient?.name ?? (pgp.recipients.isEmpty ? String(localized: "Add a recipient first") : String(localized: "Choose a recipient")))
                            .foregroundStyle(recipient == nil ? KTheme.textSecondary : KTheme.textPrimary)
                            .lineLimit(1)
                        Spacer()
                        Image(systemName: "chevron.up.chevron.down").foregroundStyle(KTheme.textSecondary)
                    }
                    .font(.kBody()).padding(12).background(FieldBackground())
                }
            }

            fieldLabel(mode == .encrypt ? "MESSAGE TEXT" : "PGP MESSAGE")
            TextEditor(text: $input)
                .font(mode == .encrypt ? .kBody() : .kMono())
                .frame(minHeight: 120).scrollContentBackground(.hidden)
                .padding(8).background(FieldBackground())

            HStack(spacing: 12) {
                Button { if let s = UIPasteboard.general.string { input = s } } label: {
                    Label("Paste", systemImage: "doc.on.clipboard")
                }.buttonStyle(SecondaryButtonStyle(accent: true))
                Button(action: run) {
                    Label(working ? "Working…" : (mode == .encrypt ? "Encrypt" : "Decrypt"),
                          systemImage: working ? "hourglass" : (mode == .encrypt ? "lock.fill" : "lock.open.fill"))
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(working)
            }
        }
        .glassCard()
    }

    private func verificationBanner(_ v: PGPVerification) -> some View {
        let (icon, color, text): (String, Color, LocalizedStringKey) = {
            switch v {
            case .verified(let signer):
                return ("checkmark.seal.fill", Color(red: 0.2, green: 0.72, blue: 0.45),
                        signer.isEmpty ? "Signature verified — from a saved recipient." : "Signature verified: \(signer)")
            case .unverified: return ("exclamationmark.triangle.fill", Color(red: 0.85, green: 0.6, blue: 0.1), "Decrypted, but the signature is unverified — add the sender to Recipients to verify.")
            }
        }()
        return HStack(spacing: 10) {
            Image(systemName: icon).foregroundStyle(color)
            Text(text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(color.opacity(0.12)))
    }

    private var outputCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            fieldLabel(mode == .encrypt ? "ENCRYPTED — SEND THIS" : "DECRYPTED TEXT")
            ScrollView {
                if mode == .encrypt {
                    Text(output).font(.kMono())
                        .foregroundStyle(KTheme.textPrimary).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    SelectableLinkedText(text: output, color: KTheme.textPrimaryUI, linkColor: KTheme.linkUI)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }.frame(maxHeight: 220)
            HStack(spacing: 12) {
                Button {
                    if mode == .encrypt { Clipboard.copyCipher(output) } else { Clipboard.copy(output) }
                    flash()
                } label: {
                    Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                }.buttonStyle(SecondaryButtonStyle(accent: true))
                PlaintextShareButton(text: output, plaintext: mode == .decrypt)
                    .buttonStyle(PrimaryButtonStyle())
            }
        }
        .glassCard()
    }

    private func fieldLabel(_ t: LocalizedStringKey) -> some View {
        Text(t).font(.kLabel()).foregroundStyle(KTheme.textSecondary)
    }

    private func banner(_ text: String) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
            Text(text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(KTheme.danger.opacity(0.12)))
    }

    private func run() {
        errorText = nil; output = ""; verification = nil; copied = false; autoCopied = false
        guard !input.isEmpty else { errorText = String(localized: "Enter some text."); return }
        let current = mode
        let chosen = recipient
        if current == .encrypt, chosen == nil {
            errorText = String(localized: "Choose a recipient.")
            return
        }
        let text = input
        working = true
        Task { @MainActor in
            do {
                if current == .encrypt, let chosen {
                    let cipher = try await pgp.encrypt(text, to: chosen)
                    output = cipher
                    TypingRollbackMarker.bump()
                    Clipboard.copyCipher(cipher)
                    autoCopied = true
                } else if current == .decrypt {
                    let result = try await pgp.decrypt(text)
                    output = result.text
                    verification = result.verification
                }
            } catch {
                errorText = (error as? LocalizedError)?.errorDescription ?? String(localized: "Could not process the message.")
            }
            working = false
        }
    }

    private func flash() {
        withAnimation { copied = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { withAnimation { copied = false } }
    }
}

private struct MyPGPKeyView: View {
    let armoredKey: String
    let title: String
    @Environment(\.dismiss) private var dismiss
    @State private var copied = false

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        Text("Give this public key to anyone who wants to send you PGP messages, or to add you as a recipient (so they can verify your signature).")
                            .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                        Text(armoredKey).font(.kMono()).foregroundStyle(KTheme.textPrimary)
                            .textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
                            .padding(12).background(FieldBackground())
                        HStack(spacing: 12) {
                            Button { Clipboard.copyPublicKey(armoredKey); flash() } label: {
                                Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                            }.buttonStyle(SecondaryButtonStyle(accent: true))
                            ShareLink(item: armoredKey) { Label("Share", systemImage: "square.and.arrow.up") }
                                .buttonStyle(PrimaryButtonStyle())
                        }
                    }
                    .padding(20)
                }
            }
            .navigationTitle(Text(verbatim: title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
    }

    private func flash() {
        withAnimation { copied = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { withAnimation { copied = false } }
    }
}

private struct PGPKeysView: View {
    @EnvironmentObject private var pgp: PGPService
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var email = ""
    @State private var algo: PGPAlgo = .curve25519
    @State private var confirmDelete: PGPIdentity?
    @State private var confirmRegenerate = false

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        createCard
                        ForEach(pgp.identities) { identityRow($0) }
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Your PGP keys")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
    }

    private var createCard: some View {
        let algoTitle = Text("Algorithm").foregroundStyle(KTheme.textPrimary)
        let algoPicker = Picker("Algorithm", selection: $algo) {
            ForEach(PGPAlgo.allCases) { Text(verbatim: $0.token).tag($0) }
        }
        .pickerStyle(.menu).labelsHidden().tint(KTheme.accent)
        .dynamicTypeSize(...DynamicTypeSize.accessibility3)
        return VStack(alignment: .leading, spacing: 12) {
            Text("CREATE A NEW KEY").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
            TextField("Name (e.g. Alice)", text: $name).padding(12).background(FieldBackground())
            TextField("Email (optional)", text: $email).textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(12).background(FieldBackground())
            ViewThatFits(in: .horizontal) {
                HStack {
                    algoTitle
                    Spacer(minLength: 8)
                    algoPicker
                }
                VStack(alignment: .leading, spacing: 4) {
                    algoTitle
                    algoPicker
                }
            }
            Button {
                pgp.generate(name: name.trimmingCharacters(in: .whitespaces), email: email.trimmingCharacters(in: .whitespaces), algo: algo)
                name = ""; email = ""
            } label: {
                Label(pgp.busy ? "Generating…" : "Generate", systemImage: "plus")
            }
            .buttonStyle(PrimaryButtonStyle())
            .disabled(pgp.busy)
        }
        .glassCard()
    }

    private func identityRow(_ ident: PGPIdentity) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: ident.id == pgp.currentID ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(ident.id == pgp.currentID ? KTheme.accent : KTheme.textSecondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(ident.name).font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                    if let known = PGPAlgo.matching(label: ident.algo) {
                        Text(verbatim: known.token).font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                    } else {
                        Text(verbatim: ident.algo).font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                    }
                }
                Spacer(minLength: 0)
                if ident.id != pgp.currentID {
                    Button("Use") { pgp.switchTo(ident.id) }.buttonStyle(SecondaryButtonStyle())
                }
            }
            Text(ident.fingerprint).font(.kMono()).foregroundStyle(KTheme.textSecondary)
                .lineLimit(2).minimumScaleFactor(0.7)
            HStack(spacing: 12) {
                if ident.id == pgp.currentID {
                    Button { confirmRegenerate = true } label: { Label("Regenerate", systemImage: "arrow.triangle.2.circlepath") }
                        .font(.kBody()).foregroundStyle(KTheme.accent).disabled(pgp.busy)
                        .confirmationDialog("Regenerate this key? The public key you shared before will stop working.",
                                            isPresented: $confirmRegenerate, titleVisibility: .visible) {
                            Button("Regenerate", role: .destructive) {
                                pgp.regenerateCurrent(algo: PGPAlgo.matching(label: ident.algo) ?? .curve25519)
                            }
                        }
                }
                Spacer(minLength: 0)
                Button { confirmDelete = ident } label: { Label("Delete", systemImage: "trash") }
                    .font(.kBody()).foregroundStyle(KTheme.danger).disabled(pgp.busy)
                    .confirmationDialog("Delete this key permanently?",
                                        isPresented: Binding(get: { confirmDelete?.id == ident.id },
                                                             set: { if !$0 { confirmDelete = nil } }),
                                        titleVisibility: .visible) {
                        Button("Delete", role: .destructive) { pgp.deleteIdentity(ident.id) }
                    }
            }
        }
        .glassCard()
    }
}

private struct PGPRecipientsView: View {
    @EnvironmentObject private var pgp: PGPService
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var keyText = ""
    @State private var errorText: String?
    @State private var confirmDelete: PGPRecipient?

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 16) {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("NAME").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                            TextField("e.g. Alice", text: $name).padding(12).background(FieldBackground())
                            Text("THEIR PUBLIC KEY").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
                            TextEditor(text: $keyText).font(.kMono()).frame(minHeight: 90)
                                .scrollContentBackground(.hidden).padding(8).background(FieldBackground())
                            HStack(spacing: 12) {
                                Button { if let s = UIPasteboard.general.string { keyText = s } } label: {
                                    Label("Paste", systemImage: "doc.on.clipboard")
                                }.buttonStyle(SecondaryButtonStyle(accent: true))
                                Button(action: add) { Label("Add", systemImage: "plus") }
                                    .buttonStyle(PrimaryButtonStyle())
                            }
                            if let errorText { Text(errorText).font(.kBody()).foregroundStyle(KTheme.danger) }
                        }
                        .glassCard()

                        ForEach(pgp.recipients) { r in
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(r.name).font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                                    Spacer()
                                    Button { confirmDelete = r } label: {
                                        Image(systemName: "trash").foregroundStyle(KTheme.danger)
                                    }
                                    .confirmationDialog("Remove this recipient? Their public key is deleted from this device.",
                                                        isPresented: Binding(get: { confirmDelete?.id == r.id },
                                                                             set: { if !$0 { confirmDelete = nil } }),
                                                        titleVisibility: .visible) {
                                        Button("Remove", role: .destructive) { pgp.removeRecipient(r) }
                                    }
                                }
                                if !r.fingerprint.isEmpty {
                                    Text(r.fingerprint).font(.kMono()).foregroundStyle(KTheme.textSecondary)
                                        .lineLimit(1).minimumScaleFactor(0.6)
                                }
                            }.glassCard()
                        }
                    }
                    .padding(20)
                }
            }
            .navigationTitle("Recipients")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
    }

    private func add() {
        errorText = nil
        do {
            try pgp.addRecipient(name: name.trimmingCharacters(in: .whitespaces), armoredKey: keyText)
            name = ""; keyText = ""
        } catch {
            errorText = (error as? LocalizedError)?.errorDescription ?? String(localized: "This is not a valid PGP public key.")
        }
    }
}
