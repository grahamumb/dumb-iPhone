import Foundation
import Security

/// Where the server is and the token it accepts, kept in this phone's Keychain.
///
/// Set once. The app offers no way to change it, because pointing the phone at a different server would
/// be a way around every rule. To reset, run from Xcode with the launch argument `-resetConnection`.
nonisolated struct Connection: Codable, Equatable, Sendable {
    var server: URL
    var token: String

    init?(server: String, token: String) {
        let address = server.trimmingCharacters(in: .whitespacesAndNewlines)
        let token = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: address), let host = url.host(), token.count >= 32,
            url.scheme == "https" || (url.scheme == "http" && ["localhost", "127.0.0.1"].contains(host))
        else { return nil }
        self.server = url
        self.token = token
    }

    private static var query: [CFString: Any] {
        [
            kSecClass: kSecClassGenericPassword, kSecAttrService: "wisephone", kSecAttrAccount: "connection",
        ]
    }

    static func load() -> Connection? {
        var result: CFTypeRef?
        let query = query.merging([kSecReturnData: true]) { $1 }
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(Connection.self, from: data)
    }

    func save() throws {
        Self.reset()
        let item = try Self.query.merging([
            kSecValueData: JSONEncoder().encode(self),
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]) { $1 }
        guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else {
            throw APIError(errorDescription: "Couldn't save to the Keychain.")
        }
    }

    static func reset() {
        SecItemDelete(query as CFDictionary)
    }
}
