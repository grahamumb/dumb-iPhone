import Foundation

// The server's JSON, as in server/src/types.ts. Times are epoch milliseconds.

nonisolated struct PageResult: Codable, Equatable, Sendable {
    var allow: Bool
    var reason: String
    var source: String
    var restricted: Bool
    var canAppeal: Bool

    static func failure(_ reason: String) -> PageResult {
        PageResult(allow: false, reason: reason, source: "error", restricted: false, canAppeal: false)
    }
}

nonisolated struct StoreApp: Codable, Identifiable, Hashable, Sendable {
    var bundleId: String
    var name: String
    var developer: String
    var category: String
    var price: String
    var icon: String
    var id: String { bundleId }
}

nonisolated struct AppRequest: Codable, Identifiable, Sendable {
    enum Status: String, Codable, Sendable {
        case denied, asking, cooldown, installing, active, expired, removed, cancelled
    }

    var id: String
    var app: StoreApp
    var reason: String
    var status: Status
    var question: String?
    var decisionReason: String
    var riskNotes: String
    var webAlternative: String?
    var eligibleAt: Double?
    var expiresAt: Double?
    var problem: String?
    var createdAt: Double
}

nonisolated struct ServerStatus: Codable, Sendable {
    struct Settings: Codable, Sendable {
        var browsingPolicy: String
        var appPolicy: String
        var allowlist: [String]
        var blocklist: [String]
        var cooldownHours: Int
        var cacheDays: Int
        var dailyRestrictedPages: Int
    }

    struct Pending: Codable, Identifiable, Sendable {
        var id: String
        var type: String
        var value: String
        var effectiveAt: Double
    }

    struct Blocked: Codable, Hashable, Sendable {
        var at: Double
        var subject: String
        var detail: String
    }

    var now: Double
    var mdm: String
    var settings: Settings
    var pending: [Pending]
    var requests: [AppRequest]
    var blocked: [Blocked]
    var restrictedPagesToday: Int
    var restrictedDomains: [String]
}

nonisolated struct Turn: Codable, Hashable, Sendable {
    var question: String
    var answer: String
}

nonisolated struct SearchReply: Codable, Sendable {
    struct Source: Codable, Hashable, Sendable {
        var url: String
        var title: String
    }

    var kind: String
    var url: String?
    var text: String?
    var sources: [Source]?
}

nonisolated struct APIError: LocalizedError {
    var errorDescription: String?
}

/// Talks to the Wisephone server. All rules live there; the phone only shows and enforces its answers.
nonisolated struct API: Sendable {
    var connection: Connection

    func get<Reply: Decodable>(_ path: String) async throws -> Reply {
        try await send(request(path))
    }

    func post<Reply: Decodable>(_ path: String, _ body: some Encodable) async throws -> Reply {
        var request = request(path)
        request.httpMethod = "POST"
        request.httpBody = try JSONEncoder().encode(body)
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        return try await send(request)
    }

    private func request(_ path: String) -> URLRequest {
        // Longer than the server's own limits, so its explanation arrives before we give up.
        var request = URLRequest(url: connection.server.appending(path: "v1/\(path)"), timeoutInterval: 180)
        request.setValue("Bearer \(connection.token)", forHTTPHeaderField: "authorization")
        return request
    }

    private func send<Reply: Decodable>(_ request: URLRequest) async throws -> Reply {
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            let message = try? JSONDecoder().decode([String: String].self, from: data)["error"]
            throw APIError(errorDescription: message ?? "The server didn't answer properly. Try again.")
        }
        return try JSONDecoder().decode(Reply.self, from: data)
    }
}
