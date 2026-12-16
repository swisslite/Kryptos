import SwiftUI
import Combine

@MainActor
final class FilePresence: ObservableObject {
    @Published private(set) var present: Bool
    private var changes: AnyCancellable?

    init(_ profileID: UUID, _ file: FileRef) {
        present = FileVault.has(profileID, file.id)
        changes = NotificationCenter.default.publisher(for: FileVault.changed)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.refresh(profileID, file.id) }
    }

    private func refresh(_ profileID: UUID, _ id: String) {
        let stored = FileVault.has(profileID, id)
        if stored != present { present = stored }
    }
}

struct FileSizeText: View {
    let file: FileRef

    var body: some View {
        Text(file.size, format: .byteCount(style: .file))
            .font(.caption)
            .lineLimit(1)
    }
}

struct FileBadge: View {
    let file: FileRef
    let tint: Color

    var body: some View {
        Image(systemName: FileKind(file).symbol)
            .font(.system(size: 18, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: 42, height: 42)
            .background(Circle().fill(tint.opacity(0.16)))
            .accessibilityHidden(true)
    }
}

struct FileLabels: View {
    let file: FileRef
    let primary: Color
    let secondary: Color
    var fills = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: file.name)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(primary)
                .lineLimit(2)
                .truncationMode(.middle)
                .multilineTextAlignment(.leading)
            FileSizeText(file: file).foregroundStyle(secondary)
        }
        .frame(maxWidth: fills ? .infinity : nil, alignment: .leading)
    }
}

struct FileRow: View {
    let file: FileRef

    var body: some View {
        HStack(spacing: 12) {
            FileBadge(file: file, tint: KTheme.accent)
            FileLabels(file: file, primary: KTheme.textPrimary, secondary: KTheme.textSecondary, fills: true)
        }
        .glassCard()
    }
}

struct FileJobCard: View {
    @ObservedObject var job: FileJob

    var body: some View {
        HStack(spacing: 4) {
            VStack(alignment: .leading, spacing: 8) {
                Text(verbatim: job.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(KTheme.textPrimary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                if let progress = job.progress {
                    ProgressView(value: progress)
                } else {
                    ProgressView().progressViewStyle(.linear)
                }
            }
            Button { job.cancel() } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(KTheme.textSecondary)
                    .frame(width: 40, height: 40)
            }
            .accessibilityLabel(Text("Cancel"))
        }
        .tint(KTheme.accent)
        .padding(.leading, 16).padding(.trailing, 6).padding(.vertical, 10)
        .frame(maxWidth: 480)
        .glassSurface(RoundedRectangle(cornerRadius: KTheme.corner, style: .continuous))
    }
}

struct FileBubble: View {
    let profileID: UUID
    let file: FileRef
    let mine: Bool
    let fill: AnyShapeStyle
    let onOpen: () -> Void
    let onDelete: () -> Void

    @StateObject private var presence: FilePresence
    @State private var thumb: UIImage?

    private var present: Bool { presence.present }

    init(profileID: UUID, file: FileRef, mine: Bool, fill: AnyShapeStyle,
         onOpen: @escaping () -> Void, onDelete: @escaping () -> Void) {
        self.profileID = profileID
        self.file = file
        self.mine = mine
        self.fill = fill
        self.onOpen = onOpen
        self.onDelete = onDelete
        _presence = StateObject(wrappedValue: FilePresence(profileID, file))
        _thumb = State(initialValue: FilePreviews.cached(file))
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        Button(action: onOpen) {
            content
                .background(shape.fill(fill))
                .clipShape(shape)
                .overlay { if !mine { shape.strokeBorder(KTheme.hairline, lineWidth: 1) } }
                .shadow(color: .black.opacity(mine ? 0 : 0.06), radius: 3, y: 1)
                .opacity(present ? 1 : 0.6)
                .contentShape(shape)
        }
        .buttonStyle(.plain)
        .contentShape(.contextMenuPreview, shape)
        .contextMenu {
            Button(role: .destructive, action: onDelete) { Label("Delete message", systemImage: "trash") }
        }
        .accessibilityLabel(Text(verbatim: file.name))
        .task(id: present) {
            if !present {
                thumb = nil
            } else if thumb == nil {
                thumb = await FilePreviews.thumb(profileID, file)
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        if let thumb {
            Color.clear
                .frame(width: 240, height: 240 / min(1.8, max(0.6, thumb.size.width / thumb.size.height)))
                .overlay { Image(uiImage: thumb).resizable().scaledToFill() }
                .clipped()
                .overlay {
                    if FileKind(file) == .video {
                        Image(systemName: "play.fill")
                            .font(.system(size: 22))
                            .foregroundStyle(.white)
                            .frame(width: 52, height: 52)
                            .background(Circle().fill(.black.opacity(0.5)))
                    }
                }
        } else {
            let tint = mine ? Color.white : KTheme.accent
            HStack(spacing: 10) {
                FileBadge(file: file, tint: tint)
                FileLabels(file: file, primary: mine ? .white : KTheme.textPrimary,
                           secondary: mine ? .white.opacity(0.75) : KTheme.textSecondary)
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
            .frame(maxWidth: 300, alignment: .leading)
            .fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct FileCircleButton: View {
    let symbol: String
    let label: LocalizedStringKey
    var size: CGFloat = 52
    var tint = KTheme.accent
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.38, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: size, height: size)
        }
        .glassSurface(Circle(), interactive: true)
        .accessibilityLabel(Text(label))
    }
}

struct FileAttachButton: View {
    let action: (Bool) -> Void

    var body: some View {
        Menu {
            Button { action(true) } label: { Label("Gallery", systemImage: "photo") }
            Button { action(false) } label: { Label("Files", systemImage: "doc") }
        } label: {
            Image(systemName: "paperclip")
                .font(.system(size: 19, weight: .semibold))
                .foregroundStyle(KTheme.accent)
                .frame(width: 46, height: 48)
                .contentShape(Rectangle())
        }
        .menuOrder(.fixed)
        .accessibilityLabel(Text("Files"))
    }
}
