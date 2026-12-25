import SwiftUI
import WebKit

/// The filtered browser. Nothing is shown or played until the server has allowed its address.
///
/// Addresses change in two ways and both are checked:
/// - page loads, redirects, forms and pop-ups go through `decidePolicyFor`;
/// - single-page apps like YouTube rewrite the address without loading anything, which only shows up as a
///   change to `webView.url`. Missing that once let one approved video open all of YouTube.
@Observable
final class BrowserModel: NSObject {
    enum Phase: Equatable {
        case browsing
        case checking
        case blocked(URL, PageResult)
    }

    struct Dialog {
        var message: String
        var isQuestion: Bool
        var answer: (Bool) -> Void
    }

    typealias Checker = (URL, String) async -> PageResult

    let webView: WKWebView
    let purpose: String
    private(set) var phase = Phase.checking
    private(set) var currentURL: URL
    private(set) var progress = 0.0
    private(set) var canGoBack = false
    private(set) var notice: String?
    var dialog: Dialog?

    @ObservationIgnored private let check: Checker
    /// Addresses allowed during this session, without their fragments.
    @ObservationIgnored private var approved: Set<String> = []
    /// The page checked most recently, so a slow answer about an older page can't uncover a newer one.
    @ObservationIgnored private var latestCheck = ""
    /// Checks still running. A redirect is noticed twice (as a load and as an address change) but asked once.
    @ObservationIgnored private var running: [String: Task<PageResult, Never>] = [:]
    @ObservationIgnored private var observers: [NSKeyValueObservation] = []

    /// Sites that may not appear inside other pages. Video players are fine: they show one video.
    @ObservationIgnored private let restrictedDomains: [String]

    init(url: URL, purpose: String, restrictedDomains: [String], check: @escaping Checker) {
        self.purpose = purpose
        self.check = check
        self.restrictedDomains = restrictedDomains
        currentURL = url

        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.allowsPictureInPictureMediaPlayback = false  // a floating video would outlive the block screen
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.dataDetectorTypes = []
        config.userContentController.addUserScript(Self.quietYouTube)
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()

        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.allowsLinkPreview = false  // its menu offers ways out of the app
        observers = [
            webView.observe(\.url) { [weak self] _, _ in MainActor.assumeIsolated { self?.addressChanged() } },
            webView.observe(\.isLoading) { [weak self] _, _ in MainActor.assumeIsolated { self?.loadingChanged() } },
            webView.observe(\.estimatedProgress) { [weak self] view, _ in
                MainActor.assumeIsolated { self?.progress = view.estimatedProgress }
            },
            webView.observe(\.canGoBack) { [weak self] view, _ in
                MainActor.assumeIsolated { self?.canGoBack = view.canGoBack }
            },
        ]
        webView.load(URLRequest(url: url))
    }

    // MARK: Controls

    /// Whether Back has an allowed page to show.
    var canReturn: Bool { isBlockedBeforeLoading || canGoBack }

    /// A blocked link never loaded, so the allowed page it was on is still there under the block screen.
    private var isBlockedBeforeLoading: Bool {
        guard case .blocked = phase, let url = webView.url else { return false }
        return isApproved(url)
    }

    func goBack() {
        if isBlockedBeforeLoading {
            uncover()
        } else if webView.canGoBack {
            cover()  // stays up until the earlier page is back, so a blocked one never flashes past
            webView.goBack()
        }
    }

    /// Ask again after a failed check. The page still has to be allowed.
    func retry(_ url: URL) {
        phase = .checking
        webView.load(URLRequest(url: url))
    }

    /// A successful appeal: the server has already recorded that this page is allowed.
    func openAppealed(_ url: URL) {
        approved.insert(Self.key(url))
        retry(url)
    }

    func reload() { webView.reload() }

    func close() {
        observers = []
        webView.stopLoading()
        webView.setAllMediaPlaybackSuspended(true)
        dialog?.answer(false)
        dialog = nil
    }

    // MARK: Checking

    private static func key(_ url: URL) -> String {
        String(url.absoluteString.prefix { $0 != "#" })
    }

    private func isApproved(_ url: URL) -> Bool { approved.contains(Self.key(url)) }

    /// Cover the page, ask the server, and uncover only if this is still the latest question and it was allowed.
    private func verify(_ url: URL) async -> Bool {
        if isApproved(url) { return true }
        cover()
        let key = Self.key(url)
        latestCheck = key
        let task = running[key] ?? Task { await check(url, purpose) }
        running[key] = task
        let result = await task.value
        running[key] = nil
        if result.allow { approved.insert(key) }
        guard key == latestCheck else { return false }
        if !result.allow {
            phase = .blocked(url, result)
            webView.stopLoading()
        }
        return result.allow
    }

    private func addressChanged() {
        guard let url = webView.url, url.isWeb else { return }
        currentURL = url
        if isApproved(url) {
            // Back on a page that was already allowed. A newer block stays up until its own button is used.
            if case .checking = phase, !webView.isLoading { uncover() }
            return
        }
        Task { if await verify(url) { uncover() } }
    }

    /// Going back within a single-page app changes the address while "loading", then just stops loading.
    private func loadingChanged() {
        if phase == .checking, !webView.isLoading, running.isEmpty { uncoverIfApproved() }
    }

    private func cover() {
        phase = .checking
        webView.setAllMediaPlaybackSuspended(true)
    }

    private func uncover() {
        phase = .browsing
        webView.setAllMediaPlaybackSuspended(false)
    }

    func allowsFrame(_ url: URL) -> Bool {
        guard url.isWeb else { return ["about", "data", "blob"].contains(url.scheme) }
        guard url.matches(anyOf: restrictedDomains) else { return true }
        return url.path().hasPrefix("/embed/") || url.host() == "player.vimeo.com"
    }

    /// Hides recommendations, Shorts and comments around a video. Only a tidy-up: if YouTube renames
    /// things they reappear, but tapping one is still checked.
    private static let quietYouTube = WKUserScript(
        source: """
            if (/(^|\\.)youtube\\.com$/.test(location.hostname)) {
              const style = document.createElement('style');
              style.textContent = `ytm-reel-shelf-renderer, ytm-shorts-lockup-view-model, ytm-pivot-bar-renderer,
                ytm-item-section-renderer[section-identifier="related-items"], ytm-comments-entry-point-header-renderer,
                ytm-comment-section-renderer, ytd-reel-shelf-renderer, #related, #comments,
                .ytp-endscreen-content, .ytp-ce-element { display: none !important }`;
              document.documentElement.append(style);
            }
            """,
        injectionTime: .atDocumentStart, forMainFrameOnly: false
    )
}

extension BrowserModel: WKNavigationDelegate {
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard let url = action.request.url else { return .cancel }
        guard let frame = action.targetFrame else { return .allow }  // a pop-up: createWebViewWith handles it
        guard frame.isMainFrame else { return allowsFrame(url) ? .allow : .cancel }
        guard url.isWeb else {
            if url.scheme == "about" { return .allow }
            // tel:, mailto:, itms-apps: and app schemes would leave the browser.
            notice = "That link opens another app, so it was stopped."
            return .cancel
        }
        guard await verify(url) else { return .cancel }
        if action.navigationType == .linkActivated {
            // Following a tapped link can hand it to another installed app. Loading it ourselves can't.
            webView.load(action.request)
            return .cancel
        }
        return .allow
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        if response.canShowMIMEType { return .allow }
        if response.isForMainFrame {
            notice = "Downloads are turned off."
            uncover()
        }
        return .cancel
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation?) {
        notice = nil
        uncoverIfApproved()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation?) {
        if phase == .checking { uncoverIfApproved() }
    }

    fileprivate func uncoverIfApproved() {
        if let url = webView.url, isApproved(url) || url.scheme == "about" { uncover() }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation?, withError error: any Error) {
        // Our own cancellations also land here: they are not failures to show.
        let code = (error as NSError).code
        guard code != NSURLErrorCancelled, (error as NSError).domain != "WebKitErrorDomain" else { return }
        phase = .blocked(currentURL, .failure(error.localizedDescription))
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }
}

extension BrowserModel: WKUIDelegate {
    /// target=_blank and window.open load in this same filtered view.
    func webView(
        _ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
        for action: WKNavigationAction, windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        if let url = action.request.url, url.isWeb { webView.load(action.request) }
        return nil
    }

    func webView(_ webView: WKWebView, contextMenuConfigurationFor element: WKContextMenuElementInfo) async -> UIContextMenuConfiguration? {
        nil
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo) async {
        _ = await ask(message, isQuestion: false)
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo) async
        -> Bool
    {
        await ask(message, isQuestion: true)
    }

    private func ask(_ message: String, isQuestion: Bool) async -> Bool {
        guard dialog == nil else { return false }
        return await withCheckedContinuation { continuation in
            dialog = Dialog(message: message, isQuestion: isQuestion) { [weak self] in
                self?.dialog = nil
                continuation.resume(returning: $0)
            }
        }
    }
}
