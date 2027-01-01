// The host supplies the configured base URL and HTTP Basic header as data.
class Komga extends ComicSource {
    key = "komga"
    name = "Komga"
    version = "1.0.0"
    request = async (path, method = "GET", body = null) => {
        const auth = this.loadData("auth")
        if (!auth) throw new Error("Login required")
        const reply = await Network.sendRequest(method, this.loadData("server") + path,
            {Authorization: auth, "Content-Type": "application/json"}, body)
        if (reply.status === 403) throw new Error("Login required")
        if (reply.status !== 200) throw new Error()
        return JSON.parse(reply.body)
    }
    account = {
        login: async () => Boolean((await this.request("/api/v2/users/me")).id),
        logout: () => this.deleteData("auth")
    }
    search = {
        load: async () => {
            const page = await this.request("/api/v1/series/list?size=10", "POST", "{}")
            return { comics: page.content.map(s => ({id: s.id, title: s.name})), maxPage: page.totalPages }
        }
    }
}
