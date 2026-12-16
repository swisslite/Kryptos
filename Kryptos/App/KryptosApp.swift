import SwiftUI
import CipherCore

@main
struct KryptosApp: App {
    @StateObject private var signal = SignalService()
    @StateObject private var settings = AppSettings()
    @StateObject private var pgp = PGPService()
    @StateObject private var lock = LockGate()
    @StateObject private var files = FileCenter()
    @Environment(\.scenePhase) private var scenePhase
    @State private var incoming: RevealedIncoming?

    init() {
        AppLanguage.captureLaunch(InterfaceConfig.language)
        FileCopies.removeAll(.picked)
        FileCopies.removeAll(.plain)
        FileCopies.removeOldShared()
    }

    var body: some Scene {
        WindowGroup {
            ZStack {
                if lock.isLocked {
                    LockScreen(gate: lock, onCode: handleCode)
                } else {
                    if signal.hasBooted {
                        RootView()
                            .environmentObject(signal)
                            .environmentObject(settings)
                            .environmentObject(pgp)
                            .environmentObject(lock)
                            .environmentObject(files)
                    } else {
                        BootScreen()
                    }
                    if lock.isShielded { PrivacyShield() }
                }
            }
            .task {
                files.attach(signal: signal, settings: settings, lock: lock)
                signal.start()
                pgp.start()
                files.setReady(canShowFiles)
                if scenePhase == .active { ForegroundMarker.open() }
                Task.detached(priority: .background) { SharedStore.excludeStoredFilesFromBackup() }
                Task.detached(priority: .background) { SharedStore.purgeObsolete() }
                Task.detached(priority: .background) {
                    SharedStore.hardenStoredItems()
                    Keychain.hardenAccessibility()
                }
                if scenePhase == .active, !lock.isLocked { scanClipboard() }
            }
            .preferredColorScheme(settings.colorScheme)
            .tint(KTheme.accent)
            .softScrollEdges()
            .onOpenURL { files.open($0) }
            .sheet(item: $incoming) { IncomingRevealView(reveal: $0).softScrollEdges() }
        }
        .onChange(of: scenePhase) { _, phase in
            lock.scenePhaseChanged(phase)
            ScreenCover.set(lock.isShielded)
            if phase == .active {
                AppGroup.revalidate()
                SharedStore.revalidateBackend()
                settings.refresh()
                ForegroundMarker.open()
                if signal.hasBooted { signal.reloadCurrentFromDisk() }
                if !lock.isLocked { scanClipboard() }
            } else {
                ForegroundMarker.close()
                if signal.hasBooted { signal.purgeExpiredMessages() }
                let cover = PrivacyConfig.coverState()
                if cover.shield || cover.appLock { incoming = nil }
            }
            files.setReady(canShowFiles)
        }
        .onChange(of: lock.isShielded) { _, shielded in
            ScreenCover.set(shielded)
        }
        .onChange(of: lock.isLocked) { _, locked in
            if locked {
                incoming = nil
                ScreenCover.dismissSharePresentations()
                files.locked()
            } else if scenePhase == .active {
                scanClipboard()
            }
            files.setReady(canShowFiles)
        }
    }

    private var canShowFiles: Bool { signal.hasBooted && !lock.isLocked && scenePhase == .active }

    @MainActor
    private func scanClipboard() {
        guard signal.hasBooted else { return }
        Task { @MainActor in
            if let found = await AutoDecrypt.scan(signal: signal), !lock.isLocked {
                incoming = found
            }
        }
    }

    @MainActor
    private func handleCode(_ code: String) async -> LockScreen.Outcome {
        switch await LockCodes.classifyOffMain(code) {
        case .rejected:
            return .rejected
        case .unavailable:
            return .unavailable
        case .unlocked:
            lock.forceUnlock()
            return .accepted
        case .wiped:
            incoming = nil
            files.wiped()
            PanicWipe.run(signal: signal, pgp: pgp, settings: settings)
            lock.forceUnlock()
            return .accepted
        }
    }
}

private struct BootScreen: View {
    var body: some View {
        ZStack {
            ScreenBackground()
            ProgressView().tint(KTheme.accent)
        }
    }
}
