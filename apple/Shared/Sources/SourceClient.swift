import Foundation
import ReVeneraCore
#if canImport(Security)
import Security
#endif

/// A single core owns this profile across windows. No account data goes into
/// UserDefaults, SwiftUI restoration or the general-purpose reader library.
struct SourceClient {
    private let shelf: SourceShelf
    var uiLanguage: String?

    init(directory: URL, external: Bool, vaultKey: Data) throws {
        shelf = try SourceShelf(directory: directory.path, external: external, vaultKey: vaultKey)
    }

    func perform<T: Decodable>(_ request: SourceRequest) throws -> T {
        var localized = request
        localized.uiLanguage = request.uiLanguage ?? uiLanguage
        return try SourceReply<T>.decode(shelf.perform(requestJson: try localized.json()))
    }

    func perform(_ request: HomeDailyRequest) throws -> BrowsePage {
        var localized = request
        localized.uiLanguage = request.uiLanguage ?? uiLanguage
        let json = String(decoding: try JSONEncoder().encode(localized), as: UTF8.self)
        let page = try SourceReply<BrowsePage>.decode(shelf.perform(requestJson: json))
        guard request.accepts(page) else { throw SourceFailure("wrong_source") }
        return page
    }

    #if canImport(Security)
    static func open(reviewDirectory: URL? = nil) throws -> Self {
        #if REVENERA_STORE || (os(iOS) && !DEBUG)
        let external = false
        #else
        let external = true
        #endif
        let files = FileManager.default
        #if DEBUG
        #if targetEnvironment(simulator)
        let profile = ProcessInfo.processInfo.environment["REVENERA_ARCHIVE_TEST"]
            .flatMap { UUID(uuidString: $0) }
            .map { files.temporaryDirectory.appendingPathComponent("SourcesReview-" + $0.uuidString) }
        let loadSamples = ProcessInfo.processInfo.arguments.contains("-browseReview")
        #else
        let profile = reviewDirectory
        let loadSamples = profile != nil && !CommandLine.arguments.contains("-publicReader")
        #endif
        if let profile {
            let live = CommandLine.arguments.contains("-publicReader")
            let client = try Self(directory: profile, external: external && !live, vaultKey: Data())
            let state: SourceState = try client.perform(SourceRequest(op: "state"))
            if loadSamples && state.items.isEmpty {
                // Only bundled, reviewed fixtures in a disposable profile.
                for name in ["second", "browse"] {
                    guard let fixture = Bundle.main.url(forResource: name, withExtension: "js",
                                                        subdirectory: "HomeSamples") else {
                        throw SourceFailure("storage")
                    }
                    let preview: SourcePreview = try client.perform(SourceRequest.read(fixture))
                    let _: SourceState = try client.perform(SourceRequest(op: "commit", ticket: preview.ticket))
                }
            }
            #if targetEnvironment(simulator)
            if loadSamples && ProcessInfo.processInfo.arguments.contains("-offlineReview") {
                for source in state.items where source.enabled {
                    let _: SourceState = try client.perform(SourceRequest(op: "enable", key: source.key, value: false))
                }
            }
            #endif
            return client
        }
        #endif
        let parent = try files.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                   appropriateFor: nil, create: true)
        var directory = parent.appendingPathComponent("Sources", isDirectory: true)
        try files.createDirectory(at: directory, withIntermediateDirectories: true,
                                  attributes: [.posixPermissions: 0o700])
        // A device-only Keychain key cannot decrypt accounts restored to another device.
        var resources = URLResourceValues()
        resources.isExcludedFromBackup = true
        try directory.setResourceValues(resources)
        return try Self(directory: directory, external: external, vaultKey: deviceKey() ?? Data())
    }

    private static func deviceKey() -> Data? {
        guard let identifier = Bundle.main.bundleIdentifier else { return nil }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: identifier + ".sources",
            kSecAttrAccount as String: "vault.v1"
        ]
        var lookup = query
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &result)
        if status == errSecSuccess {
            guard let data = result as? Data, data.count == 32 else { return nil }
            return data
        }
        // A locked or unavailable keychain must not replace an existing key.
        guard status == errSecItemNotFound else { return nil }
        var key = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, key.count, &key) == errSecSuccess else { return nil }
        var item = query
        item[kSecValueData as String] = Data(key)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else { return nil }
        return Data(key)
    }
    #endif
}
