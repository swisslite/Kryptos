import UIKit
import ImageIO
import AVFoundation
import UniformTypeIdentifiers
import CipherCore

enum FileKind {
    case image, video, audio, other

    init(_ file: FileRef) {
        if file.mime == "image/svg+xml" {
            self = .other
        } else if file.mime.hasPrefix("image/") {
            self = .image
        } else if file.mime.hasPrefix("video/") {
            self = .video
        } else if file.mime.hasPrefix("audio/") {
            self = .audio
        } else {
            self = .other
        }
    }

    var symbol: String {
        switch self {
        case .image: "photo"
        case .video: "film"
        case .audio: "waveform"
        case .other: "doc"
        }
    }
}

enum FileImage {
    private static let allowed: Set<String> = [
        UTType.jpeg.identifier, UTType.png.identifier, UTType.gif.identifier, UTType.webP.identifier,
        UTType.heic.identifier, UTType.heif.identifier, UTType.tiff.identifier, UTType.bmp.identifier, "public.avif",
    ]
    private static let tiled: Set<String> = [UTType.jpeg.identifier, UTType.heic.identifier, UTType.heif.identifier, "public.avif"]
    private static let maxTiledPixels = 1 << 28
    private static let maxDecodedBytes = 3 << 27

    static func decode(_ source: FileSource, side: Int) -> UIImage? {
        guard source.size > 0, let provider = provider(source),
              let images = CGImageSourceCreateWithDataProvider(provider, [kCGImageSourceShouldCache: false] as CFDictionary),
              let type = CGImageSourceGetType(images) as String?, allowed.contains(type),
              let properties = CGImageSourceCopyPropertiesAtIndex(images, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, width > 0,
              let height = properties[kCGImagePropertyPixelHeight] as? Int, height > 0 else { return nil }
        let (pixels, overflow) = width.multipliedReportingOverflow(by: height)
        guard !overflow, pixels <= maxTiledPixels else { return nil }
        if !tiled.contains(type) {
            let shown = min(pixels, side * side)
            guard (pixels + shown) * decodedBytesPerPixel(properties, type) <= maxDecodedBytes else { return nil }
        }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: side,
        ]
        return CGImageSourceCreateThumbnailAtIndex(images, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
    }

    private static func decodedBytesPerPixel(_ properties: [CFString: Any], _ type: String) -> Int {
        let depth = max(8, properties[kCGImagePropertyDepth] as? Int ?? 8)
        let model = properties[kCGImagePropertyColorModel] as? String
        let colors = model == (kCGImagePropertyColorModelGray as String) ? 1 : model == (kCGImagePropertyColorModelCMYK as String) ? 4 : 3
        let channels = colors + ((properties[kCGImagePropertyHasAlpha] as? Bool) == true ? 1 : 0)
        let bytes = max(4, channels * depth / 8)
        return type == UTType.gif.identifier ? bytes * 2 : bytes
    }

    private static func provider(_ source: FileSource) -> CGDataProvider? {
        var callbacks = CGDataProviderDirectCallbacks(
            version: 0, getBytePointer: nil, releaseBytePointer: nil,
            getBytesAtPosition: { info, buffer, position, count in
                guard let info else { return 0 }
                let source = Unmanaged<FileSource>.fromOpaque(info).takeUnretainedValue()
                guard let data = try? source.read(at: Int64(position), count: count) else { return 0 }
                data.copyBytes(to: buffer.assumingMemoryBound(to: UInt8.self), count: data.count)
                return data.count
            },
            releaseInfo: { info in
                if let info { Unmanaged<FileSource>.fromOpaque(info).release() }
            })
        let info = Unmanaged.passRetained(source)
        guard let provider = CGDataProvider(directInfo: info.toOpaque(), size: off_t(source.size), callbacks: &callbacks) else {
            info.release()
            return nil
        }
        return provider
    }
}

final class FileAsset: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    let asset: AVURLAsset
    private let source: FileSource
    private let type: String
    private let queue = DispatchQueue(label: "kryptos.files.media", qos: .userInitiated)

    private static func isPlaylist(_ source: FileSource) -> Bool {
        guard let start = try? source.read(at: 0, count: 1024) else { return true }
        return String(decoding: start, as: UTF8.self).uppercased().contains("#EXTM3U")
    }

    init?(_ source: FileSource, _ file: FileRef) {
        let ending = (file.name as NSString).pathExtension.lowercased()
        let named = UTType(filenameExtension: ending).flatMap { $0.conforms(to: .audiovisualContent) ? $0 : nil }
        guard let found = named ?? UTType(mimeType: file.mime), found.conforms(to: .audiovisualContent),
              !Self.isPlaylist(source),
              let suffix = named == nil ? found.preferredFilenameExtension : ending,
              let url = URL(string: "kryptos-file://local/\(UUID().uuidString).\(suffix)") else { return nil }
        self.source = source
        type = found.identifier
        asset = AVURLAsset(url: url, options: [AVURLAssetReferenceRestrictionsKey: AVAssetReferenceRestrictions.forbidAll.rawValue])
        super.init()
        asset.resourceLoader.setDelegate(self, queue: queue)
    }

    func close() { source.close() }

    func resourceLoader(_ loader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest) -> Bool {
        if let information = request.contentInformationRequest {
            information.contentType = type
            information.contentLength = source.size
            information.isByteRangeAccessSupported = true
            information.isEntireLengthAvailableOnDemand = true
        }
        serve(request)
        return true
    }

    private func serve(_ request: AVAssetResourceLoadingRequest) {
        guard !request.isCancelled, !request.isFinished else { return }
        guard let data = request.dataRequest else { return request.finishLoading() }
        let end = data.requestsAllDataToEndOfResource
            ? source.size : min(source.size, data.requestedOffset + Int64(data.requestedLength))
        let at = data.currentOffset
        guard at < end else { return request.finishLoading() }
        let edge = (at / Int64(FileFormat.chunkSize) + 1) * Int64(FileFormat.chunkSize)
        do {
            data.respond(with: try source.read(at: at, count: Int(min(end, edge) - at)))
        } catch {
            return request.finishLoading(with: error)
        }
        queue.async { self.serve(request) }
    }
}

@MainActor
enum FilePreviews {
    static let thumbSide = 640
    private static let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 32 << 20
        return cache
    }()
    private static let queue = DispatchQueue(label: "kryptos.files.previews", qos: .userInitiated)

    static func cached(_ file: FileRef) -> UIImage? { cache.object(forKey: file.id as NSString) }

    static func forgetAll() { cache.removeAllObjects() }

    static func thumb(_ profileID: UUID, _ file: FileRef) async -> UIImage? {
        if let known = cached(file) { return known }
        let made: UIImage?
        switch FileKind(file) {
        case .image: made = await image(profileID, file, side: thumbSide)
        case .video: made = await frame(profileID, file)
        case .audio, .other: made = nil
        }
        guard let made, FileVault.has(profileID, file.id) else { return nil }
        let pixels = made.size.width * made.scale * made.size.height * made.scale
        cache.setObject(made, forKey: file.id as NSString, cost: Int(pixels) * 4)
        return made
    }

    static func image(_ profileID: UUID, _ file: FileRef, side: Int) async -> UIImage? {
        await withCheckedContinuation { continuation in
            queue.async {
                let made = autoreleasepool { () -> UIImage? in
                    guard let source = try? FileVault.open(profileID, file) else { return nil }
                    defer { source.close() }
                    return FileImage.decode(source, side: side)
                }
                continuation.resume(returning: made)
            }
        }
    }

    private static func frame(_ profileID: UUID, _ file: FileRef) async -> UIImage? {
        guard let source = try? FileVault.open(profileID, file) else { return nil }
        defer { source.close() }
        guard let media = FileAsset(source, file) else { return nil }
        let generator = AVAssetImageGenerator(asset: media.asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: thumbSide, height: thumbSide)
        let made = try? await generator.image(at: .zero).image
        return withExtendedLifetime(media) { made.map { UIImage(cgImage: $0) } }
    }
}
