import SwiftUI
import CipherCore

struct RevealedIncoming: Identifiable {
    let id = UUID()
    let title: String
    let text: String
}

@MainActor
enum AutoDecrypt {
    private static var lastChangeCount = Int.min

    static func scan(signal: SignalService) async -> RevealedIncoming? {
        guard PrivacyConfig.clipboardAutoDecrypt else { return nil }
        let pb = UIPasteboard.general
        guard pb.changeCount != lastChangeCount, pb.hasStrings else { return nil }
        lastChangeCount = pb.changeCount
        guard !RemoteClipboard.isRemote else { return nil }
        guard let s = pb.string, !s.isEmpty, !Clipboard.wroteExactly(s) else { return nil }
        let marker = OwnCipherMarker.storedKey()
        let verdict = await Task.detached(priority: .userInitiated) {
            ClipProbe.inspect(s, ownMarker: marker)
        }.value
        guard verdict.worthDecrypting else { return nil }
        signal.reloadCurrentFromDisk()
        guard let opened = try? signal.open(s, probe: verdict.probe) else { return nil }
        if case .text(_, _, _, true, _) = opened { return nil }
        if PrivacyConfig.clipboardClearOnDecrypt { Clipboard.clearIfUnchanged(since: lastChangeCount) }
        guard case .text(_, let title, let text, _, _) = opened else { return nil }
        return RevealedIncoming(title: title, text: text)
    }
}

struct IncomingRevealView: View {
    let reveal: RevealedIncoming
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack {
            ScreenBackground()
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 10) {
                    Image(systemName: "lock.open.fill")
                        .font(.system(size: 17, weight: .semibold)).foregroundStyle(KTheme.accent)
                    Text("Message decrypted").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                    Spacer(minLength: 0)
                    Button { dismiss() } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 24)).foregroundStyle(KTheme.textSecondary)
                    }
                }

                HStack(spacing: 7) {
                    Image(systemName: "person.crop.circle.fill").font(.system(size: 14))
                    Text(reveal.title).font(.kLabel().weight(.bold))
                }
                .foregroundStyle(KTheme.accent)
                .padding(.horizontal, 11).padding(.vertical, 6)
                .background(Capsule().fill(KTheme.accent.opacity(0.13)))

                ScrollView {
                    SelectableLinkedText(text: reveal.text, color: KTheme.textPrimaryUI,
                                         linkColor: KTheme.linkUI)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(14)
                .background(FieldBackground())

                Text("Saved to the chat history.")
                    .font(.kLabel()).foregroundStyle(KTheme.textSecondary)
            }
            .padding(20)
            .frame(maxHeight: .infinity, alignment: .top)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}
