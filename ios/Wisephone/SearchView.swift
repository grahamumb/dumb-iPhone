import SwiftUI

struct SearchView: View {
    @Environment(AppModel.self) private var app
    @AppStorage("recentSearches") private var recentData = Data()
    @AppStorage("pinnedSearches") private var pinnedData = Data()
    @State private var query = ""
    @State private var busy = false
    @State private var turns: [Turn] = []
    @State private var sources: [SearchReply.Source] = []
    @State private var scanning = false
    @State private var task: Task<Void, Never>?
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            List {
                if turns.isEmpty { start } else { conversation }
                if busy {
                    HStack {
                        ProgressView(); Text("Thinking…").foregroundStyle(.secondary)
                    }
                }
            }
            .listStyle(.plain)
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Search")
            .safeAreaInset(edge: .bottom) { searchBar }
            .toolbar {
                if !turns.isEmpty {
                    ToolbarItem(placement: .topBarLeading) { Button("New Search", systemImage: "square.and.pencil", action: startOver) }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Scan QR Code", systemImage: "qrcode.viewfinder") { scanning = true }
                }
            }
            .fullScreenCover(isPresented: $scanning, onDismiss: app.sheetDismissed) {
                ScannerView {
                    app.openAfterDismissal($0, purpose: "Scanned a QR code out in the world, such as a menu, parking meter or sign")
                }
            }
        }
    }

    @ViewBuilder private var start: some View {
        let pinned = pinnedData.strings
        let recent = recentData.strings.filter { !pinned.contains($0) }
        if pinned.isEmpty, recent.isEmpty, !busy {
            ContentUnavailableView(
                "Ask, or go somewhere", systemImage: "magnifyingglass",
                description: Text("A question gets an answer. A site or address opens the page.")
            )
            .listRowSeparator(.hidden)
        }
        if !pinned.isEmpty {
            Section("Pinned") {
                ForEach(pinned, id: \.self) { text in
                    row(text, icon: "pin").swipeActions {
                        Button("Unpin", systemImage: "pin.slash") { pinnedData.strings.removeAll { $0 == text } }
                    }
                }
            }
        }
        if !recent.isEmpty {
            Section("Recent") {
                ForEach(recent, id: \.self) { text in
                    row(text, icon: "clock")
                        .swipeActions {
                            Button("Remove", systemImage: "trash", role: .destructive) { recentData.strings.removeAll { $0 == text } }
                            Button("Pin", systemImage: "pin") { pinnedData.strings.append(text) }.tint(.orange)
                        }
                }
            }
        }
    }

    private func row(_ text: String, icon: String) -> some View {
        Button {
            submit(text)
        } label: {
            Label(text, systemImage: icon).lineLimit(1)
        }.tint(.primary)
    }

    @ViewBuilder private var conversation: some View {
        ForEach(turns, id: \.self) { turn in
            VStack(alignment: .leading, spacing: 12) {
                Text(turn.question).font(.headline)
                MarkdownText(turn.answer)
            }
            .listRowSeparator(.hidden)
        }
        if !sources.isEmpty {
            Section("Sources") {
                ForEach(sources, id: \.self) { source in
                    Button {
                        if let url = URL(string: source.url) { app.open(url, purpose: turns.last?.question ?? "") }
                    } label: {
                        VStack(alignment: .leading) {
                            Text(source.title).lineLimit(1)
                            Text(URL(string: source.url)?.shortHost ?? "").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .tint(.primary)
                }
            }
        }
    }

    private var searchBar: some View {
        VStack(spacing: 8) {
            HStack {
                TextField(turns.isEmpty ? "Ask or enter a site" : "Ask a follow-up", text: $query)
                    .focused($focused).submitLabel(.go).autocorrectionDisabled()
                    .onSubmit { submit(query) }
                if busy {
                    Button("Stop", systemImage: "stop.circle.fill") {
                        task?.cancel(); busy = false
                    }.labelStyle(.iconOnly)
                } else if !query.isEmpty {
                    Button("Clear", systemImage: "xmark.circle.fill") { query = "" }.labelStyle(.iconOnly).tint(.secondary)
                }
            }
            .padding(12)
            .background(.quaternary, in: .capsule)
            if !query.isBlank, !busy {
                HStack {
                    Button("Just tell me") { submit(query, mode: "answer") }
                    Button("Take me there") { submit(query, mode: "navigate") }
                }
                .buttonStyle(.bordered).font(.subheadline)
            }
        }
        .padding()
        .background(.bar)
    }

    private func startOver() {
        task?.cancel()
        (turns, sources, busy) = ([], [], false)
        focused = true
    }

    private func submit(_ text: String, mode: String = "auto") {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, let api = app.api else { return }
        focused = false
        busy = true
        remember(text)
        task?.cancel()
        task = Task {
            defer { if !Task.isCancelled { busy = false } }
            struct Body: Encodable { var query, mode, timezone: String; var history: [Turn] }
            do {
                let body = Body(query: text, mode: mode, timezone: TimeZone.current.identifier, history: turns)
                let reply: SearchReply = try await api.post("search", body)
                guard !Task.isCancelled else { return }
                query = ""
                if let url = reply.url.flatMap(URL.init(string:)) {
                    // A typed address says nothing about why, so it carries no purpose.
                    let isAddress = !text.contains(" ") && text.contains(".")
                    app.open(url, purpose: isAddress ? "" : text)
                } else if let answer = reply.text {
                    turns.append(Turn(question: text, answer: answer))
                    sources = reply.sources ?? []
                }
            } catch {
                if !Task.isCancelled { app.error = error.localizedDescription }
            }
        }
    }

    private func remember(_ text: String) {
        recentData.strings = Array(([text] + recentData.strings.filter { $0 != text }).prefix(15))
    }
}

private extension Data {
    /// A list of strings kept in UserDefaults as JSON.
    var strings: [String] {
        get { (try? JSONDecoder().decode([String].self, from: self)) ?? [] }
        set { self = (try? JSONEncoder().encode(newValue)) ?? Data() }
    }
}

/// Enough Markdown for Claude's short answers: headings, lists, bold and links.
struct MarkdownText: View {
    @Environment(AppModel.self) private var app
    let lines: [String]

    init(_ text: String) {
        lines = text.split(separator: "\n").map(String.init).filter { !$0.isBlank }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                let trimmed = line.trimmingCharacters(in: .whitespaces)
                if trimmed.hasPrefix("#") {
                    Text(inline(String(trimmed.drop { $0 == "#" || $0 == " " }))).font(.headline)
                } else if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") {
                    HStack(alignment: .firstTextBaseline) {
                        Text("•"); Text(inline(String(trimmed.dropFirst(2))))
                    }
                } else {
                    Text(inline(trimmed))
                }
            }
        }
        .textSelection(.enabled)
        // Links go through the filter like everything else, never out to another app.
        .environment(
            \.openURL,
            OpenURLAction { url in
                if url.isWeb { app.open(url) }
                return .handled
            })
    }

    private func inline(_ text: String) -> AttributedString {
        (try? AttributedString(markdown: text)) ?? AttributedString(text)
    }
}
