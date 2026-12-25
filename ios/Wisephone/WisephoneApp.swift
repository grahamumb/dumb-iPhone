import SwiftUI

@main
struct WisephoneApp: App {
    @State private var model: AppModel
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // Only Xcode can pass launch arguments, so this can't be reached from the phone.
        if ProcessInfo.processInfo.arguments.contains("-resetConnection") { Connection.reset() }
        _model = State(initialValue: AppModel())
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if model.connection == nil { ConnectView() } else { MainView() }
            }
            .environment(model)
            .onOpenURL { model.handle(incoming: $0) }
            .onChange(of: scenePhase, initial: true) {
                if scenePhase == .active { Task { await model.refresh() } }
            }
        }
    }
}

private struct MainView: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var app = app
        TabView {
            Tab("Search", systemImage: "magnifyingglass") { SearchView() }
            Tab("Apps", systemImage: "square.grid.2x2") { AppsView() }
                .badge(app.status?.requests.count(where: \.needsYou) ?? 0)
            Tab("Settings", systemImage: "gearshape") { SettingsView() }
        }
        .fullScreenCover(item: $app.browser, onDismiss: { Task { await app.refresh() } }) {
            BrowserView(session: $0, app: app)
        }
        .sheet(item: $app.needsPurpose, onDismiss: app.sheetDismissed) { PurposeView(url: $0) }
        .alert("Something went wrong", isPresented: .constant(app.error != nil && app.browser == nil), presenting: app.error) { _ in
            Button("OK") { app.error = nil }
        } message: {
            Text($0)
        }
    }
}

/// Feed sites are judged against a purpose, so ask for one instead of blocking for want of it.
private struct PurposeView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    let url: URL
    @State private var purpose = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("For example: fix a dripping tap", text: $purpose).onSubmit(go)
                } footer: {
                    Text("Only pages that serve this will open.")
                }
            }
            .navigationTitle("What do you need on \(url.shortHost)?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Never Mind") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Open", action: go).disabled(purpose.isBlank) }
            }
        }
        .presentationDetents([.medium])
    }

    private func go() {
        guard !purpose.isBlank else { return }
        app.openAfterDismissal(url, purpose: purpose)
        dismiss()
    }
}

private struct ConnectView: View {
    @Environment(AppModel.self) private var app
    @State private var server = ""
    @State private var token = ""
    @State private var busy = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("https://wisephone.example.workers.dev", text: $server)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("Phone token", text: $token)
                } header: {
                    Text("Your server")
                } footer: {
                    Text(problem ?? "This is set once. Changing it later takes the Mac.")
                        .foregroundStyle(problem == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.red))
                }
                Button {
                    connect()
                } label: {
                    if busy { ProgressView() } else { Text("Connect") }
                }
                .disabled(busy || server.isBlank || token.isBlank)
            }
            .navigationTitle("Set up Wisephone")
        }
    }

    private func connect() {
        busy = true
        Task {
            do { try await app.connect(server: server, token: token) } catch { problem = error.localizedDescription }
            busy = false
        }
    }
}
