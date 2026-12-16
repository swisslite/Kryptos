import SwiftUI

struct FileInboxView: View {
    @EnvironmentObject private var center: FileCenter
    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var lock: LockGate
    @ObservedObject private var jobs = FileJobs.shared
    @State private var chosen: SignalService.OpenedFile?

    var body: some View {
        ZStack {
            ScreenBackground()
            switch center.stage {
            case .working, nil: working
            case .received(let files, let error): received(files, error)
            case .choose(_, let error): choose(error)
            }
            if lock.isShielded { PrivacyShield() }
        }
        .softScrollEdges()
    }

    private var working: some View {
        VStack {
            if let job = jobs.active.last {
                FileJobCard(job: job)
            } else {
                ProgressView().tint(KTheme.accent)
            }
        }
        .padding(24)
    }

    @ViewBuilder
    private func received(_ files: [SignalService.OpenedFile], _ error: String?) -> some View {
        let single = files.count == 1 && error == nil ? files.first : nil
        if let shown = single ?? chosen {
            FileViewer(opened: shown) {
                if single == nil { chosen = nil } else { center.close() }
            }
            .id(shown.id)
        } else {
            page {
                if let error { FileErrorBanner(text: error) }
                ForEach(files) { file in
                    Button { chosen = file } label: { FileRow(file: file.file) }.buttonStyle(.plain)
                }
            }
        }
    }

    private struct Target: Identifiable {
        let id: String
        let name: String
        let group: Bool
    }

    private func choose(_ error: String?) -> some View {
        let targets = ordered
        return page("Contact") {
            if let error { FileErrorBanner(text: error) }
            if targets.isEmpty {
                Text("Add a contact in the Kryptos app first")
                    .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            ForEach(targets) { target in
                Button { center.seal(for: target.id) } label: {
                    HStack(spacing: 14) {
                        if target.group {
                            GroupAvatar()
                        } else {
                            Text(String(target.name.prefix(1)).uppercased())
                                .font(.kHeadline()).foregroundStyle(KTheme.accent)
                                .dynamicTypeSize(...DynamicTypeSize.large)
                                .frame(width: 44, height: 44)
                                .background(Circle().fill(KTheme.accent.opacity(0.18)))
                        }
                        Text(verbatim: target.name)
                            .font(.kHeadline()).foregroundStyle(KTheme.textPrimary).lineLimit(1)
                        Spacer(minLength: 0)
                    }
                    .glassCard()
                }
                .buttonStyle(.plain)
            }
        }
    }

    private var ordered: [Target] {
        let all = signal.groups.filter { signal.canWrite($0.chat) }.map { Target(id: $0.chat, name: $0.name, group: true) }
            + signal.contacts.map { Target(id: $0.fingerprint, name: $0.displayName, group: false) }
        return all.filter { signal.pinned.contains($0.id) } + all.filter { !signal.pinned.contains($0.id) }
    }

    private func page(_ title: LocalizedStringKey? = nil, @ViewBuilder content: () -> some View) -> some View {
        ScrollView {
            VStack(spacing: 14) {
                HStack {
                    if let title { Text(title).font(.title2.bold()).foregroundStyle(KTheme.textPrimary) }
                    Spacer(minLength: 0)
                    FileCircleButton(symbol: "xmark", label: "Cancel", size: 44, tint: KTheme.textPrimary) { center.close() }
                }
                content()
            }
            .padding(.horizontal, 20).padding(.vertical, 12)
        }
    }
}

struct FileErrorBanner: View {
    let text: String

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(KTheme.danger)
            Text(verbatim: text).font(.kBody()).foregroundStyle(KTheme.textPrimary)
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous).fill(KTheme.danger.opacity(0.12)))
    }
}
