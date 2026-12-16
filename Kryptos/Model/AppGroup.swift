import Foundation
import Security
import UIKit
import CipherCore

enum RemoteClipboard {
    private static let marker = "com.apple.is-remote-clipboard"
    static var isRemote: Bool { UIPasteboard.general.contains(pasteboardTypes: [marker]) }
}

final class ConfigCache<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: T?
    private var at: TimeInterval = 0
    private var lastReadSucceeded = true
    private let ttl: TimeInterval

    init(ttl: TimeInterval = 0.5) { self.ttl = ttl }

    func get(fresh make: () -> T?, fallback: () -> T) -> T {
        let now = ProcessInfo.processInfo.systemUptime
        lock.lock()
        if let stored, now - at < ttl {
            lock.unlock()
            return stored
        }
        let remembered = stored
        lock.unlock()
        let value = make()
        lock.lock()
        lastReadSucceeded = value != nil
        if let value {
            stored = value
            at = now
        }
        lock.unlock()
        return value ?? remembered ?? fallback()
    }

    /// False when the last read of the stored settings failed, so the returned values are
    /// defaults rather than what the user chose.
    var isReadable: Bool {
        lock.lock()
        defer { lock.unlock() }
        return lastReadSucceeded
    }

    func invalidate() {
        lock.lock()
        stored = nil
        at = 0
        lastReadSucceeded = true
        lock.unlock()
    }
}

private func storedConfig<T: Decodable>(_ key: String) -> T? where T: DefaultConstructible {
    switch SharedStore.readStrict(key) {
    case .found(let data): return try? JSONDecoder().decode(T.self, from: data)
    case .absent: return T()
    case .unavailable: return nil
    }
}

protocol DefaultConstructible { init() }

enum ConfigCaches {
    static func invalidateAll() {
        ChatStego.invalidateCache()
        PrivacyConfig.invalidateCache()
        InterfaceConfig.invalidateCache()
        KeyboardConfig.invalidateCache()
    }
}

enum AppGroup {
    static let fallbackIdentifier = "group.com.kryptos.app"

    private static let identifierLock = NSLock()
    private nonisolated(unsafe) static var resolvedIdentifier: String?

    static var identifier: String {
        identifierLock.lock()
        if let resolvedIdentifier {
            identifierLock.unlock()
            return resolvedIdentifier
        }
        identifierLock.unlock()
        let fresh = resolveIdentifier()
        identifierLock.lock()
        if resolvedIdentifier == nil { resolvedIdentifier = fresh }
        let value = resolvedIdentifier ?? fresh
        identifierLock.unlock()
        return value
    }

    static func revalidate() {
        identifierLock.lock()
        let current = resolvedIdentifier
        identifierLock.unlock()
        guard current == fallbackIdentifier else { return }
        KeychainProbe.forget()
        let fresh = resolveIdentifier()
        guard fresh != fallbackIdentifier else { return }
        identifierLock.lock()
        resolvedIdentifier = fresh
        identifierLock.unlock()
    }

    private static func resolveIdentifier() -> String {
        let fm = FileManager.default
        var seen = Set<String>()
        let candidates = allCandidateGroups().filter { seen.insert($0).inserted }
        let working = candidates.filter { fm.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil }
        return working.sorted().first ?? fallbackIdentifier
    }

    private static func allCandidateGroups() -> [String] {
        var groups = provisionedGroups()
        if let team = KeychainProbe.teamPrefix() {
            groups.append("group.\(team).com.kryptos.app")
        }
        groups.append(fallbackIdentifier)
        return groups
    }

    private static func provisionedGroups() -> [String] {
        guard let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
              let data = try? Data(contentsOf: url) else { return [] }
        guard let text = String(data: data, encoding: .isoLatin1),
              let s = text.range(of: "<plist"), let e = text.range(of: "</plist>"),
              let plistData = String(text[s.lowerBound ..< e.upperBound]).data(using: .isoLatin1),
              let obj = try? PropertyListSerialization.propertyList(from: plistData, options: [], format: nil),
              let dict = obj as? [String: Any],
              let ent = dict["Entitlements"] as? [String: Any],
              let groups = ent["com.apple.security.application-groups"] as? [String] else { return [] }
        return groups
    }

    static var container: URL {
        if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier) {
            return url
        }
        return (try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
            ?? FileManager.default.temporaryDirectory
    }

    static var isShared: Bool {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier) != nil
    }
}

enum ChatStego {
    private static let key = "stego"
    private struct Config: Codable, DefaultConstructible {
        var enabled = false
        var lang = "auto"
        var smart: Bool? = false
        var mode: String?
    }

    private static let cache = ConfigCache<Config>()

    static func invalidateCache() { cache.invalidate() }

    private static func config() -> Config {
        cache.get(fresh: { storedConfig(key) }, fallback: { Config() })
    }

    private static func mode(of c: Config) -> StegoMode {
        StegoMode.resolve(c.mode, legacySmart: c.smart ?? false)
    }

    static func save(enabled: Bool, language: String, mode: StegoMode) {
        let c = Config(enabled: enabled, lang: language, smart: mode == .smart, mode: mode.rawValue)
        if let d = try? JSONEncoder().encode(c) { SharedStore.write(key, d) }
        cache.invalidate()
    }

    static func resolvedCover() -> (language: StegoLanguage?, mode: StegoMode) {
        let c = config()
        guard c.enabled else { return (nil, .words) }
        let language: StegoLanguage
        switch c.lang {
        case "english": language = .english
        case "russian": language = .russian
        case "german": language = .german
        case "chinese": language = .chinese
        case "persian": language = .persian
        case "portuguese": language = .portuguese
        case "spanish": language = .spanish
        default: language = .forSystem()
        }
        return (language, mode(of: c))
    }

    static var isEnabled: Bool { config().enabled }
    static var languageRaw: String { config().lang }
    static var storedMode: StegoMode { mode(of: config()) }
}

enum PrivacyConfig {
    private static let key = "privacy"
    private struct Config: Codable, DefaultConstructible {
        var appLock = false
        var shield = true
        var clipboardLocalOnly = true
        var clipboardExpiry: Double = 60
        var clipboardAutoDecrypt: Bool? = true
        var lengthPadding: Bool? = false
        var codeOnly: Bool? = false
        var backupChats: Bool? = false
        var clipboardClearOnDecrypt: Bool? = false
    }

    private static let cache = ConfigCache<Config>()

    static func invalidateCache() { cache.invalidate() }

    private static func config() -> Config {
        cache.get(fresh: { storedConfig(key) }, fallback: { Config() })
    }

    static func save(appLock: Bool, shield: Bool, clipboardLocalOnly: Bool, clipboardExpiry: Double,
                     clipboardAutoDecrypt: Bool, lengthPadding: Bool, codeOnly: Bool, backupChats: Bool,
                     clipboardClearOnDecrypt: Bool) {
        if let d = try? JSONEncoder().encode(Config(appLock: appLock, shield: shield,
                                                    clipboardLocalOnly: clipboardLocalOnly, clipboardExpiry: clipboardExpiry,
                                                    clipboardAutoDecrypt: clipboardAutoDecrypt, lengthPadding: lengthPadding,
                                                    codeOnly: codeOnly, backupChats: backupChats,
                                                    clipboardClearOnDecrypt: clipboardClearOnDecrypt)) {
            SharedStore.write(key, d)
        }
        cache.invalidate()
    }

    static func clipboardOptions() -> (localOnly: Bool, expiry: Double) {
        let c = config()
        return (c.clipboardLocalOnly, c.clipboardExpiry)
    }

    static func coverState() -> (shield: Bool, appLock: Bool) {
        let state = lockState()
        return (config().shield, state.appLock || !state.readable)
    }

    /// The app lock has to stay on when the stored settings cannot be read: the defaults say
    /// "no lock", and a storage failure must not open the app.
    static func lockState() -> (appLock: Bool, readable: Bool) {
        let c = config()
        return (c.appLock, cache.isReadable)
    }

    static var isReadable: Bool {
        _ = config()
        return cache.isReadable
    }

    static var appLock: Bool { config().appLock }
    static var shield: Bool { config().shield }
    static var clipboardLocalOnly: Bool { config().clipboardLocalOnly }
    static var clipboardExpiry: Double { config().clipboardExpiry }
    static var clipboardAutoDecrypt: Bool { config().clipboardAutoDecrypt ?? true }
    static var lengthPadding: Bool { config().lengthPadding ?? false }
    static var appLockCodeOnly: Bool { config().codeOnly ?? false }
    static var backupChats: Bool { config().backupChats ?? false }
    static var clipboardClearOnDecrypt: Bool { config().clipboardClearOnDecrypt ?? false }
}

enum Monotonic {
    static var seconds: TimeInterval {
        TimeInterval(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)) / 1_000_000_000
    }
}

enum LockSession {
    private static let storeKey = "lock.session"
    private static let stampLength = MemoryLayout<UInt64>.size
    static let ttl: TimeInterval = 5 * 60

    static func open() {
        guard PrivacyConfig.appLock else { return }
        var stamp = Data(capacity: 2 * stampLength)
        for moment in [Date().timeIntervalSince1970, Monotonic.seconds] {
            withUnsafeBytes(of: UInt64(max(0, moment)).bigEndian) { stamp.append(contentsOf: $0) }
        }
        SharedStore.write(storeKey, stamp)
    }

    static func close() {
        SharedStore.delete(storeKey)
    }

    static var isOpen: Bool { remaining() != nil }

    /// How long the current unlock window still lasts, or nil when there is none. The window has to
    /// hold on the wall clock and on the monotonic clock, so turning the system time back does not
    /// reopen it.
    static func remaining() -> TimeInterval? {
        guard let data = SharedStore.read(storeKey), data.count == 2 * stampLength else { return nil }
        let wall = Date().timeIntervalSince1970 - moment(data.prefix(stampLength))
        let steady = Monotonic.seconds - moment(data.suffix(stampLength))
        guard wall >= 0, steady >= 0 else { return nil }
        let left = ttl - max(wall, steady)
        return left >= 0 ? left : nil
    }

    private static func moment(_ bytes: Data) -> TimeInterval {
        TimeInterval(bytes.reduce(UInt64(0)) { $0 << 8 | UInt64($1) })
    }
}

enum InterfaceConfig {
    static let supportedLanguages = ["de", "en", "es", "pt", "ru", "fa", "zh-Hans"]

    private static let key = "interface"
    private struct Config: Codable, DefaultConstructible {
        var theme = "auto"
        var language = "auto"
        var hiddenTabs: [String] = []
    }

    private static let cache = ConfigCache<Config>()

    static func invalidateCache() { cache.invalidate() }

    private static func config() -> Config {
        cache.get(fresh: { storedConfig(key) }, fallback: { Config() })
    }

    private static func save(_ c: Config) {
        if let d = try? JSONEncoder().encode(c) { SharedStore.write(key, d) }
        cache.invalidate()
    }

    static var theme: String { config().theme }
    static var language: String { config().language }
    static var hiddenTabs: [String] { config().hiddenTabs }

    static func setTheme(_ v: String) { var c = config(); c.theme = v; save(c) }
    static func setLanguage(_ v: String) { var c = config(); c.language = v; save(c) }
    static func setHiddenTabs(_ v: [String]) { var c = config(); c.hiddenTabs = v; save(c) }
}

enum KeyboardConfig {
    enum Vibration: String, CaseIterable, Sendable {
        case light, medium, strong

        var style: UIImpactFeedbackGenerator.FeedbackStyle {
            switch self {
            case .light: return .soft
            case .medium: return .light
            case .strong: return .medium
            }
        }

        var intensity: CGFloat {
            switch self {
            case .light: return 0.85
            case .medium, .strong: return 1
            }
        }

        static func resolve(_ raw: String?) -> Vibration {
            guard let raw, let value = Vibration(rawValue: raw) else { return .light }
            return value
        }
    }

    enum FieldSize: String, CaseIterable, Sendable {
        case small, medium, large

        var height: CGFloat {
            switch self {
            case .small: return 50
            case .medium: return 86
            case .large: return 122
            }
        }

        static func resolve(_ raw: String?) -> FieldSize {
            guard let raw, let size = FieldSize(rawValue: raw) else { return .small }
            return size
        }
    }

    enum KeySize: String, CaseIterable, Sendable {
        case small, medium, large

        var labelScale: CGFloat {
            switch self {
            case .small: return 0.85
            case .medium: return 1
            case .large: return 1.15
            }
        }

        static func resolve(_ raw: String?) -> KeySize {
            guard let raw, let size = KeySize(rawValue: raw) else { return .medium }
            return size
        }
    }

    enum KeyDimensions: String, CaseIterable, Sendable {
        case small, medium, large

        var keyHeight: CGFloat {
            switch self {
            case .small: return 37
            case .medium: return 42
            case .large: return 47
            }
        }

        var rowGap: CGFloat {
            switch self {
            case .small: return 11
            case .medium: return 12
            case .large: return 10
            }
        }

        var keyGap: CGFloat {
            switch self {
            case .small: return 8
            case .medium: return 6
            case .large: return 4
            }
        }

        static func resolve(_ raw: String?) -> KeyDimensions {
            guard let raw, let size = KeyDimensions(rawValue: raw) else { return .medium }
            return size
        }
    }

    private static let key = "kbconfig"
    private struct Config: Codable, DefaultConstructible {
        var haptics = true
        var vibration: String? = nil
        var compose = false
        var sounds = true
        var autoDecrypt: Bool? = true
        var suggestions: Bool? = true
        var emoji: Bool? = true
        var autocorrect: Bool? = true
        var composeToggle: Bool? = true
        var langs: [String]? = nil
        var fieldSize: String? = nil
        var keySize: String? = nil
        var keyPreview: Bool? = nil
        var autoCaps: Bool? = nil
        var keyDimensions: String? = nil
        var files: Bool? = nil
    }

    private static let cache = ConfigCache<Config>()

    static func invalidateCache() { cache.invalidate() }

    private static func config() -> Config {
        cache.get(fresh: { storedConfig(key) }, fallback: { Config() })
    }

    static func save(haptics: Bool, vibration: Vibration, compose: Bool, sounds: Bool, autoDecrypt: Bool,
                     suggestions: Bool, emoji: Bool, autocorrect: Bool, composeToggle: Bool,
                     languages: [String]?, fieldSize: FieldSize, keySize: KeySize, keyPreview: Bool,
                     autoCaps: Bool, keyDimensions: KeyDimensions, files: Bool) {
        if let d = try? JSONEncoder().encode(Config(haptics: haptics, vibration: vibration.rawValue,
                                                    compose: compose, sounds: sounds,
                                                    autoDecrypt: autoDecrypt, suggestions: suggestions,
                                                    emoji: emoji, autocorrect: autocorrect,
                                                    composeToggle: composeToggle,
                                                    langs: languages.map(cleaned),
                                                    fieldSize: fieldSize.rawValue,
                                                    keySize: keySize.rawValue,
                                                    keyPreview: keyPreview,
                                                    autoCaps: autoCaps,
                                                    keyDimensions: keyDimensions.rawValue,
                                                    files: files)) {
            SharedStore.write(key, d)
        }
        cache.invalidate()
    }

    static func setCompose(_ value: Bool) {
        var c = config()
        c.compose = value
        if let d = try? JSONEncoder().encode(c) { SharedStore.write(key, d) }
        cache.invalidate()
    }

    struct Snapshot: Sendable {
        var haptics: Bool
        var vibration: Vibration
        var compose: Bool
        var composeToggle: Bool
        var sounds: Bool
        var autoDecrypt: Bool
        var suggestions: Bool
        var autocorrect: Bool
        var emoji: Bool
        var languages: [String]
        var fieldSize: FieldSize
        var keySize: KeySize
        var keyPreview: Bool
        var autoCaps: Bool
        var keyDimensions: KeyDimensions
        var files: Bool
    }

    static func snapshot() -> Snapshot {
        let c = config()
        let langs = c.langs.map(cleaned) ?? []
        return Snapshot(haptics: c.haptics,
                        vibration: Vibration.resolve(c.vibration),
                        compose: c.compose,
                        composeToggle: c.composeToggle ?? true,
                        sounds: c.sounds,
                        autoDecrypt: c.autoDecrypt ?? true,
                        suggestions: c.suggestions ?? true,
                        autocorrect: c.autocorrect ?? true,
                        emoji: c.emoji ?? true,
                        languages: langs.isEmpty ? defaultLanguages : langs,
                        fieldSize: FieldSize.resolve(c.fieldSize),
                        keySize: KeySize.resolve(c.keySize),
                        keyPreview: c.keyPreview ?? true,
                        autoCaps: c.autoCaps ?? true,
                        keyDimensions: KeyDimensions.resolve(c.keyDimensions),
                        files: c.files ?? false)
    }

    static var haptics: Bool { config().haptics }
    static var vibration: Vibration { Vibration.resolve(config().vibration) }
    static var compose: Bool { config().compose }
    static var sounds: Bool { config().sounds }
    static var autoDecrypt: Bool { config().autoDecrypt ?? true }
    static var suggestions: Bool { config().suggestions ?? true }
    static var emoji: Bool { config().emoji ?? true }
    static var autocorrect: Bool { config().autocorrect ?? true }
    static var composeToggle: Bool { config().composeToggle ?? true }
    static var fieldSize: FieldSize { FieldSize.resolve(config().fieldSize) }
    static var keySize: KeySize { KeySize.resolve(config().keySize) }
    static var keyDimensions: KeyDimensions { KeyDimensions.resolve(config().keyDimensions) }
    static var keyPreview: Bool { config().keyPreview ?? true }
    static var autoCaps: Bool { config().autoCaps ?? true }
    static var files: Bool { config().files ?? false }
    static var languages: [String] { storedLanguages ?? defaultLanguages }

    static var storedLanguages: [String]? {
        guard let raw = config().langs else { return nil }
        let langs = cleaned(raw)
        return langs.isEmpty ? nil : langs
    }

    private static let nonLatinLanguages: Set<String> = ["ru", "zh", "fa"]

    static var defaultLanguages: [String] {
        let sys = systemLanguage
        guard nonLatinLanguages.contains(sys) else { return [sys] }
        return ["en", sys]
    }

    static var systemLanguage: String {
        let code = Bundle.main.preferredLocalizations.first ?? "en"
        if code.hasPrefix("ru") { return "ru" }
        if code.hasPrefix("de") { return "de" }
        if code.hasPrefix("zh") { return "zh" }
        if code.hasPrefix("fa") { return "fa" }
        if code.hasPrefix("pt") { return "pt" }
        if code.hasPrefix("es") { return "es" }
        return "en"
    }

    static let supported = ["de", "en", "es", "pt", "ru", "fa", "zh"]

    private static func cleaned(_ raw: [String]) -> [String] { supported.filter(raw.contains) }
}
