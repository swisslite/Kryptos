import SwiftUI

struct ShortSafetyCode: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.layoutDirection) private var layoutDirection
    let fingerprint: String
    var verified = false
    @State private var code: String?

    var body: some View {
        let digits = code.map(SafetyCode.short) ?? signal.cachedSafetyCode(for: fingerprint).map(SafetyCode.short) ?? " "
        Group {
            if verified {
                marked(digits).accessibilityLabel(Text("Verified") + Text(verbatim: " " + digits))
            } else {
                Text(digits)
            }
        }
        .task(id: "\(signal.myFingerprint):\(fingerprint)") {
            code = await signal.safetyCode(for: fingerprint)
        }
    }

    private func marked(_ digits: String) -> Text {
        let shield = Text(Image(systemName: "checkmark.shield"))
        return layoutDirection == .rightToLeft
            ? Text(verbatim: digits + " ") + shield
            : shield + Text(verbatim: " " + digits)
    }
}

struct CompareKeysView: View {
    @EnvironmentObject private var signal: SignalService
    @Environment(\.dismiss) private var dismiss
    let contact: Contact
    @State private var code: String?

    private var rows: [String] {
        SafetyCode.rows(code ?? signal.cachedSafetyCode(for: contact.fingerprint) ?? "")
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    Text(contact.displayName)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    VStack(spacing: 6) {
                        ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                            Text(row)
                                .font(.system(.title2, design: .monospaced, weight: .medium))
                                .lineLimit(1)
                                .minimumScaleFactor(0.5)
                                .padding(.top, index == 2 ? 10 : 0)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    Group {
                        if signal.verified.contains(contact.fingerprint) {
                            Button { signal.setVerified(false, for: contact) } label: {
                                Text("Reset verification").frame(maxWidth: .infinity)
                            }
                            .modifier(SheetActionStyle(prominent: false))
                        } else {
                            Button { signal.setVerified(true, for: contact) } label: {
                                Text("Verify").frame(maxWidth: .infinity)
                            }
                            .modifier(SheetActionStyle(prominent: true))
                        }
                    }
                    .lineLimit(1)
                    .minimumScaleFactor(0.4)
                    .controlSize(.large)
                    .disabled(rows.isEmpty)
                }
                .padding(20)
            }
            .navigationTitle("Compare keys")
            .navigationBarTitleDisplayMode(.inline)
            .modifier(SheetCloseButton(close: dismiss))
        }
        .presentationDetents([.medium, .large])
        .task(id: "\(signal.myFingerprint):\(contact.fingerprint)") {
            code = await signal.safetyCode(for: contact.fingerprint)
        }
    }
}

private struct SheetActionStyle: ViewModifier {
    let prominent: Bool

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            if prominent {
                content.buttonStyle(.glassProminent)
            } else {
                content.buttonStyle(.glass)
            }
        } else if prominent {
            content.buttonStyle(.borderedProminent)
        } else {
            content.buttonStyle(.bordered)
        }
    }
}

private struct SheetCloseButton: ViewModifier {
    let close: DismissAction

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button(role: .close) { close() } }
            }
        } else {
            content.toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { close() } }
            }
        }
    }
}
