import Foundation
import CoreGraphics

enum KeyZones {
    static let hysteresis: CGFloat = 8

    static func rowAt(_ y: CGFloat, faceTops: [CGFloat], shifts: [CGFloat]) -> Int? {
        guard !faceTops.isEmpty else { return nil }
        for i in faceTops.indices.dropFirst() {
            let shift = i - 1 < shifts.count ? shifts[i - 1] : 0
            if y < faceTops[i] + shift { return i - 1 }
        }
        return faceTops.count - 1
    }

    static func distanceOutside(_ rect: CGRect, _ point: CGPoint) -> CGFloat {
        let dx = max(rect.minX - point.x, point.x - rect.maxX, 0)
        let dy = max(rect.minY - point.y, point.y - rect.maxY, 0)
        return hypot(dx, dy)
    }
}

struct TouchOffsets: Codable, Equatable, Sendable {
    static let rows = 4
    static let minSamples = 40
    static let maxSamples = 200
    private static let maxSampleShare = 0.5
    private static let maxShiftShare = 0.25

    private(set) var means: [Double]
    private(set) var counts: [Int]

    init() {
        means = Array(repeating: 0, count: Self.rows)
        counts = Array(repeating: 0, count: Self.rows)
    }

    @discardableResult
    mutating func record(row: Int, error: Double, pitch: Double) -> Bool {
        guard (0 ..< Self.rows).contains(row), error.isFinite, pitch > 0 else { return false }
        guard abs(error) <= pitch * Self.maxSampleShare else { return false }
        let n = min(counts[row] + 1, Self.maxSamples)
        means[row] += (error - means[row]) / Double(n)
        counts[row] = n
        return true
    }

    func shift(upperRow: Int, rowGap: Double, keyHeight: Double) -> Double {
        let rows = [upperRow, upperRow + 1].filter { (0 ..< Self.rows).contains($0) && counts[$0] >= Self.minSamples }
        guard !rows.isEmpty, keyHeight > 0 else { return 0 }
        let mean = rows.map { means[$0] }.reduce(0, +) / Double(rows.count)
        return min(max(mean - rowGap / 2, 0), keyHeight * Self.maxShiftShare)
    }

    static func decode(_ data: Data) -> TouchOffsets? {
        guard let value = try? JSONDecoder().decode(TouchOffsets.self, from: data),
              value.means.count == rows, value.counts.count == rows,
              value.means.allSatisfy(\.isFinite),
              value.counts.allSatisfy({ (0 ... maxSamples).contains($0) }) else { return nil }
        return value
    }
}
