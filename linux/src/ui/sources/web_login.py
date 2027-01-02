"""Optional, isolated WebKitGTK 6 login window. No JavaScript message bridge."""
import json
import sys
from urllib.parse import urlsplit

import gi

gi.require_version("Adw", "1")
gi.require_version("WebKit", "6.0")
from gi.repository import Adw, Gio, GLib, Gtk, WebKit


def origin(uri):
    try:
        parts = urlsplit(uri or "")
        if (parts.scheme != "https" or not parts.hostname or parts.username is not None
                or parts.password is not None or "\\" in parts.netloc):
            return None
        return parts.hostname, parts.port or 443
    except ValueError:
        return None


def login(app, address):
    trusted = origin(address)
    if not trusted:
        return
    session = WebKit.NetworkSession.new_ephemeral()
    session.set_persistent_credential_storage_enabled(False)
    session.connect("download-started", lambda _, download: download.cancel())
    view = WebKit.WebView(network_session=session)
    view.connect("permission-request", lambda _, request: (request.deny(), True)[1])
    win = Adw.ApplicationWindow(application=app, title="ReVenera 网页登录",
                                default_width=640, default_height=760)
    toolbar = Adw.ToolbarView()
    bar = Adw.HeaderBar()
    title = Adw.WindowTitle.new("网页登录", "")
    bar.set_title_widget(title)
    finish = Gtk.Button(label="完成登录", sensitive=False)
    finish.add_css_class("suggested-action")
    bar.pack_end(finish)
    toolbar.add_top_bar(bar)
    hint = Gtk.Label(label="确认后仅将登录站点的 Cookie 和本地存储交给此漫画源。",
                     wrap=True, margin_top=8, margin_bottom=8, margin_start=12, margin_end=12)
    toolbar.add_top_bar(hint)
    toolbar.set_content(view)
    win.set_content(toolbar)

    # A same-address reload still replaces both cookies and local storage.
    # Never complete a confirmation using pieces of two different documents.
    document = object()

    def ready(uri):
        secure, _, errors = view.get_tls_info()
        return (secure and not errors and not view.is_loading() and uri == view.get_uri()
                and origin(uri) == trusted)

    def changed(*_):
        nonlocal document
        document = object()
        uri = view.get_uri()
        title.set_subtitle(urlsplit(uri).netloc if origin(uri) else "")
        finish.set_sensitive(ready(uri))

    def policy(_, decision, kind):
        if kind == WebKit.PolicyDecisionType.NEW_WINDOW_ACTION or (
            kind == WebKit.PolicyDecisionType.NAVIGATION_ACTION
            and not origin(decision.get_navigation_action().get_request().get_uri())
        ):
            decision.ignore()
            return True
        return False

    def failure():
        hint.set_label("无法读取本站的登录信息，请登录后重试。")
        changed()

    def got_cookies(manager, result, captured):
        original, data = captured
        if original is not document or not ready(data["url"]):
            return
        try:
            cookies = manager.get_cookies_finish(result)
            data["cookies"] = "; ".join(f"{c.get_name()}={c.get_value()}" for c in cookies)
            data["title"] = view.get_title() or ""
            output = json.dumps(data, ensure_ascii=False)
            if len(output.encode()) > 1024 * 1024:
                return failure()
            print(output, flush=True)
            app.quit()
        except GLib.Error:
            failure()

    def got_storage(_, result, captured):
        original, uri = captured
        if original is not document or not ready(uri):
            return
        try:
            data = json.loads(view.evaluate_javascript_finish(result).to_string())
            if data["url"] != uri:
                return failure()
            session.get_cookie_manager().get_cookies(uri, None, got_cookies, (original, data))
        except (GLib.Error, ValueError, KeyError, TypeError):
            failure()

    def confirm(_):
        uri = view.get_uri()
        if ready(uri):
            finish.set_sensitive(False)
            view.evaluate_javascript(
                "JSON.stringify({url: location.href, storage: {...localStorage}})",
                -1, "revenera-login", None, None, got_storage, (document, uri))

    view.connect("decide-policy", policy)
    view.connect("notify::uri", changed)
    view.connect("notify::is-loading", changed)
    finish.connect("clicked", confirm)
    view.load_uri(address)
    win.present()


if __name__ == "__main__":
    application = Adw.Application(flags=Gio.ApplicationFlags.NON_UNIQUE)
    application.connect("activate", login, sys.stdin.read())
    sys.exit(application.run([]))
