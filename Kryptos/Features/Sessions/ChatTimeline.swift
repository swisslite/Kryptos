import SwiftUI

struct ChatTimeline<Header: View, Row: View>: View {
    private let messages: [ChatMessage]
    private let delete: (ChatMessage) -> Bool
    private let onTap: () -> Void
    private let header: () -> Header
    private let row: (ChatMessage, @escaping (ChatMessage) -> Void) -> Row

    @State private var atBottom = true
    @State private var window = ChatWindow()
    @State private var pendingScroll: ScrollTarget?
    @State private var edges = Edges.unknown
    @State private var holdRequest = 0

    private static var bottomAnchor: String { "chat.bottom" }

    init(messages: [ChatMessage], delete: @escaping (ChatMessage) -> Bool, onTap: @escaping () -> Void,
         @ViewBuilder header: @escaping () -> Header,
         @ViewBuilder row: @escaping (ChatMessage, @escaping (ChatMessage) -> Void) -> Row) {
        self.messages = messages
        self.delete = delete
        self.onTap = onTap
        self.header = header
        self.row = row
    }

    private static var listBottomPadding: CGFloat {
        if #available(iOS 26.0, *) { return 0 }
        return 16
    }

    private func scrollToBottom(_ proxy: ScrollViewProxy) {
        withAnimation { proxy.scrollTo(Self.bottomAnchor, anchor: .bottom) }
    }

    private func showNewest(_ proxy: ScrollViewProxy) {
        if window.end == nil {
            scrollToBottom(proxy)
            return
        }
        pendingScroll = .newest
        window = ChatWindow()
    }

    private func applyPendingScroll(_ proxy: ScrollViewProxy) {
        guard let target = pendingScroll else { return }
        pendingScroll = nil
        switch target {
        case .message(let id, let anchor): proxy.scrollTo(id, anchor: anchor)
        case .newest: proxy.scrollTo(Self.bottomAnchor, anchor: .bottom)
        }
    }

    private func track(_ new: Edges) {
        edges = new
        if #unavailable(iOS 26.0) { atBottom = new.atEnd }
    }

    private func loadMore() {
        guard pendingScroll == nil else { return }
        let list = messages
        var next = window
        if #available(iOS 18.0, *) {
            let changedAbove: Bool
            if edges.nearTop, next.older(in: list) != nil {
                changedAbove = true
            } else if edges.nearBottom, next.newer(in: list) {
                changedAbove = false
            } else {
                changedAbove = next.trim(in: list, keepingTop: edges.upperHalf)
            }
            guard next != window else { return }
            if changedAbove { holdRequest += 1 }
        } else {
            guard edges.atTop, let first = next.older(in: list) else { return }
            pendingScroll = .message(first, .top)
        }
        window = next
    }

    private func remove(_ message: ChatMessage) {
        if delete(message) { window.size = max(1, window.size - 1) }
    }

    private func scrollDownButton(hidden: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: "chevron.down")
                .font(.system(size: 15, weight: .semibold)).foregroundStyle(KTheme.accent)
                .frame(width: 40, height: 40)
        }
        .glassSurface(Circle(), interactive: true)
        .padding(.trailing, 14)
        .padding(.bottom, 10)
        .opacity(hidden ? 0 : 1)
        .scaleEffect(hidden ? 0.8 : 1)
        .allowsHitTesting(!hidden)
        .animation(.easeOut(duration: 0.16), value: hidden)
        .accessibilityLabel("Scroll to the latest message")
    }

    var body: some View {
        let list = messages
        let shown = window.range(in: list)
        let newest = shown.upperBound == list.count
        return ScrollViewReader { proxy in
            ScrollView {
                VStack(spacing: 8) {
                    if shown.lowerBound == 0 { header() }
                    ForEach(list[shown]) { row($0, remove).id($0.id) }
                    Color.clear.frame(height: 1).id(Self.bottomAnchor)
                }
                .padding([.horizontal, .top], 16)
                .padding(.bottom, Self.listBottomPadding)
                .onGeometryChange(for: Edges.self) { [bottomPadding = Self.listBottomPadding] geometry in
                    Edges(geometry, bottomPadding: bottomPadding)
                } action: { new in
                    track(new)
                }
                .modifier(OffsetSettle(action: loadMore))
            }
            .modifier(ScrollRest(action: loadMore))
            .modifier(HoldAbove(request: holdRequest))
            .modifier(BottomFollowing(atBottom: $atBottom, follows: newest) {
                proxy.scrollTo(Self.bottomAnchor, anchor: .bottom)
            })
            .onChange(of: list.last?.id) { _, _ in
                showNewest(proxy)
            }
            .onChange(of: window) { _, _ in
                applyPendingScroll(proxy)
            }
            .overlay(alignment: .bottomTrailing) {
                scrollDownButton(hidden: atBottom && newest) { showNewest(proxy) }
            }
            .simultaneousGesture(TapGesture().onEnded { onTap() })
        }
    }
}

private enum ScrollTarget: Equatable {
    case message(UUID, UnitPoint)
    case newest
}

private struct Edges: Equatable {
    static let loadDistance: CGFloat = 800
    static let unknown = Edges(atTop: false, nearTop: false, nearBottom: false, atEnd: true, upperHalf: false)

    let atTop: Bool
    let nearTop: Bool
    let nearBottom: Bool
    let atEnd: Bool
    let upperHalf: Bool

    init(atTop: Bool, nearTop: Bool, nearBottom: Bool, atEnd: Bool, upperHalf: Bool) {
        self.atTop = atTop
        self.nearTop = nearTop
        self.nearBottom = nearBottom
        self.atEnd = atEnd
        self.upperHalf = upperHalf
    }

    init(_ geometry: GeometryProxy, bottomPadding: CGFloat) {
        let height = geometry.size.height
        guard let visible = geometry.bounds(of: .scrollView) else {
            self = .unknown
            return
        }
        atTop = visible.minY <= 0
        nearTop = visible.minY < Self.loadDistance
        nearBottom = visible.maxY > height - Self.loadDistance
        atEnd = visible.maxY >= height - bottomPadding - 1
        upperHalf = visible.midY < height / 2
    }
}

private struct ChatWindow: Equatable {
    static let page = 100
    static let limit = 300

    var end: UUID?
    var size = page

    func range(in list: [ChatMessage]) -> Range<Int> {
        let upper = end.flatMap { id in list.lastIndex { $0.id == id } }.map { $0 + 1 } ?? list.count
        return max(0, upper - size) ..< upper
    }

    mutating func older(in list: [ChatMessage]) -> UUID? {
        let shown = range(in: list)
        guard shown.lowerBound > 0 else { return nil }
        size = shown.count + Self.page
        return list[shown.lowerBound].id
    }

    mutating func newer(in list: [ChatMessage]) -> Bool {
        let shown = range(in: list)
        guard shown.upperBound < list.count else { return false }
        let upper = min(list.count, shown.upperBound + Self.page)
        end = upper == list.count ? nil : list[upper - 1].id
        size = shown.count + upper - shown.upperBound
        return true
    }

    mutating func trim(in list: [ChatMessage], keepingTop: Bool) -> Bool {
        let shown = range(in: list)
        guard shown.count > Self.limit else { return false }
        size = Self.limit
        guard keepingTop else { return true }
        let upper = shown.lowerBound + Self.limit
        end = upper == list.count ? nil : list[upper - 1].id
        return false
    }
}

private struct ScrollRest: ViewModifier {
    let action: () -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollPhaseChange { old, new in
                if new == .idle, old == .interacting || old == .decelerating { action() }
            }
        } else {
            content
        }
    }
}

private struct HoldAbove: ViewModifier {
    let request: Int

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.modifier(ContentShiftCompensation(request: request))
        } else {
            content
        }
    }
}

@available(iOS 18.0, *)
private struct ContentShiftCompensation: ViewModifier {
    let request: Int
    @State private var position = ScrollPosition(idType: UUID.self)
    @State private var handled = 0

    func body(content: Content) -> some View {
        content
            .scrollPosition($position)
            .onScrollGeometryChange(for: ContentMetrics.self, of: ContentMetrics.init) { old, new in
                guard request != handled, new.height != old.height else { return }
                handled = request
                position.scrollTo(y: new.offset + new.height - old.height)
            }
    }
}

@available(iOS 18.0, *)
private struct ContentMetrics: Equatable {
    let height: CGFloat
    let offset: CGFloat

    init(_ geometry: ScrollGeometry) {
        height = geometry.contentSize.height
        offset = geometry.contentOffset.y
    }
}

private struct OffsetSettle: ViewModifier {
    let action: @MainActor () -> Void
    @State private var timer = SettleTimer()

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content
        } else {
            content.onGeometryChange(for: CGFloat.self) { geometry in
                geometry.bounds(of: .scrollView)?.minY ?? 0
            } action: { _ in
                timer.restart(action)
            }
        }
    }
}

@MainActor
private final class SettleTimer {
    private var task: Task<Void, Never>?

    func restart(_ action: @escaping @MainActor () -> Void) {
        task?.cancel()
        task = Task {
            try? await Task.sleep(for: .milliseconds(500))
            if !Task.isCancelled { action() }
        }
    }
}

private struct BottomFollowing: ViewModifier {
    @Binding var atBottom: Bool
    let follows: Bool
    let scrollToBottom: () -> Void
    @State private var following = true
    @State private var scrolling = false
    @State private var settled = false

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content
                .defaultScrollAnchor(.bottom, for: .initialOffset)
                .defaultScrollAnchor(.bottom, for: .sizeChanges)
                .onScrollGeometryChange(for: BottomEdge.self, of: BottomEdge.init) { _, new in
                    atBottom = new.reached
                    guard follows else { return }
                    if new.overshot ? !scrolling : following && !new.reached { scrollToBottom() }
                }
                .onScrollPhaseChange { _, phase, context in
                    scrolling = phase.isScrolling
                    if phase == .interacting { following = false }
                    if phase == .idle { following = follows && BottomEdge(context.geometry).reached }
                }
        } else {
            content.onAppear {
                guard !settled else { return }
                settled = true
                scrollToBottom()
            }
        }
    }
}

@available(iOS 18.0, *)
private struct BottomEdge: Equatable {
    let inset: CGFloat
    let reached: Bool
    let overshot: Bool

    init(_ geometry: ScrollGeometry) {
        inset = geometry.contentInsets.bottom
        let end = geometry.visibleRect.maxY - inset
        reached = end >= geometry.contentSize.height - 1
        overshot = end > geometry.contentSize.height + 1
            && geometry.contentOffset.y > -geometry.contentInsets.top + 1
    }
}
