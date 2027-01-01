import SwiftUI
import ImageIO

@MainActor
final class BrowseHistory: ObservableObject {
    static let shared = BrowseHistory()
    private let defaults: UserDefaults
    private let name = "reader.online.v1"
    @Published var value: BrowsePreferences {
        didSet {
            if let data = value.encoded { defaults.set(data, forKey: name) }
        }
    }

    private init() {
        var storage = UserDefaults.standard
        #if DEBUG && os(macOS)
        if ReaderReview.enabled { storage = ReaderReview.defaults }
        #elseif DEBUG && targetEnvironment(simulator)
        if let raw = ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"], let id = UUID(uuidString: raw),
           let temporary = UserDefaults(suiteName: "OnlineReview-" + id.uuidString) {
            storage = temporary
        }
        #endif
        defaults = storage
        let saved = storage.data(forKey: "reader.online.v1")
        value = BrowsePreferences(saved: saved, digest: BrowsePreferences.fingerprint)
        // Replace any URL-based IDs from earlier previews as soon as they are read.
        if saved != nil, let data = value.encoded { storage.set(data, forKey: name) }
    }
}

struct BrowseProblem: View {
    let key: String
    let problem: SourceFailure
    let retry: () -> Void
    @ObservedObject private var store = SourceStore.shared
    @State private var login = false

    var body: some View {
        VStack(alignment: .leading, spacing: Space.related) {
            Label(problem.message, systemImage: problem.needsLogin ? "person.crop.circle" : "exclamationmark.triangle")
                .accessibilityIdentifier("browse.problem." + key)
            if problem.needsLogin, let source = store.state?.item(key), source.enabled && source.canLogin {
                Button("登录漫画源") { login = true }.accessibilityIdentifier("source.signIn")
            } else {
                Button("重试", action: retry).accessibilityIdentifier("browse.retry." + key)
            }
        }
        .buttonStyle(.bordered)
        .sheet(isPresented: $login) {
            SourceSheet(title: store.state?.item(key)?.name ?? "登录") { SourceLogin(key: key) }
        }
    }
}

/// Limit concurrent image transfers in the entire app, not just each window.
/// There is no disk cache. Even an identical reference is scoped to one
/// source revision, including an account change or an updated script.
@MainActor
final class BrowseImages {
    static let shared = BrowseImages()
    private let cache = NSCache<NSString, CGImage>()
    private var available = 4
    private var waiting = [CheckedContinuation<Void, Never>]()

    private init() {
        cache.countLimit = 72
        resize(to: PreferenceCenter.shared.model.cache)
    }

    func resize(to mib: Int) {
        cache.totalCostLimit = min(128, max(8, mib)) * 1024 * 1024
        clear()
    }

    func clear() { cache.removeAllObjects() }

    private func acquire() async {
        if available > 0 { available -= 1 }
        else { await withCheckedContinuation { waiting.append($0) } }
    }

    private func release() {
        if waiting.isEmpty { available += 1 }
        else { waiting.removeFirst().resume() }
    }

    func load(key: String, reference: String, revision: Int, pixels: Int) async throws -> CGImage {
        let identity = "\(key.utf8.count):\(key):\(revision):\(pixels):\(reference)" as NSString
        if let image = cache.object(forKey: identity) { return image }
        await acquire()
        defer { release() }
        try Task.checkCancellation()
        if let image = cache.object(forKey: identity) { return image }
        let content: BrowseImage = try await SourceStore.shared.browse(
            SourceRequest(op: "image", key: key, url: reference), revision: revision)
        let decoded = try await Task.detached(priority: .userInitiated) {
            guard let data = Data(base64Encoded: content.bytes),
                  let source = CGImageSourceCreateWithData(data as CFData, nil) else {
                throw SourceFailure("source_error")
            }
            var limit = pixels
            if let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
               let width = properties[kCGImagePropertyPixelWidth] as? Int,
               let height = properties[kCGImagePropertyPixelHeight] as? Int, width > 0, height > 0 {
                let ratio = min(1, sqrt(16_000_000 / (Double(width) * Double(height))))
                limit = max(1, Int(min(Double(pixels), Double(max(width, height)) * ratio)))
            }
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceThumbnailMaxPixelSize: limit
            ]
            guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
                throw SourceFailure("source_error")
            }
            return image
        }.value
        try Task.checkCancellation()
        guard reference.hasPrefix("offline:") || SourceStore.shared.revision(key) == revision else {
            throw SourceFailure("stale")
        }
        let cost = decoded.bytesPerRow * decoded.height
        if cost < cache.totalCostLimit { cache.setObject(decoded, forKey: identity, cost: cost) }
        return decoded
    }
}

struct BrowsePicture: View {
    let key: String
    let reference: String
    let revision: Int
    var page = false
    var label = "封面"
    var loaded: (() -> Void)?
    @State private var image: CGImage?
    @State private var issue: SourceFailure?
    @State private var attempt = 0

    var body: some View {
        ZStack {
            if let image {
                Image(image, scale: 1, label: Text(label)).resizable().scaledToFit()
                    .accessibilityIdentifier(page ? "browse.page" : "browse.cover")
            } else if page, let issue {
                BrowseProblem(key: key, problem: issue) { attempt += 1 }.padding(Space.inset)
            } else if reference.isEmpty || issue != nil {
                Image(systemName: "photo").foregroundStyle(.secondary)
                    .accessibilityLabel("暂无图片")
            } else {
                ProgressView().accessibilityLabel("正在加载图片")
            }
        }
        .task(id: attempt) {
            guard !reference.isEmpty, image == nil else { return }
            issue = nil
            do {
                let result = try await BrowseImages.shared.load(key: key, reference: reference, revision: revision,
                                                                pixels: page ? 8192 : 640)
                guard !Task.isCancelled else { return }
                image = result
                loaded?()
            } catch {
                if !Task.isCancelled { issue = error as? SourceFailure ?? SourceFailure("source_error") }
            }
        }
        .onDisappear { image = nil }
    }
}
