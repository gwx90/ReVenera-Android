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
    categoryComics = {
        ranking: {
            options: ["new-最近入库", "updated-最近更新"],
            load: async (period, page) => {
                if (period !== "new" && period !== "updated") throw new Error()
                const result = await this.request("/api/v1/series/" + period + "?page=" + (page - 1) + "&size=20")
                const series = Array.isArray(result) ? result : result.content
                return { comics: series.map(s => ({ id: s.id, title: s.name })), maxPage: result.totalPages ?? 1 }
            }
        }
    }
    search = {
        load: async () => {
            const page = await this.request("/api/v1/series/list?size=10", "POST", "{}")
            return { comics: page.content.map(s => ({id: s.id, title: s.name})), maxPage: page.totalPages }
        }
    }
}
