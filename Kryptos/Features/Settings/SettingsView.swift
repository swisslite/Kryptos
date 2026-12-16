import SwiftUI
import UniformTypeIdentifiers
import CipherCore

struct SettingsView: View {
    @State private var confirmReset = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink { InterfaceView() } label: {
                        SettingsLabel("Interface", icon: "paintbrush.fill", color: KTheme.accent)
                    }
                    NavigationLink { PrivacySettingsView() } label: {
                        SettingsLabel("Privacy", icon: "hand.raised.fill", color: KTheme.accent)
                    }
                    NavigationLink { StegoSettingsView() } label: {
                        SettingsLabel("Steganography", icon: "text.word.spacing", color: KTheme.accent)
                    }
                    NavigationLink { KeyboardSettingsView() } label: {
                        SettingsLabel("Keyboard", icon: "keyboard.fill", color: KTheme.accent)
                    }
                }

                Section {
                    NavigationLink { KeyBackupView() } label: {
                        SettingsLabel("Key backup", icon: "arrow.up.arrow.down", color: KTheme.accent)
                    }
                }

                Section {
                    NavigationLink { DonateView() } label: {
                        SettingsLabel("Support the project", icon: "heart.fill", color: Color(.systemPink))
                    }
                }

                Section {
                    NavigationLink { HowToView() } label: {
                        SettingsLabel("How to use", icon: "book.fill", color: Color(.systemGray))
                    }
                    NavigationLink { FAQView() } label: {
                        SettingsLabel("Questions and answers", icon: "questionmark.circle.fill", color: Color(.systemGray))
                    }
                    NavigationLink { AboutView() } label: {
                        SettingsLabel("About", icon: "info.circle.fill", color: Color(.systemGray))
                    }
                    NavigationLink { DeveloperView() } label: {
                        SettingsLabel("Developer", icon: "person.crop.circle.fill", color: Color(.systemGray))
                    }
                }

                Section {
                    Button(role: .destructive) { confirmReset = true } label: {
                        SettingsLabel("Erase everything", icon: "trash.fill", color: .red, textColor: .red)
                    }
                    .confirmationDialog("Erase ALL data? Your profiles and private keys, contacts' keys, every conversation, PGP keys and all settings will be destroyed and the app will close. This cannot be undone.",
                                        isPresented: $confirmReset, titleVisibility: .visible) {
                        Button("Erase everything", role: .destructive) { AppReset.eraseEverythingAndQuit() }
                    }
                }
            }
            .navigationTitle("Settings")
        }
    }
}

struct SettingsLabel: View {
    let title: LocalizedStringKey
    let icon: String
    let color: Color
    var textColor: Color?

    init(_ title: LocalizedStringKey, icon: String, color: Color, textColor: Color? = nil) {
        self.title = title; self.icon = icon; self.color = color; self.textColor = textColor
    }

    var body: some View {
        Label {
            Text(title).foregroundStyle(textColor ?? .primary)
        } icon: {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 29, height: 29)
                .background(RoundedRectangle(cornerRadius: 6.5, style: .continuous).fill(color))
        }
    }
}

private struct PrivacySettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @State private var panicSet = false
    @State private var appCodeSet = false
    @State private var codesLoaded = false
    private let lockAvailable = LockGate.canAuthenticate

    var body: some View {
        List {
            Section {
                Toggle("App lock", isOn: Binding(
                    get: { settings.appLock },
                    set: { setLock(enabled: $0) }
                ))
                .disabled(!lockReady)
                if settings.appLock {
                    Menu {
                        Button { setLock(codeOnly: false) } label: {
                            if settings.appLockCodeOnly {
                                Text("Face ID or passcode")
                            } else {
                                Label("Face ID or passcode", systemImage: "checkmark")
                            }
                        }
                        .disabled(!lockAvailable)
                        Button { setLock(codeOnly: true) } label: {
                            if settings.appLockCodeOnly {
                                Label("App code", systemImage: "checkmark")
                            } else {
                                Text("App code")
                            }
                        }
                        .disabled(!appCodeSet)
                    } label: {
                        HStack {
                            Text("Unlock with").foregroundStyle(Color.primary)
                            Spacer()
                            Text(settings.appLockCodeOnly ? "App code" : "Face ID or passcode")
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                            Image(systemName: "chevron.up.chevron.down")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                Toggle("Hide content when switching apps", isOn: $settings.privacyShield)
            } header: {
                Text("Security")
            } footer: {
                if !lockReady {
                    Text("To use the lock, set a passcode on your device or create an app passcode.")
                } else if settings.appLock, !lockAvailable {
                    Text("Face ID and the device passcode are unavailable: this device has no passcode set.")
                } else if settings.appLock, !appCodeSet {
                    Text("To unlock with a code only, create an app passcode below.")
                }
            }

            Section {
                NavigationLink {
                    LockCodeView(code: LockCodes.app, other: LockCodes.panic, isSet: $appCodeSet,
                                 title: "App passcode",
                                 newLabel: "New passcode", repeatLabel: "Repeat passcode",
                                 saveLabel: "Save passcode", setFooter: "The password must be different from the panic password.",
                                 removeLabel: "Remove app passcode",
                                 removeConfirm: "Remove the app passcode? Unlocking goes back to Face ID or your device passcode; without them the app lock turns off.",
                                 savedMessage: "App passcode saved.", removedMessage: "App passcode removed.",
                                 appCodeSet: $appCodeSet,
                                 setHeader: "Set a passcode", changeHeader: "Change the passcode")
                } label: {
                    HStack {
                        Text("App passcode")
                        Spacer()
                        Text(appCodeSet ? "Set" : "Not set").foregroundStyle(.secondary)
                    }
                }
                NavigationLink {
                    LockCodeView(code: LockCodes.panic, other: LockCodes.app, isSet: $panicSet,
                                 title: "Panic password",
                                 newLabel: "New password", repeatLabel: "Repeat password",
                                 saveLabel: "Save password", setFooter: "The password must be different from the app password.",
                                 removeLabel: "Remove panic password",
                                 removeConfirm: "Remove the panic password? Typing it will no longer erase anything.",
                                 savedMessage: "Panic password saved.", removedMessage: "Panic password removed.",
                                 appCodeSet: $appCodeSet,
                                 setHeader: "Set a password", changeHeader: "Change the password")
                } label: {
                    HStack {
                        Text("Panic password")
                        Spacer()
                        Text(panicSet ? "Set" : "Not set").foregroundStyle(.secondary)
                    }
                }
            } header: {
                Text("Lock screen codes")
            }

            Section {
                Toggle("Auto-decrypt copied messages", isOn: $settings.clipboardAutoDecrypt)
                Toggle("Clear clipboard after decrypting", isOn: $settings.clipboardClearOnDecrypt)
                Toggle("This device only", isOn: $settings.clipboardLocalOnly)
                Picker("Auto-clear clipboard", selection: $settings.clipboardExpiry) {
                    Text("Off").tag(0.0)
                    Text("30 s").tag(30.0)
                    Text("1 min").tag(60.0)
                    Text("5 min").tag(300.0)
                }
            } header: {
                Text("Clipboard")
            } footer: {
                Text("With “This device only” on, copied text is not sent to your other Apple devices, except the public key.")
            }

            Section {
                Toggle("Mask message length", isOn: $settings.lengthPadding)
            } header: {
                Text("Metadata")
            } footer: {
                Text("Pads “Chats” and “Password” to a fixed length. Makes analysis of the ciphertext harder for outside observers.")
            }
        }
        .navigationTitle("Privacy")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            let state = await LockCodes.stateOffMain()
            guard state.readable else { return }
            panicSet = state.panic == .set
            appCodeSet = state.app == .set
            codesLoaded = true
            syncLockMethod()
        }
        .onChange(of: appCodeSet) { _, _ in syncLockMethod() }
    }

    private var lockReady: Bool { lockAvailable || appCodeSet }

    private func apply(_ state: LockGate.LockState) {
        settings.applyLock(
            LockGate.resolveLockState(state, canSystem: lockAvailable, appCodeSet: appCodeSet)
        )
    }

    private func setLock(enabled: Bool) {
        apply(LockGate.LockState(enabled: enabled, codeOnly: settings.appLockCodeOnly))
    }

    private func setLock(codeOnly: Bool) {
        apply(LockGate.LockState(enabled: settings.appLock, codeOnly: codeOnly))
    }

    private func syncLockMethod() {
        guard codesLoaded else { return }
        apply(LockGate.LockState(enabled: settings.appLock, codeOnly: settings.appLockCodeOnly))
    }
}

private struct LockCodeView: View {
    let code: LockCode
    let other: LockCode
    @Binding var isSet: Bool
    let title: LocalizedStringKey
    let newLabel: LocalizedStringKey
    let repeatLabel: LocalizedStringKey
    let saveLabel: LocalizedStringKey
    let setFooter: LocalizedStringKey
    let removeLabel: LocalizedStringKey
    let removeConfirm: LocalizedStringKey
    let savedMessage: LocalizedStringKey
    let removedMessage: LocalizedStringKey
    @Binding var appCodeSet: Bool
    let setHeader: LocalizedStringKey
    let changeHeader: LocalizedStringKey

    @EnvironmentObject private var settings: AppSettings
    @State private var entry = ""
    @State private var confirm = ""
    @State private var message: LocalizedStringKey?
    @State private var saveError: LocalizedStringKey?
    @State private var busy = false
    @State private var confirmRemove = false
    private let lockAvailable = LockGate.canAuthenticate

    var body: some View {
        List {
            Section {
                HStack {
                    Text(title)
                    Spacer()
                    Text(isSet ? "Set" : "Not set").foregroundStyle(.secondary)
                }
            }

            Section {
                Toggle("App lock", isOn: Binding(
                    get: { settings.appLock },
                    set: { setLock($0) }
                ))
                .disabled(!lockReady)
            } footer: {
                if !lockReady {
                    Text("To use the lock, set a passcode on your device or create an app passcode.")
                }
            }

            Section {
                codeField(newLabel, text: Binding(
                    get: { entry },
                    set: { entry = $0; saveError = nil; message = nil }
                ), error: entryError)
                codeField(repeatLabel, text: Binding(
                    get: { confirm },
                    set: { confirm = $0; saveError = nil; message = nil }
                ), error: confirmError)
                Button(busy ? "Working…" : saveLabel) { save() }
                    .disabled(busy || !ready)
                if let message {
                    Text(message)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text(isSet ? changeHeader : setHeader)
            } footer: {
                Text(setFooter)
            }

            if isSet {
                Section {
                    Button(removeLabel, role: .destructive) { confirmRemove = true }
                        .disabled(busy)
                        .confirmationDialog(removeConfirm, isPresented: $confirmRemove, titleVisibility: .visible) {
                            Button(removeLabel, role: .destructive) { remove() }
                        }
                }
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
    }

    private var lockReady: Bool { lockAvailable || appCodeSet }

    private var entryError: LocalizedStringKey? {
        if !entry.isEmpty && entry.count < LockCode.minLength { return "At least 4 characters" }
        return saveError
    }

    private var confirmError: LocalizedStringKey? {
        !confirm.isEmpty && !entry.hasPrefix(confirm) ? "The passwords do not match." : nil
    }

    private var ready: Bool { entry.count >= LockCode.minLength && entry == confirm }

    private func codeField(_ label: LocalizedStringKey, text: Binding<String>, error: LocalizedStringKey?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            SecureField(label, text: text)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            if let error {
                Text(error)
                    .font(.footnote)
                    .foregroundStyle(KTheme.danger)
                    .transition(.opacity)
            }
        }
        .listRowBackground(error.map { _ in
            ZStack {
                Color(uiColor: .secondarySystemGroupedBackground)
                KTheme.danger.opacity(0.1)
            }
        })
        .animation(.easeInOut(duration: 0.18), value: error == nil)
    }

    private func setLock(_ enabled: Bool) {
        settings.applyLock(
            LockGate.resolveLockState(
                LockGate.LockState(enabled: enabled, codeOnly: settings.appLockCodeOnly),
                canSystem: lockAvailable, appCodeSet: appCodeSet
            )
        )
    }

    private func save() {
        guard ready else { return }
        message = nil
        saveError = nil
        let typed = entry
        busy = true
        Task { @MainActor in
            let result = await LockCodes.storeOffMain(typed, into: code, other: other)
            busy = false
            switch result {
            case .ok:
                entry = ""
                confirm = ""
                isSet = true
                message = savedMessage
            case .tooShort:
                saveError = "At least 4 characters"
            case .duplicate:
                entry = ""
                confirm = ""
                saveError = "This is already used as the other code. Choose a different one."
            case .failed:
                entry = ""
                confirm = ""
                saveError = "Could not save the code."
            }
        }
    }

    private func remove() {
        code.clear()
        isSet = false
        entry = ""
        confirm = ""
        saveError = nil
        message = removedMessage
    }
}

private struct StegoSettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @State private var sample = ""

    private var sampleKey: String {
        "\(settings.effectiveLanguage.rawValue)-\(settings.chatStegoMode.rawValue)"
    }

    var body: some View {
        List {
            Section {
                Toggle("Steganography for Chats", isOn: $settings.chatStegoEnabled)
                if settings.chatStegoEnabled {
                    Picker("Cover language", selection: $settings.chatStegoLanguage) {
                        ForEach(AppSettings.LanguageChoice.allCases) { $0.title.tag($0) }
                    }
                    Picker("Mode", selection: $settings.chatStegoMode) {
                        ForEach(StegoMode.allCases) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.menu)
                }
            } footer: {
                Text("Signal messages are wrapped in ordinary text. Increases the message length.")
            }

            if settings.chatStegoEnabled {
                Section {
                    Text(sample)
                        .font(.system(.footnote, design: .monospaced))
                        .foregroundStyle(.primary)
                } header: {
                    Text("Example output")
                } footer: {
                    Text(exampleFooter)
                }
            }
        }
        .navigationTitle("Steganography")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: sampleKey) {
            let language = settings.effectiveLanguage
            let mode = settings.chatStegoMode
            sample = await Task.detached(priority: .userInitiated) {
                Self.sampleStego(language: language, mode: mode)
            }.value
        }
    }

    private var exampleFooter: LocalizedStringKey {
        switch settings.chatStegoMode {
        case .words:
            return "An ordinary set of words. The text gets longer."
        case .smart:
            return "More meaningful text. The text gets noticeably longer."
        case .letters:
            return settings.effectiveLanguage == .chinese
                ? "A single unbroken run with no punctuation."
                : "An ordinary set of letters. The shortest mode by text length."
        }
    }

    nonisolated private static func sampleStego(language: StegoLanguage, mode: StegoMode) -> String {
        let sample = Data([0x03, 0x02, 0x41, 0x9c, 0x2a, 0xf7, 0x10, 0x88, 0x3d, 0x6b, 0xe0, 0x54])
        switch mode {
        case .words: return TextStego.encode(sample, language: language) ?? ""
        case .smart: return SmartTextStego.encode(sample, language: language) ?? ""
        case .letters: return LetterStego.encode(sample, language: language) ?? ""
        }
    }
}

private struct KeyboardSettingsView: View {
    @EnvironmentObject private var settings: AppSettings
    @State private var confirmForget = false

    var body: some View {
        List {
            Section {
                Toggle("Auto-decrypt clipboard in keyboard", isOn: $settings.keyboardAutoDecrypt)
            } footer: {
                Text("When you copy an encrypted message, it is automatically decrypted from the clipboard and shown on the keyboard.")
            }

            Section {
                NavigationLink {
                    KeyboardLanguagesView()
                } label: {
                    HStack {
                        Text("Languages")
                        Spacer()
                        Text(languagesSummary)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }

            Section {
                Toggle("Files button", isOn: $settings.keyboardFiles)
            }

            Section {
                Picker("Key size", selection: $settings.keyboardKeyDimensions) {
                    ForEach(KeyboardConfig.KeyDimensions.allCases, id: \.self) { size in
                        Text(size.title).tag(size)
                    }
                }
                .pickerStyle(.menu)
                Picker("Key text size", selection: $settings.keyboardKeySize) {
                    ForEach(KeyboardConfig.KeySize.allCases, id: \.self) { size in
                        Text(size.title).tag(size)
                    }
                }
                .pickerStyle(.menu)
                Toggle("Enlarge key on press", isOn: $settings.keyboardKeyPreview)
            } header: {
                Text("keys.section")
            } footer: {
                Text("If on, the letter gets larger when pressed. If you turn it off, the key lights up.")
            }

            Section {
                Toggle("Word suggestions", isOn: $settings.keyboardSuggestions)
                Toggle("Auto-correction", isOn: $settings.keyboardAutocorrect)
                Toggle("Auto-capitalization", isOn: $settings.keyboardAutoCaps)
                Toggle("Emoji key", isOn: $settings.keyboardEmoji)
                Button("Forget learned words", role: .destructive) { confirmForget = true }
                    .confirmationDialog("Forget the words the keyboard has learned from your typing? The built-in dictionaries stay.",
                                        isPresented: $confirmForget, titleVisibility: .visible) {
                        Button("Forget learned words", role: .destructive) { TypingMemory.forgetAll() }
                    }
            } header: {
                Text("Typing")
            }

            Section {
                Toggle("Key vibration", isOn: $settings.keyboardHaptics)
                if settings.keyboardHaptics {
                    Picker("Vibration strength", selection: $settings.keyboardVibration) {
                        ForEach(KeyboardConfig.Vibration.allCases, id: \.self) { level in
                            Text(level.title).tag(level)
                        }
                    }
                    .pickerStyle(.menu)
                }
                Toggle("Key sounds", isOn: $settings.keyboardSounds)
            } header: {
                Text("Feedback")
            }

            Section {
                Toggle("Input field in the keyboard", isOn: $settings.keyboardCompose)
                Toggle("Field button on the keyboard", isOn: $settings.keyboardComposeToggle)
                Picker("Input field size", selection: $settings.keyboardFieldSize) {
                    ForEach(KeyboardConfig.FieldSize.allCases, id: \.self) { size in
                        Text(size.title).tag(size)
                    }
                }
                .pickerStyle(.menu)
            } header: {
                Text("Message field")
            } footer: {
                Text("The input field is there to prevent the original text from leaking to the messenger's server. For example, Telegram can save the text you write as a draft on its server.")
            }
        }
        .navigationTitle("Keyboard")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var languagesSummary: String {
        keyboardLanguageCatalog
            .filter { settings.keyboardLanguages.contains($0.code) }
            .map { $0.title }
            .joined(separator: ", ")
    }
}

private let keyboardLanguageCatalog: [(code: String, title: String)] = [
    ("de", "Deutsch"),
    ("en", "English"),
    ("es", "Español"),
    ("pt", "Português (Brasil)"),
    ("ru", "Русский"),
    ("fa", "فارسی"),
    ("zh", "中文")
]

private struct KeyboardLanguagesView: View {
    @EnvironmentObject private var settings: AppSettings

    var body: some View {
        List {
            Section {
                ForEach(keyboardLanguageCatalog, id: \.code) { lang in
                    Toggle(lang.title, isOn: binding(for: lang.code))
                        .disabled(settings.keyboardLanguages == [lang.code])
                }
            } footer: {
                Text("The language key switches layouts. At least one language always stays on.")
            }
        }
        .navigationTitle("Languages")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func binding(for code: String) -> Binding<Bool> {
        Binding(
            get: { settings.keyboardLanguages.contains(code) },
            set: { on in
                var langs = settings.keyboardLanguages
                if on { langs.append(code) } else { langs.removeAll { $0 == code } }
                settings.keyboardLanguages = langs
            }
        )
    }
}

private struct KeyBackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    var text: String

    init(text: String) { self.text = text }

    init(configuration: ReadConfiguration) throws {
        text = String(decoding: configuration.file.regularFileContents ?? Data(), as: UTF8.self)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

private struct KeyBackupView: View {
    static let maxArchiveBytes = KeyArchive.maxFileBytes

    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var pgp: PGPService
    @EnvironmentObject private var lock: LockGate
    @EnvironmentObject private var settings: AppSettings

    @State private var exportPassword = ""
    @State private var exportConfirm = ""
    @State private var document: KeyBackupDocument?
    @State private var showExporter = false
    @State private var showImporter = false
    @State private var pending: KeyArchive?
    @State private var importPassword = ""
    @State private var importText: String?
    @State private var confirmImport = false
    @State private var busy = false
    @State private var exportMessage: String?
    @State private var exportFailed = false
    @State private var importMessage: String?
    @State private var importFailed = false

    var body: some View {
        List {
            Section {
                Toggle("Back up chats", isOn: $settings.backupChats)
            }

            Section {
                Text("The file contains your keys and is encrypted. The encryption password is set here. Kryptos keeps no copy.")
            }

            Section {
                SecureField("Backup password", text: $exportPassword)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                SecureField("Repeat password", text: $exportConfirm)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                Button(busy ? "Working…" : "Create backup file") { export() }
                    .disabled(busy || exportPassword.isEmpty || exportConfirm.isEmpty)
                if let exportMessage {
                    Text(exportMessage)
                        .font(.footnote)
                        .foregroundStyle(exportFailed ? KTheme.danger : .secondary)
                }
            } header: {
                Text("Export")
            } footer: {
                Text("At least 8 characters. Keep the file and the password apart.")
            }

            Section {
                Button("Choose a backup file") { showImporter = true }
                    .disabled(busy)
                if let pending {
                    Text(summary(for: pending)).font(.footnote).foregroundStyle(.secondary)
                }
                if importText != nil {
                    SecureField("Backup password", text: $importPassword)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    Button(busy ? "Working…" : "Restore keys") { unlockArchive() }
                        .disabled(busy || importPassword.isEmpty)
                        .confirmationDialog("Replace the keys on this device with the ones from the backup? The keys currently here will be gone.",
                                            isPresented: $confirmImport, titleVisibility: .visible) {
                            Button("Restore keys", role: .destructive) { applyArchive() }
                        }
                }
                if let importMessage {
                    Text(importMessage)
                        .font(.footnote)
                        .foregroundStyle(importFailed ? KTheme.danger : .secondary)
                }
            } header: {
                Text("Import")
            } footer: {
                Text("Restoring replaces the keys currently on this device.")
            }

        }
        .navigationTitle("Key backup")
        .navigationBarTitleDisplayMode(.inline)
        .fileExporter(isPresented: $showExporter, document: document,
                      contentType: .plainText, defaultFilename: "kryptos-keys") { result in
            document = nil
            switch result {
            case .success:
                exportPassword = ""
                exportConfirm = ""
                exportFailed = false
                exportMessage = String(localized: "Backup file created.")
            case .failure(let error):
                if (error as NSError).code != NSUserCancelledError {
                    failExport(String(localized: "Could not create the backup file."))
                }
            }
        }
        .fileImporter(isPresented: $showImporter, allowedContentTypes: [.plainText, .text, .data]) { result in
            loadFile(result)
        }
        .onChange(of: lock.isLocked) { _, locked in
            guard locked else { return }
            showExporter = false
            showImporter = false
            confirmImport = false
            document = nil
            pending = nil
            importText = nil
            exportPassword = ""
            exportConfirm = ""
            importPassword = ""
        }
    }

    private func summary(for archive: KeyArchive) -> String {
        String(localized: "\(archive.profiles.count) profiles, \(archive.contactCount) contacts, \(archive.pgpIdentities.count) PGP keys")
    }

    private func export() {
        exportMessage = nil
        guard exportPassword == exportConfirm else {
            failExport(String(localized: "The passwords do not match."))
            return
        }
        let secret = exportPassword
        let withChats = settings.backupChats
        busy = true
        Task { @MainActor in
            await Task.yield()
            guard let profiles = signal.archivedProfiles(includeChats: withChats),
                  let pgpKeys = pgp.archivedIdentities() else {
                busy = false
                failExport(String(localized: "Could not create the backup file."))
                return
            }
            let archive = KeyArchive.make(profiles: profiles,
                                          pgpIdentities: pgpKeys,
                                          pgpRecipients: pgp.archivedRecipients())
            let outcome = await Task.detached(priority: .userInitiated) { () -> Result<String, Error> in
                do { return .success(try archive.sealed(password: secret)) } catch { return .failure(error) }
            }.value
            busy = false
            switch outcome {
            case .success(let text):
                document = KeyBackupDocument(text: text)
                showExporter = true
            case .failure(let error):
                failExport((error as? LocalizedError)?.errorDescription ?? String(localized: "Could not create the backup file."))
            }
        }
    }

    private func loadFile(_ result: Result<URL, Error>) {
        importMessage = nil
        pending = nil
        importPassword = ""
        guard case .success(let url) = result else { return }
        let secured = url.startAccessingSecurityScopedResource()
        defer { if secured { url.stopAccessingSecurityScopedResource() } }
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        guard size > 0, size <= KeyBackupView.maxArchiveBytes,
              let data = try? Data(contentsOf: url), data.count <= KeyBackupView.maxArchiveBytes,
              let text = String(data: data, encoding: .utf8) else {
            failImport(String(localized: "Could not read the file."))
            return
        }
        importText = text
    }

    private func unlockArchive() {
        importMessage = nil
        guard let text = importText else { return }
        let secret = importPassword
        busy = true
        Task { @MainActor in
            let outcome = await Task.detached(priority: .userInitiated) { () -> Result<KeyArchive, Error> in
                do { return .success(try KeyArchive.opened(text, password: secret)) } catch { return .failure(error) }
            }.value
            busy = false
            switch outcome {
            case .success(let archive):
                pending = archive
                confirmImport = true
            case .failure(let error):
                pending = nil
                failImport((error as? LocalizedError)?.errorDescription ?? String(localized: "Could not read this backup — wrong password, or the file is not a Kryptos key backup."))
            }
        }
    }

    private func applyArchive() {
        guard let archive = pending else { return }
        busy = true
        Task { @MainActor in
            await Task.yield()
            let signalOK = archive.profiles.isEmpty || signal.restoreProfiles(archive.profiles)
            let pgpOK = pgp.restore(identities: archive.pgpIdentities, recipients: archive.pgpRecipients)
            pending = nil
            importText = nil
            importPassword = ""
            busy = false
            if signalOK, pgpOK {
                importFailed = false
                importMessage = String(localized: "Keys restored.")
            } else {
                failImport(String(localized: "Could not restore the keys from this backup."))
            }
        }
    }

    private func failExport(_ text: String) {
        exportFailed = true
        exportMessage = text
    }

    private func failImport(_ text: String) {
        importFailed = true
        importMessage = text
    }
}

private struct AboutView: View {
    private var version: String {
        let v = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0"
        let b = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1"
        return "\(v) (\(b))"
    }

    var body: some View {
        List {
            Section {
                header.listRowBackground(Color.clear)
            }

            Section {
                Text("This is a tool for confidential communication that works on top of any messenger. You write a message, Kryptos encrypts the message on your device, and you send the encrypted message through any communication channel, for example WhatsApp, Telegram, SMS, WeChat and so on. Only you and your contact can read the original message. The messenger only sees encrypted gibberish.")
            } footer: {
                Text("Does not use the network. No servers or other network features. All app data is stored locally on the device.")
            }

            Section {
                infoRow("checkmark.shield.fill", "Signal Protocol",
                        "Uses the Signal library. A new key for every message (Triple Ratchet) and protection against future attacks using quantum computers (PQXDH and SPQR).")
                infoRow("envelope.fill", "OpenPGP",
                        "Classic encryption in the PGP format, compatible with other PGP tools.")
                infoRow("key.fill", "about.passwordMode",
                        "Classic symmetric encryption using Argon2id and AES-256-GCM. A shared passphrase.")
                infoRow("photo.fill", "Steganography",
                        "Hides the already-encrypted message inside an ordinary photo or a run of everyday words.")
            } header: {
                Text("Under the hood")
            }

            Section {
                Link(destination: URL(string: "https://github.com/swisslite/Kryptos")!) {
                    LinkRow(icon: "BrandGitHub", title: "GitHub", value: "swisslite/Kryptos", asset: true)
                }
            } header: {
                Text("Source code")
            }

            Section {
                Link(destination: URL(string: "https://datakeeper.pages.dev/kryptos")!) {
                    LinkRow(icon: "globe", title: "Kryptos", value: "datakeeper.pages.dev/kryptos")
                }
            } header: {
                Text("Website")
            }
        }
        .navigationTitle("About")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var header: some View {
        VStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(KTheme.accentGradient)
                    .frame(width: 78, height: 78)
                    .shadow(color: KTheme.accent.opacity(0.35), radius: 12, y: 5)
                Image(systemName: "lock.fill")
                    .font(.system(size: 36, weight: .semibold)).foregroundStyle(.white)
            }
            VStack(spacing: 3) {
                Text("Kryptos").font(.title2.weight(.bold))
                Text("Encrypt anywhere. Talk over any channel.")
                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                Text("Version \(version)")
                    .font(.footnote).foregroundStyle(.tertiary).padding(.top, 2)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 10)
    }

    private func infoRow(_ icon: String, _ title: LocalizedStringKey, _ subtitle: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 15, weight: .semibold)).foregroundStyle(KTheme.accent)
                .frame(width: 28)
                .padding(.top, 2)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body.weight(.medium))
                Text(subtitle).font(.footnote).foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 4)
    }

}

private struct LinkRow: View {
    let icon: String
    let title: LocalizedStringKey
    let value: String
    var asset = false

    var body: some View {
        HStack(spacing: 12) {
            symbol
                .foregroundStyle(KTheme.accent)
                .frame(width: 28)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.caption).foregroundStyle(.secondary)
                Text(value).font(.body).foregroundStyle(.primary)
            }
            Spacer(minLength: 0)
            Image(systemName: "arrow.up.forward").font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
        }
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private var symbol: some View {
        if asset {
            Image(icon).renderingMode(.template).resizable().scaledToFit().frame(width: 21, height: 21)
        } else {
            Image(systemName: icon).font(.system(size: 17, weight: .semibold))
        }
    }
}

private struct DeveloperView: View {
    var body: some View {
        List {
            Section {
                Link(destination: URL(string: "https://datakeeper.pages.dev")!) {
                    LinkRow(icon: "globe", title: "Website", value: "datakeeper.pages.dev")
                }
                Link(destination: URL(string: "mailto:datakeepers@proton.me")!) {
                    LinkRow(icon: "envelope.fill", title: "Email", value: "datakeepers@proton.me")
                }
                Link(destination: URL(string: "https://t.me/datakeeper")!) {
                    LinkRow(icon: "BrandTelegram", title: "Telegram", value: "@datakeeper", asset: true)
                }
                Link(destination: URL(string: "https://t.me/KryptosApp")!) {
                    LinkRow(icon: "megaphone.fill", title: "Telegram channel", value: "@KryptosApp")
                }
                Link(destination: URL(string: "https://github.com/swisslite")!) {
                    LinkRow(icon: "BrandGitHub", title: "GitHub profile", value: "@swisslite", asset: true)
                }
            } footer: {
                Text("Questions, ideas or a bug? I'd be glad to hear from you.")
            }

            Section {
                NavigationLink { DonateView() } label: {
                    SettingsLabel("Support the project", icon: "heart.fill", color: Color(.systemPink))
                }
            }
        }
        .navigationTitle("Developer")
        .navigationBarTitleDisplayMode(.inline)
    }
}
