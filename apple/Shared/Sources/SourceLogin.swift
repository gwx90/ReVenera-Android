import SwiftUI
import WebKit

/// The window owns the fields. Never submit an old form to a replacement
/// source or carry a web session across accounts.
struct SourceLogin: View {
    let key: String
    @ObservedObject private var store = SourceStore.shared
    @StateObject private var job = SourceJob()
    @Environment(\.dismiss) private var dismiss
    @State private var original: ManagedSource?
    @State private var username = ""
    @State private var password = ""
    @State private var cookies = [String]()
    @State private var web = false

    var body: some View {
        Form {
            if let source = original, source.enabled, source == store.state?.item(key) {
                Section {
                    Text(source.name).font(ReadingFont.title)
                    if source.origins.count > 1 {
                        DisclosureGroup("允许访问的网站") {
                            ForEach(source.origins, id: \.self) { Text($0).textSelection(.enabled) }
                        }
                    } else if let site = source.origins.first {
                        Text(site).font(ReadingFont.metadata).foregroundStyle(.secondary)
                    }
                    if store.state?.persistent != true {
                        Label("钥匙串不可用，退出应用后需重新登录。", systemImage: "key")
                    }
                    if let url = URL(string: source.register), source.approved(url) {
                        Link("注册账号", destination: url)
                    }
                }
                if source.login {
                    Section("账号登录") {
                        TextField("账号", text: $username).autocorrectionDisabled()
                            #if os(iOS)
                            .textInputAutocapitalization(.never).textContentType(.username)
                            #endif
                            .accessibilityIdentifier("source.username")
                        SecureField("密码", text: $password)
                            .accessibilityIdentifier("source.password")
                        Button("登录") {
                            submit(SourceRequest(op: "login", key: key, scriptDigest: source.scriptDigest,
                                                 username: username, password: password, sessionId: source.sessionId))
                        }
                        .disabled(username.isEmpty || password.isEmpty)
                        .accessibilityIdentifier("source.submit")
                    }
                }
                if !source.website.isEmpty {
                    Section("网页登录") {
                        if let url = URL(string: source.website), source.approved(url) {
                            Text(url.host ?? source.name)
                            Button("打开独立登录窗口") { web = true }
                        } else {
                            Text(SourceFailure("invalid_origin").message)
                        }
                    }
                }
                if !source.cookies.isEmpty {
                    Section("Cookie 登录") {
                        ForEach(source.cookies.indices, id: \.self) { index in
                            SecureField(source.cookies[index], text: $cookies[index])
                        }
                        Button("使用 Cookie 登录") {
                            submit(SourceRequest(op: "cookies", key: key, scriptDigest: source.scriptDigest,
                                                 values: cookies, sessionId: source.sessionId))
                        }.disabled(cookies.contains(""))
                    }
                }
                SourceActivity(job: job)
            } else {
                Text(SourceFailure("stale").message)
            }
        }
        .formStyle(.grouped)
        .disabled(job.busy)
        .onAppear {
            if original == nil, let source = store.state?.item(key) {
                original = source
                cookies = source.cookies.map { _ in "" }
            }
        }
        .onChange(of: store.state?.item(key)) { value in
            if value != original { web = false }
        }
        .onDisappear(perform: job.stop)
        .navigationDestination(isPresented: $web) {
            if let source = original, source == store.state?.item(key) {
                WebLogin(source: source) { dismiss() }.navigationTitle(source.name)
            }
        }
    }

    private func submit(_ request: SourceRequest) {
        job.change(request) { dismiss() }
    }
}

private struct WebLogin: View {
    let source: ManagedSource
    let done: () -> Void
    @StateObject private var session: LoginBrowser
    @StateObject private var job = SourceJob()
    @State private var confirming: LoginBrowser.Page?

    init(source: ManagedSource, done: @escaping () -> Void) {
        self.source = source
        self.done = done
        _session = StateObject(wrappedValue: LoginBrowser(source: source))
    }

    var body: some View {
        VStack(spacing: Space.related) {
            if let page = session.finished {
                Text(page.url.host ?? "").font(ReadingFont.metadata).textSelection(.enabled)
            }
            LoginPage(browser: session.browser)
            if let issue = session.issue {
                Text(issue.message)
                Button("重试", action: session.load)
            } else {
                SourceActivity(job: job)
                if let page = session.finished, !source.allowsLoginCapture(page.url) {
                    Text("请在登录后返回原网站再继续。").font(ReadingFont.metadata)
                }
                Button("已登录，继续") { confirming = session.finished }
                    .disabled(job.busy || !source.allowsLoginCapture(session.finished?.url))
            }
        }
        .padding(.vertical, Space.related)
        .onAppear(perform: session.load)
        .onDisappear { job.stop(); session.browser.stopLoading() }
        .confirmationDialog("允许将当前网站的 Cookie 和本地存储交给「\(source.name)」验证登录？",
                            isPresented: Binding(get: { confirming != nil }, set: { if !$0 { confirming = nil } }),
                            titleVisibility: .visible, presenting: confirming) { page in
            Button("允许") {
                job.start({
                    let request = try await session.capture(page)
                    try Task.checkCancellation()
                    guard SourceStore.shared.state?.item(source.key) == source else { throw SourceFailure("stale") }
                    return try await SourceStore.shared.perform(request) as SourceState
                }) { _ in done() }
            }
        } message: { page in
            Text(page.url.host ?? "")
        }
    }
}

@MainActor
private final class LoginBrowser: NSObject, ObservableObject, WKNavigationDelegate {
    let browser: WKWebView
    private let source: ManagedSource
    // Reloading the very same URL still invalidates an earlier confirmation.
    struct Page: Equatable {
        let url: URL
        let id = UUID()
    }
    @Published private(set) var finished: Page?
    @Published private(set) var issue: SourceFailure?

    init(source: ManagedSource) {
        self.source = source
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        browser = WKWebView(frame: .zero, configuration: configuration)
        super.init()
        browser.navigationDelegate = self
    }

    func load() {
        guard let url = URL(string: source.website), source.approved(url) else {
            issue = SourceFailure("invalid_origin")
            return
        }
        issue = nil
        browser.load(URLRequest(url: url))
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        if action.targetFrame?.isMainFrame == false { return .allow }
        guard action.targetFrame != nil, source.approved(action.request.url) else {
            issue = SourceFailure("invalid_origin")
            return .cancel
        }
        finished = nil
        issue = nil
        return .allow
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        if response.isForMainFrame && !source.approved(response.response.url) {
            issue = SourceFailure("invalid_origin")
            return .cancel
        }
        return .allow
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if let url = webView.url, source.approved(url) { finished = Page(url: url) }
        else { issue = SourceFailure("invalid_origin") }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        issue = SourceFailure("offline")
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { issue = SourceFailure("offline") }
    }

    func capture(_ page: Page) async throws -> SourceRequest {
        let expected = page.url
        guard source.allowsLoginCapture(expected), page == finished, expected == browser.url,
              !browser.isLoading, issue == nil else {
            throw SourceFailure("invalid_origin")
        }
        // No script supplied by the source runs in the privileged content world.
        // Read location and localStorage in one round trip, then check again
        // after accessing WebKit's isolated cookie store.
        let expression = """
        (() => {
          let storage = {};
          try { storage = Object.fromEntries(Object.entries(window.localStorage)); } catch {}
          return { href: location.href, title: document.title, storage };
        })()
        """
        let reply = try await browser.evaluateJavaScript(expression, in: nil, contentWorld: .defaultClient)
        let cookies: [HTTPCookie] = await withCheckedContinuation { continuation in
            browser.configuration.websiteDataStore.httpCookieStore.getAllCookies {
                continuation.resume(returning: $0)
            }
        }
        guard page == finished, expected == browser.url, !browser.isLoading, issue == nil,
              let object = reply as? [String: Any], let location = object["href"] as? String,
              URL(string: location) == expected,
              let storage = object["storage"] as? [String: String] else { throw SourceFailure("invalid_origin") }
        return SourceRequest(op: "web", key: source.key, scriptDigest: source.scriptDigest, url: location,
                             cookies: WebsiteScope.header(for: expected, cookies: cookies),
                             title: object["title"] as? String ?? "", storage: storage, sessionId: source.sessionId)
    }
}

#if os(macOS)
private struct LoginPage: NSViewRepresentable {
    let browser: WKWebView
    func makeNSView(context: Context) -> WKWebView { browser }
    func updateNSView(_ nsView: WKWebView, context: Context) {}
}
#else
private struct LoginPage: UIViewRepresentable {
    let browser: WKWebView
    func makeUIView(context: Context) -> WKWebView { browser }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
#endif
