import Foundation

public enum StegoChain {
    public static let maxInputChars = 1_000_000
    public static let maxFrames = 32

    public struct Scan: Sendable {
        public let first: Data?
        public let frames: [Data]

        public static let empty = Scan(first: nil, frames: [])
    }

    public static func first(_ text: String) -> Data? {
        TextStego.decode(text) ?? SmartTextStego.decode(text) ?? LetterStego.decode(text)
    }

    public static func scan(_ text: String) -> Scan {
        guard text.utf16.count <= maxInputChars else { return .empty }
        var frames: [Data] = []
        func add(_ found: [Data]) {
            for data in found where frames.count < maxFrames && !frames.contains(data) { frames.append(data) }
        }
        add(TextStego.frames(text, extended: false, limit: maxFrames))
        add(SmartTextStego.frames(text, limit: maxFrames - frames.count))
        add(LetterStego.frames(text, limit: maxFrames - frames.count))
        let first = frames.first
        add(TextStego.frames(text, extended: true, limit: maxFrames - frames.count))
        return Scan(first: first, frames: frames)
    }
}
