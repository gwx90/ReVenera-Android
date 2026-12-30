// Small follow-only host. Credentials are attached by the parent, never returned to JS.
const APP = Object.freeze({locale: "zh_CN"})
class ComicSource {
    loadSetting(key) { return this.settings?.[key]?.default ?? null }
    loadData() { return null }
}
class ComicDetails {
    constructor(details) { Object.assign(this, details) }
}
class HtmlElement {
    constructor(index) { this.index = index }
    get text() { return nodeText(this.index) }
    get attributes() { return JSON.parse(attributes(this.index)) }
    querySelectorAll(query) {
        return JSON.parse(selectHTML(this.index, query, false)).map(i => new HtmlElement(i))
    }
    querySelector(query) {
        const [i] = JSON.parse(selectHTML(this.index, query, true))
        return i == null ? null : new HtmlElement(i)
    }
}
class HtmlDocument extends HtmlElement {
    constructor(body) { super(parseHTML(body)) }
}
async function request(method, url, headers = {}, data) {
    const body = data == null ? "" : typeof data === "string" ? data : JSON.stringify(data)
    return JSON.parse(bridgeRequest(JSON.stringify({method, url, headers, body})))
}
const Network = {
    get: (url, headers) => request("GET", url, headers),
    post: (url, headers, data) => request("POST", url, headers, data),
}
async function fetch(url, options = {}) {
    const {status, body} = await request(options.method || "GET", url, options.headers, options.body)
    return {status, ok: status >= 200 && status < 300, text: async () => body, json: async () => JSON.parse(body)}
}
async function checkSource(key, version, id) {
    const source = globalThis.__source
    if (source.key !== key || source.version !== version) throw Error("script identity")
    const info = await source.comic.loadInfo(id)
    if (key === "manga_dex") {
        if (!/^\d{4}-\d{2}-\d{2}\|[^|]+\|[^|]+$/.test(info.updateTime)) throw Error("missing chapter")
        return info.updateTime
    }
    const chapters = info.chapters
    if (chapters instanceof Map && chapters.size) {
        const [last, title] = Array.from(chapters).at(-1)
        // Baozi supplies positional keys. The last label disambiguates equal-length windows.
        if (key === "baozi") return JSON.stringify([chapters.size, last, title])
        if (!(title instanceof Map)) return JSON.stringify([chapters.size, last])
    }
    if (key === "baozi" || key === "Komiic") throw Error("missing chapters")
    if (typeof info.updateTime === "string" && info.updateTime.trim()) return info.updateTime.trim()
    throw Error("missing marker")
}
