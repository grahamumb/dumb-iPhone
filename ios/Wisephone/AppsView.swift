import SwiftUI

extension AppRequest {
    var isReady: Bool { status == .cooldown && Date(ms: eligibleAt ?? .infinity) <= .now }
    var needsYou: Bool { status == .asking || isReady }
}

struct AppsView: View {
    @Environment(AppModel.self) private var app
    @State private var requesting = false

    var body: some View {
        let requests = app.status?.requests ?? []
        let waiting = requests.filter { [.asking, .cooldown, .installing].contains($0.status) }
        let current = requests.filter { $0.status == .active }
        let past = requests.filter { [.denied, .expired, .removed, .cancelled].contains($0.status) }
        NavigationStack {
            List {
                if requests.isEmpty {
                    ContentUnavailableView(
                        "No extra apps", systemImage: "square.grid.2x2",
                        description: Text("If you need an app, ask for it here and say why.")
                    )
                    .listRowSeparator(.hidden)
                }
                section("Waiting", waiting)
                section("On your phone", current)
                section("Earlier", past)
            }
            .navigationTitle("Apps")
            .toolbar { Button("Request an App", systemImage: "plus") { requesting = true } }
            .refreshable { await app.refresh() }
            .sheet(isPresented: $requesting) { RequestView() }
        }
    }

    @ViewBuilder private func section(_ title: String, _ requests: [AppRequest]) -> some View {
        if !requests.isEmpty {
            Section(title) { ForEach(requests) { RequestRow(request: $0, isManual: app.status?.mdm == "manual") } }
        }
    }
}

private struct RequestRow: View {
    @Environment(AppModel.self) private var app
    let request: AppRequest
    let isManual: Bool
    @State private var answer = ""
    @State private var busy = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            AppLabel(app: request.app, detail: summary)
            if !request.decisionReason.isEmpty { Text(request.decisionReason).font(.subheadline) }
            if !request.riskNotes.isEmpty, request.status == .active {
                Text("Watch for: \(request.riskNotes)").font(.caption).foregroundStyle(.secondary)
            }
            if let problem = request.problem { Text(problem).font(.caption).foregroundStyle(.orange) }
            if let site = request.webAlternative.flatMap(URL.init(string:)), request.status != .active {
                Button("Use \(site.shortHost) instead", systemImage: "globe") { app.open(site, purpose: request.reason) }
            }
            actions
        }
        .buttonStyle(.bordered)
        .disabled(busy)
        .padding(.vertical, 4)
    }

    private var summary: String {
        let style = Date.FormatStyle(date: .abbreviated, time: .shortened)
        switch request.status {
        case .asking: return "Has a question for you"
        case .cooldown:
            return request.isReady ? "Ready to confirm" : "Can be confirmed \(Date(ms: request.eligibleAt ?? 0).formatted(style))"
        case .installing: return isManual ? "Approved: add it from your Mac" : "Installing"
        case .active: return request.expiresAt.map { "Until \(Date(ms: $0).formatted(style))" } ?? "Allowed"
        case .denied: return "Not allowed · \(Date(ms: request.createdAt).formatted(style))"
        case .expired: return "Pass ended"
        case .removed: return "Removed"
        case .cancelled: return "Cancelled"
        }
    }

    @ViewBuilder private var actions: some View {
        switch request.status {
        case .asking:
            Text(request.question ?? "").font(.subheadline.bold())
            TextField("Your answer", text: $answer, axis: .vertical).textFieldStyle(.roundedBorder)
            HStack {
                Button("Send") { act("answer", ["answer": answer]) }.disabled(answer.isBlank)
                Button("Cancel Request") { act("cancel") }
            }
        case .cooldown:
            HStack {
                if request.isReady { Button("I Still Want It") { act("confirm") } }
                Button("Never Mind") { act("cancel") }
            }
        case .installing where isManual: Button("It's Installed") { act("installed") }
        case .active: Button("Remove", role: .destructive) { act("remove") }
        default: EmptyView()
        }
    }

    private func act(_ action: String, _ extra: [String: String] = [:]) {
        busy = true
        Task {
            let _: AppRequest? = await app.perform("apps/\(action)", extra.merging(["id": request.id]) { $1 })
            busy = false
        }
    }
}

private struct AppLabel: View {
    let app: StoreApp
    let detail: String

    var body: some View {
        HStack(spacing: 12) {
            AsyncImage(url: URL(string: app.icon)) {
                $0.resizable()
            } placeholder: {
                Color(.systemFill)
            }
            .frame(width: 44, height: 44).clipShape(.rect(cornerRadius: 10)).accessibilityHidden(true)
            VStack(alignment: .leading) {
                Text(app.name).font(.headline).lineLimit(2)
                Text(detail).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

/// Say what you need and why, then pick the exact app.
private struct RequestView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var reason = ""
    @State private var results: [StoreApp]?
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Which app?") {
                    TextField("Name, or what it does", text: $query).submitLabel(.search).onSubmit(find)
                }
                Section {
                    TextField("For example: parking downtown tonight", text: $reason, axis: .vertical).lineLimit(2...5)
                } header: {
                    Text("Why do you need it?")
                } footer: {
                    Text("Short is fine. If it's urgent or a one-off, say so: you can get a pass that ends by itself.")
                }
                if let results {
                    Section(results.isEmpty ? "Nothing found" : "Pick one to ask for") {
                        ForEach(results) { found in
                            Button {
                                ask(for: found)
                            } label: {
                                AppLabel(app: found, detail: "\(found.developer) · \(found.price)")
                            }
                            .tint(.primary).disabled(reason.isBlank)
                        }
                    }
                }
            }
            .disabled(busy)
            .navigationTitle("Request an app")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else { Button("Find", action: find).disabled(query.isBlank) }
                }
            }
        }
        .interactiveDismissDisabled(busy)
    }

    private func find() {
        guard !query.isBlank else { return }
        busy = true
        Task {
            struct Found: Decodable { var apps: [StoreApp] }
            let found: Found? = await app.perform("apps/find", ["query": query])
            results = found?.apps
            busy = false
            if found == nil { dismiss() }  // the error alert is behind this sheet
        }
    }

    private func ask(for found: StoreApp) {
        busy = true
        Task {
            let _: AppRequest? = await app.perform(
                "apps/request",
                [
                    "bundleId": found.bundleId, "query": query, "reason": reason, "timezone": TimeZone.current.identifier,
                ])
            dismiss()
        }
    }
}
