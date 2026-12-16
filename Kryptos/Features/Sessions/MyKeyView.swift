import SwiftUI

struct MyKeyView: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.dismiss) private var dismiss
    @State private var copied = false
    @State private var share: SignalService.KeyShare?

    private var key: String { share?.text ?? "" }

    var body: some View {
        NavigationStack {
            ZStack {
                ScreenBackground()
                ScrollView {
                    VStack(spacing: 18) {
                        profileChip
                        QRPanel(payload: share?.payload, hint: "Let your contact scan it to add you.",
                                unavailable: "QR unavailable — use Copy key or Share below.")
                        infoCard
                        actionButtons
                    }
                    .padding(20)
                }
            }
            .navigationTitle("My key")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
        .task { if share == nil { share = signal.myKeyShare() } }
    }

    private var profileChip: some View {
        HStack(spacing: 8) {
            Image(systemName: "person.crop.circle.fill").foregroundStyle(KTheme.accent)
            Text("Key for profile").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
            Text(signal.currentProfile?.name ?? "").font(.kLabel().weight(.bold)).foregroundStyle(KTheme.textPrimary)
                .lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .background(Capsule().fill(KTheme.accent.opacity(0.12)))
    }

    private var infoCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("SAFETY NUMBER").font(.kLabel()).foregroundStyle(KTheme.textSecondary)
            Text(SafetyCode.rows(signal.mySafetyNumber).joined(separator: "\n")).font(.system(.headline, design: .monospaced))
                .foregroundStyle(KTheme.accent).textSelection(.enabled)
            Text("Copy the key and send it to your contact. This is a PUBLIC key; you can share it with other people.")
                .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard()
    }

    private var actionButtons: some View {
        HStack(spacing: 12) {
            Button { Clipboard.copyPublicKey(key); flash() } label: {
                Label(copied ? "Copied" : "Copy key", systemImage: copied ? "checkmark" : "doc.on.doc")
            }.buttonStyle(SecondaryButtonStyle(accent: true))
            ShareLink(item: key) { Label("Share", systemImage: "square.and.arrow.up") }
                .buttonStyle(PrimaryButtonStyle())
        }
    }

    private func flash() {
        withAnimation { copied = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { withAnimation { copied = false } }
    }
}
