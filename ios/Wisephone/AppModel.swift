import SwiftUI

/// What one trip into the browser is for. Pages on feed sites must serve the purpose.
struct BrowserSession: Identifiable {
    let id = UUID()
    var url: URL
    var purpose: String
}

/// App-wide state: the server connection, its latest status, and the open browser.
@Observable
final class AppModel {
    private(set) var connection = Connection.load()
    private(set) var status: ServerStatus?
    var browser: BrowserSession?
    /// A link to a feed site that needs a purpose before it opens.
    var needsPurpose: URL?
    /// Opens once the sheet that asked for it has gone: iOS drops a screen presented during a dismissal.
    @ObservationIgnored private var queued: (url: URL, purpose: String)?
    var error: String?

    var api: API? { connection.map(API.init) }

    func connect(server: String, token: String) async throws {
        guard let new = Connection(server: server, token: token) else {
            throw APIError(errorDescription: "Enter the server's https address and the full token.")
        }
        status = try await API(connection: new).get("status")  // must work before it's saved
        try new.save()
        connection = new
    }

    func refresh() async {
        do {
            status = try await api?.get("status")
        } catch  where !(error is CancellationError || (error as? URLError)?.code == .cancelled) {
            // With a status already on screen, being briefly offline isn't worth an alert.
            if status == nil { self.error = error.localizedDescription }
        } catch {}
    }

    /// Send a change, then reload what the server now says. Problems show as an alert.
    @discardableResult
    func perform<Reply: Decodable>(_ path: String, _ body: [String: String]) async -> Reply? {
        guard let api else { return nil }
        do {
            let reply: Reply = try await api.post(path, body)
            await refresh()
            return reply
        } catch {
            self.error = error.localizedDescription
            return nil
        }
    }

    func check(_ url: URL, purpose: String) async -> PageResult {
        guard let api else { return .failure("Wisephone isn't connected to its server yet.") }
        do {
            return try await api.post("check", ["url": url.absoluteString, "purpose": purpose])
        } catch {
            return .failure("Couldn't check this page: \(error.localizedDescription)")
        }
    }

    func appeal(_ url: URL, purpose: String, why: String) async -> PageResult {
        guard let api else { return .failure("Wisephone isn't connected to its server yet.") }
        do {
            return try await api.post("appeal", ["url": url.absoluteString, "purpose": purpose, "why": why])
        } catch {
            return .failure("Couldn't review this page: \(error.localizedDescription)")
        }
    }

    /// Open a page. Asking for a missing purpose first beats opening a feed site only to block it.
    func open(_ url: URL, purpose: String = "") {
        if purpose.isEmpty, isRestricted(url) {
            needsPurpose = url
        } else {
            browser = BrowserSession(url: url, purpose: purpose)
        }
    }

    func openAfterDismissal(_ url: URL, purpose: String) { queued = (url, purpose) }

    func sheetDismissed() {
        guard let next = queued else { return }
        queued = nil
        open(next.url, purpose: next.purpose)
    }

    /// A link handed over by another app: https://… or wisephone://open?url=https://…
    func handle(incoming url: URL) {
        if url.scheme == "wisephone" {
            let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
            guard let inner = items?.first(where: { $0.name == "url" })?.value.flatMap(URL.init(string:)), inner.isWeb else { return }
            open(inner)
        } else if url.isWeb {
            open(url)
        }
    }

    func isRestricted(_ url: URL) -> Bool {
        url.matches(anyOf: status?.restrictedDomains ?? [])
    }
}

extension URL {
    nonisolated var isWeb: Bool { ["http", "https"].contains(scheme?.lowercased()) && host() != nil }

    nonisolated func matches(anyOf domains: [String]) -> Bool {
        guard let host = host()?.lowercased() else { return false }
        return domains.contains { host == $0 || host.hasSuffix(".\($0)") }
    }

    /// The host without "www.", for display.
    nonisolated var shortHost: String {
        let host = host() ?? absoluteString
        return host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
    }
}

extension Date {
    init(ms: Double) { self.init(timeIntervalSince1970: ms / 1000) }
}
