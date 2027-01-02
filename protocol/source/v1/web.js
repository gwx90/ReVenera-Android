// Offline website and cookie handoff. No server or real credentials.
class Sample extends ComicSource {
    key = "sample"
    name = "账号示例"
    version = "1.0.0"
    account = {
        loginWithCookies: { fields: ["token"], validate: v => v[0] === "accepted" },
        loginWithWebview: {
            url: "https://login.example.invalid/start",
            checkStatus: (url, title) => url.endsWith("/done") && title === "Done",
            onLoginSuccess: () => this.loadData("_localStorage").token === "accepted"
        }
    }
    categoryComics = { ranking: { load() { throw new Error("Login expired") } } }
}
