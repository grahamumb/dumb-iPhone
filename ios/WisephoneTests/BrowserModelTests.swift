import Foundation
import Network
import Testing
import WebKit
@testable import Wisephone

/// A tiny web server, so these tests exercise the real web engine with real loads and redirects.
nonisolated final class TestSite: @unchecked Sendable {
    private let listener = try! NWListener(using: .tcp, on: .any)
    var pages: [String: String] = [:]
    var redirects: [String: String] = [:]

    func start() async -> URL {
        listener.newConnectionHandler = { [self] connection in
            connection.start(queue: .global())
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, _, _ in
                let path = String(decoding: data ?? Data(), as: UTF8.self).split(separator: " ").dropFirst().first.map(String.init) ?? "/"
                let head = self.redirects[path].map { "302 Found\r\nLocation: \($0)" } ?? "200 OK\r\nContent-Type: text/html"
                let body = "<body>\(self.pages[path] ?? path)</body>"
                let reply = "HTTP/1.1 \(head)\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                connection.send(content: Data(reply.utf8), completion: .contentProcessed { _ in connection.cancel() })
            }
        }
        await withCheckedContinuation { ready in
            listener.stateUpdateHandler = { if case .ready = $0 { ready.resume() } }
            listener.start(queue: .global())
        }
        return URL(string: "http://localhost:\(listener.port!.rawValue)")!
    }

    deinit { listener.cancel() }
}

@Suite(.serialized)
@MainActor
struct BrowserModelTests {
    let site = TestSite()

    /// Blocks any path containing "bad" (and "feed" as off task), and records every check.
    final class Checks { var paths: [String] = [] }
    let checks = Checks()

    func open(_ path: String, delay: Duration = .zero) async -> BrowserModel {
        let base = await site.start()
        return BrowserModel(url: base.appending(path: path), purpose: "test", restrictedDomains: ["feeds.example"]) { [checks] url, _ in
            checks.paths.append(url.path())
            try? await Task.sleep(for: delay)
            let off = url.path().contains("feed")
            return PageResult(allow: !off && !url.path().contains("bad"), reason: "", source: "claude", restricted: off, canAppeal: false)
        }
    }

    func wait(_ what: String, until condition: () async -> Bool) async {
        for _ in 0..<100 {
            if await condition() { return }
            try? await Task.sleep(for: .milliseconds(50))
        }
        Issue.record("Timed out waiting for \(what)")
    }

    func isBlocked(_ model: BrowserModel, _ path: String) -> Bool {
        if case let .blocked(url, _) = model.phase { url.path() == path } else { false }
    }

    func tap(_ model: BrowserModel, _ id: String) async {
        _ = try? await model.webView.evaluateJavaScript("document.getElementById('\(id)').click(); 0")
    }

    @Test func allowedPageOpensAfterOneCheck() async {
        let model = await open("/ok")
        #expect(model.phase == .checking)
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        #expect(checks.paths == ["/ok"])
    }

    @Test func blockedPageNeverLoads() async {
        let model = await open("/bad")
        await wait("the block") { isBlocked(model, "/bad") }
        #expect(model.webView.url == nil || model.webView.backForwardList.currentItem == nil)
    }

    @Test func linkToABlockedPageIsBlockedAndBackReturns() async {
        site.pages["/ok"] = "<a id=a href='/bad'>x</a>"
        let model = await open("/ok")
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the block") { isBlocked(model, "/bad") }
        #expect(model.canReturn)
        model.goBack()
        #expect(model.phase == .browsing)
        #expect(model.webView.url?.path() == "/ok")
    }

    @Test func redirectToABlockedPageIsBlocked() async {
        site.redirects["/ok"] = "/bad"
        let model = await open("/ok")
        await wait("the block") { isBlocked(model, "/bad") }
        #expect(checks.paths == ["/ok", "/bad"])
    }

    @Test func redirectToAnAllowedPageOpens() async {
        site.redirects["/ok"] = "/next"
        let model = await open("/ok", delay: .milliseconds(200))
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        #expect(model.webView.url?.path() == "/next")
        #expect(checks.paths == ["/ok", "/next"])
    }

    /// The YouTube bug: the address changes with JavaScript and no page load.
    @Test func inPageNavigationIsChecked() async {
        site.pages["/ok"] = "<a id=a onclick=\"history.pushState({}, '', '/feed')\">x</a>"
        let model = await open("/ok")
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the block") { isBlocked(model, "/feed") }
    }

    @Test func theCoverIsUpWhileAnInPageNavigationIsChecked() async {
        site.pages["/ok"] = "<a id=a onclick=\"history.pushState({}, '', '/next')\">x</a>"
        let model = await open("/ok", delay: .milliseconds(400))
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the cover") { model.phase == .checking }
        await wait("approval") { model.phase == .browsing }
    }

    @Test func returningToAnApprovedInPageAddressClearsTheCover() async {
        site.pages["/ok"] = "<a id=a onclick=\"history.pushState({}, '', '/next')\">x</a>"
        let model = await open("/ok")
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the second address") { model.phase == .browsing && model.currentURL.path() == "/next" }
        model.goBack()
        await wait("the first address") { model.phase == .browsing && model.currentURL.path() == "/ok" }
        #expect(checks.paths == ["/ok", "/next"])
    }

    @Test func newWindowsOpenInTheSameFilteredView() async {
        site.pages["/ok"] = "<a id=a target=_blank href='/bad'>x</a>"
        let model = await open("/ok")
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the block") { isBlocked(model, "/bad") }
    }

    @Test func linksToOtherAppsAreStopped() async {
        site.pages["/ok"] = "<a id=a href='tel:123'>x</a><a id=b href='itms-apps://x'>x</a>"
        let model = await open("/ok")
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        for id in ["a", "b"] {
            await tap(model, id)
            await wait("the notice") { model.notice != nil }
        }
        #expect(model.phase == .browsing)
        #expect(checks.paths == ["/ok"])
    }

    @Test func feedSitesCannotBeEmbeddedButVideoPlayersCan() {
        #expect(embed("https://feeds.example/home") == false)
        #expect(embed("https://feeds.example/embed/abc") == true)
    }

    /// Whether the browser lets a frame start loading the address.
    private func embed(_ address: String) -> Bool {
        let model = BrowserModel(url: URL(string: "about:blank")!, purpose: "", restrictedDomains: ["feeds.example"]) { _, _ in .failure("")
        }
        return model.allowsFrame(URL(string: address)!)
    }

    @Test func aSlowAnswerAboutAnOldPageCannotUncoverANewerBlock() async {
        site.pages["/ok"] =
            "<a id=a onclick=\"history.pushState({}, '', '/slow'); setTimeout(() => history.pushState({}, '', '/feed'), 50)\">x</a>"
        let base = await site.start()
        let model = BrowserModel(url: base.appending(path: "/ok"), purpose: "", restrictedDomains: []) { url, _ in
            if url.path() == "/slow" { try? await Task.sleep(for: .milliseconds(500)) }
            let off = url.path() == "/feed"
            return PageResult(allow: !off, reason: "", source: "claude", restricted: off, canAppeal: false)
        }
        await wait("the page") { model.phase == .browsing && !model.webView.isLoading }
        await tap(model, "a")
        await wait("the block") { isBlocked(model, "/feed") }
        try? await Task.sleep(for: .milliseconds(700))
        #expect(isBlocked(model, "/feed"))
    }
}

@MainActor
struct AppModelTests {
    @Test func onlySafeServerAddressesAreAccepted() {
        let token = String(repeating: "t", count: 40)
        #expect(Connection(server: "https://a.workers.dev", token: token) != nil)
        #expect(Connection(server: "http://localhost:8787", token: token) != nil)
        #expect(Connection(server: "http://a.example", token: token) == nil)
        #expect(Connection(server: "https://a.workers.dev", token: "short") == nil)
    }

    @Test func incomingLinksOpenOnlyWebPages() {
        let app = AppModel()
        app.handle(incoming: URL(string: "wisephone://open?url=file:///etc/hosts")!)
        #expect(app.browser == nil)
        app.handle(incoming: URL(string: "wisephone://open?url=https://example.com/a")!)
        #expect(app.browser?.url.absoluteString == "https://example.com/a")
    }

    @Test func domainsMatchWholeLabels() {
        #expect(URL(string: "https://m.youtube.com/x")!.matches(anyOf: ["youtube.com"]))
        #expect(!URL(string: "https://notyoutube.com")!.matches(anyOf: ["youtube.com"]))
    }
}
