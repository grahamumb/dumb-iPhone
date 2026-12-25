import SwiftUI
import WebKit

struct BrowserView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var model: BrowserModel
    @State private var started = Date.now
    @State private var appealing: URL?

    init(session: BrowserSession, app: AppModel) {
        _model = State(
            initialValue: BrowserModel(
                url: session.url, purpose: session.purpose, restrictedDomains: app.status?.restrictedDomains ?? [],
                check: { await app.check($0, purpose: $1) }
            ))
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            ZStack {
                WebViewContainer(webView: model.webView)
                switch model.phase {
                case .browsing: EmptyView()
                case .checking: checking
                case let .blocked(url, result): blocked(url, result)
                }
            }
        }
        .interactiveDismissDisabled()
        .onDisappear { model.close() }
        .alert(model.currentURL.shortHost, isPresented: .constant(model.dialog != nil), presenting: model.dialog) { dialog in
            Button("OK") { dialog.answer(true) }
            if dialog.isQuestion { Button("Cancel", role: .cancel) { dialog.answer(false) } }
        } message: {
            Text($0.message)
        }
        .sheet(item: $appealing) { url in
            AppealView(url: url, purpose: model.purpose) { model.openAppealed(url) }
        }
    }

    private var isOffTask: Bool {
        if case let .blocked(_, result) = model.phase { result.restricted } else { false }
    }

    private var header: some View {
        VStack(spacing: 4) {
            HStack(spacing: 20) {
                Button("Close", systemImage: "xmark") { dismiss() }
                Button("Back", systemImage: "chevron.backward") { model.goBack() }
                    .disabled(!model.canReturn || isOffTask)
                VStack(spacing: 0) {
                    Text(model.currentURL.shortHost).font(.subheadline.weight(.medium)).lineLimit(1)
                    if !model.purpose.isEmpty {
                        Text(model.purpose).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .combine)
                Text(started, style: .timer).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    .frame(width: 44).accessibilityLabel("Time in this session")
                Menu("More", systemImage: "ellipsis.circle") {
                    Button("Reload", systemImage: "arrow.clockwise") { model.reload() }
                    Button("Copy Link", systemImage: "doc.on.doc") { UIPasteboard.general.url = model.currentURL }
                }
                .disabled(isOffTask)
            }
            .labelStyle(.iconOnly)
            .padding(.horizontal)
            .frame(minHeight: 44)
            if let notice = model.notice {
                Text(notice).font(.caption).foregroundStyle(.secondary)
            }
            ProgressView(value: model.progress).opacity(model.progress < 1 && model.phase == .browsing ? 1 : 0)
        }
        .background(.bar)
    }

    private var checking: some View {
        VStack(spacing: 12) {
            ProgressView()
            Text("Checking this page…").foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background()
    }

    /// Deliberately has no "proceed anyway".
    private func blocked(_ url: URL, _ result: PageResult) -> some View {
        ContentUnavailableView {
            Label(
                result.restricted ? "Off task" : result.source == "error" ? "Couldn't open this page" : "Page blocked",
                systemImage: result.source == "error" ? "wifi.exclamationmark" : "hand.raised"
            )
        } description: {
            Text(result.reason)
            if result.restricted, !model.purpose.isEmpty { Text("This session was for: \(model.purpose)") }
        } actions: {
            if result.source == "error" {
                Button("Try Again") { model.retry(url) }.buttonStyle(.borderedProminent)
            } else if !result.restricted, model.canReturn {
                Button("Back") { model.goBack() }.buttonStyle(.borderedProminent)
            }
            Button(result.restricted ? "Close Browser" : "Close") { dismiss() }
            if result.canAppeal { Button("This Is a Mistake") { appealing = url } }
        }
        .background()
    }
}

private struct WebViewContainer: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_: WKWebView, context: Context) {}
}

extension URL: @retroactive Identifiable {
    public var id: String { absoluteString }
}

/// One explanation, one second look.
private struct AppealView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let url: URL
    let purpose: String
    let onAllowed: () -> Void
    @State private var why = ""
    @State private var busy = false
    @State private var refusal: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("What do you need it for?", text: $why, axis: .vertical).lineLimit(2...5)
                } header: {
                    Text(url.shortHost)
                } footer: {
                    Text(refusal ?? "You get one second look per page. If it's allowed, it stays open to you for a day.")
                }
            }
            .navigationTitle("Second look")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button("Ask", action: ask).disabled(why.isBlank || refusal != nil)
                    }
                }
            }
        }
        .presentationDetents([.medium])
    }

    private func ask() {
        busy = true
        Task {
            let result = await app.appeal(url, purpose: purpose, why: why)
            busy = false
            if result.allow {
                dismiss()
                onAllowed()
            } else {
                refusal = result.reason
            }
        }
    }
}

extension String {
    var isBlank: Bool { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}
