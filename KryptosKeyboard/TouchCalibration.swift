import Foundation

enum TouchCalibration {
    private static let storeKey = TypingMemory.touchKey
    private static let lock = NSLock()
    private nonisolated(unsafe) static var cached: TouchOffsets?
    private nonisolated(unsafe) static var loadedFromStore = false
    private nonisolated(unsafe) static var dirty = false
    private nonisolated(unsafe) static var generation = 0
    private static let writer = DispatchQueue(label: "kryptos.keyboard.touch", qos: .utility)

    static func prefetch() {
        lock.lock()
        let ready = cached != nil
        let gen = generation
        lock.unlock()
        guard !ready else { return }
        writer.async {
            let loaded: TouchOffsets
            let fromStore: Bool
            switch SecureBlob.readStrict(storeKey) {
            case .unavailable:
                return
            case .absent:
                loaded = TouchOffsets()
                fromStore = false
            case .found(let data):
                loaded = TouchOffsets.decode(data) ?? TouchOffsets()
                fromStore = true
            }
            lock.lock()
            if cached == nil, gen == generation {
                cached = loaded
                loadedFromStore = fromStore
            }
            lock.unlock()
        }
    }

    static func current() -> TouchOffsets? {
        lock.lock()
        defer { lock.unlock() }
        return cached
    }

    static func record(row: Int, error: Double, pitch: Double) {
        lock.lock()
        if cached?.record(row: row, error: error, pitch: pitch) == true { dirty = true }
        lock.unlock()
    }

    static func persist() {
        lock.lock()
        guard dirty, let snapshot = cached else {
            lock.unlock()
            return
        }
        dirty = false
        let gen = generation
        let hadStoredCopy = loadedFromStore
        lock.unlock()
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        writer.async {
            guard SharedStore.isShared else { return }
            if hadStoredCopy, SharedStore.read(storeKey) == nil {
                dropEverything()
                return
            }
            lock.lock()
            let current = gen == generation
            lock.unlock()
            guard current, SecureBlob.write(storeKey, data) else { return }
            lock.lock()
            if gen == generation { loadedFromStore = true }
            lock.unlock()
        }
    }

    static func dropEverything() {
        lock.lock()
        generation += 1
        cached = nil
        loadedFromStore = false
        dirty = false
        lock.unlock()
    }
}
