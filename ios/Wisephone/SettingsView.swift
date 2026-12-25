import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @State private var message: String?

    var body: some View {
        NavigationStack {
            Group {
                if let status = app.status { form(status) } else { ProgressView() }
            }
            .navigationTitle("Settings")
            .refreshable { await app.refresh() }
            .alert(message ?? "", isPresented: .constant(message != nil)) { Button("OK") { message = nil } }
        }
    }

    private func form(_ status: ServerStatus) -> some View {
        let s = status.settings
        return Form {
            if !status.pending.isEmpty {
                Section {
                    ForEach(status.pending) { PendingRow(change: $0) }
                } header: {
                    Text("Waiting")
                } footer: {
                    Text("Anything that loosens a rule waits 24 hours, then needs your OK.")
                }
            }
            Section("Policies") {
                NavigationLink("Browsing") {
                    PolicyEditor(title: "Browsing policy", type: "browsingPolicy", text: s.browsingPolicy, submit: change)
                }
                NavigationLink("Apps") { PolicyEditor(title: "App policy", type: "appPolicy", text: s.appPolicy, submit: change) }
            }
            Section("Sites") {
                NavigationLink("Always allowed") {
                    DomainList(title: "Always allowed", kind: "allowlist", domains: s.allowlist, submit: change)
                }
                .badge(s.allowlist.count)
                NavigationLink("Always blocked") {
                    DomainList(title: "Always blocked", kind: "blocklist", domains: s.blocklist, submit: change)
                }
                .badge(s.blocklist.count)
            }
            Section {
                NumberRow(
                    title: "Feed-site pages a day", type: "dailyRestrictedPages", value: s.dailyRestrictedPages, range: 0...100,
                    submit: change)
                NumberRow(
                    title: "App cooldown (hours)", type: "cooldownHours", value: s.cooldownHours, range: 0...336, step: 12, submit: change)
                NumberRow(title: "Remember decisions (days)", type: "cacheDays", value: s.cacheDays, range: 1...60, submit: change)
            } header: {
                Text("Limits")
            } footer: {
                Text("\(status.restrictedPagesToday) feed-site pages opened in the last day.")
            }
            Section {
                NavigationLink("Blocked pages") { BlockedList(entries: status.blocked) }.badge(status.blocked.count)
                Button("Clear History", role: .destructive) {
                    Task { let _: [String: Bool]? = await app.perform("history/clear", [:]) }
                }
            } header: {
                Text("History")
            } footer: {
                Text("Clearing hides it here. The reviewer still remembers past requests for 60 days.")
            }
            Section("About") {
                LabeledContent("Server", value: app.connection?.server.host() ?? "")
                LabeledContent("Phone lock", value: status.mdm == "manual" ? "Not connected" : "Connected")
                LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")
            }
        }
    }

    private func change(_ type: String, _ value: String) {
        Task {
            let reply: [String: String]? = await app.perform("settings/change", ["type": type, "value": value])
            switch reply?["outcome"] {
            case "queued": message = "That loosens a rule, so it's waiting 24 hours. Confirm it at the top of Settings."
            case "unchanged": message = "Nothing to change."
            default: break
            }
        }
    }
}

private typealias Submit = (_ type: String, _ value: String) -> Void

private struct PendingRow: View {
    @Environment(AppModel.self) private var app
    let change: ServerStatus.Pending

    var body: some View {
        let date = Date(ms: change.effectiveAt)
        VStack(alignment: .leading, spacing: 8) {
            Text(title).lineLimit(4)
            if date > .now {
                Text("Can be confirmed \(date.formatted(date: .abbreviated, time: .shortened))").font(.caption).foregroundStyle(.secondary)
            }
            HStack {
                if date <= .now { Button("Confirm") { act("confirm") } }
                Button("Cancel Change") { act("cancel") }
            }
            .buttonStyle(.bordered)
        }
    }

    private var title: String {
        switch change.type {
        case "browsingPolicy": "New browsing policy: \(change.value)"
        case "appPolicy": "New app policy: \(change.value)"
        case "allowlistAdd": "Always allow \(change.value)"
        case "blocklistRemove": "Unblock \(change.value)"
        case "cooldownHours": "Shorten the app cooldown to \(change.value) hours"
        case "cacheDays": "Remember decisions for \(change.value) days"
        default: "Raise feed-site pages to \(change.value) a day"
        }
    }

    private func act(_ action: String) {
        Task { let _: [String: Bool]? = await app.perform("settings/\(action)", ["id": change.id]) }
    }
}

private struct PolicyEditor: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let type: String
    @State var text: String
    let submit: Submit

    var body: some View {
        Form {
            Section {
                TextField(title, text: $text, axis: .vertical).lineLimit(6...20)
            } footer: {
                Text("Plain English. Any edit takes 24 hours, because wording can loosen things in ways that are hard to spot.")
            }
        }
        .navigationTitle(title)
        .toolbar {
            Button("Save") {
                submit(type, text); dismiss()
            }.disabled(text.isBlank)
        }
    }
}

private struct DomainList: View {
    let title: String
    let kind: String
    let domains: [String]
    let submit: Submit
    @State private var new = ""

    var body: some View {
        Form {
            Section {
                TextField("example.com", text: $new)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .onSubmit {
                        guard !new.isBlank else { return }
                        submit("\(kind)Add", new)
                        new = ""
                    }
            } footer: {
                Text(kind == "allowlist" ? "Adding waits 24 hours. Removing is instant." : "Adding is instant. Removing waits 24 hours.")
            }
            Section {
                ForEach(domains, id: \.self) { domain in
                    Text(domain).swipeActions { Button("Remove", role: .destructive) { submit("\(kind)Remove", domain) } }
                }
            }
        }
        .navigationTitle(title)
    }
}

private struct NumberRow: View {
    let title: String
    let type: String
    let value: Int
    let range: ClosedRange<Int>
    var step = 1
    let submit: Submit
    @State private var draft: Int?

    var body: some View {
        VStack(alignment: .leading) {
            Stepper(
                value: Binding {
                    draft ?? value
                } set: {
                    draft = $0
                }, in: range, step: step
            ) {
                LabeledContent(title, value: "\(draft ?? value)")
            }
            if let draft, draft != value {
                Button("Save \(draft)") {
                    submit(type, "\(draft)"); self.draft = nil
                }.buttonStyle(.bordered)
            }
        }
    }
}

private struct BlockedList: View {
    let entries: [ServerStatus.Blocked]

    var body: some View {
        List(entries, id: \.self) { entry in
            VStack(alignment: .leading) {
                Text(URL(string: entry.subject)?.shortHost ?? entry.subject)
                Text(entry.detail).font(.caption).foregroundStyle(.secondary)
                Text(Date(ms: entry.at), format: .dateTime).font(.caption2).foregroundStyle(.tertiary)
            }
        }
        .navigationTitle("Blocked pages")
    }
}
