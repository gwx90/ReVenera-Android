// The public JSON interface supports latest and per-issue lookups, not
// full-text archive search. Only match text against the current issue.
class Xkcd extends ComicSource {
    key = "xkcd"
    name = "xkcd"
    version = "1.1.0"

    issue = async (id = "") => {
        if (id && !/^[1-9][0-9]{0,8}$/.test(id)) throw new Error()
        const path = id ? id + "/" : ""
        const result = await Network.get("https://xkcd.com/" + path + "info.0.json")
        if (result.status === 404) return null
        if (result.status !== 200) throw new Error()
        const issue = JSON.parse(result.body)
        if (!Number.isInteger(issue.num) || !issue.title || (id && id !== String(issue.num))) throw new Error()
        const date = [issue.year, issue.month, issue.day].filter(Boolean).join("-")
        return { id: String(issue.num), title: issue.title, subtitle: "#" + issue.num + "  " + date,
            author: "Randall Munroe", cover: issue.img, description: issue.alt || "" }
    }
    search = {
        load: async keyword => {
            const term = keyword.trim().replace(/^#/, "")
            const number = /^[1-9][0-9]{0,8}$/.test(term)
            const book = await this.issue(number ? term : "")
            const match = book && (number || !term ||
                (book.title + " " + book.description).toLowerCase().includes(term.toLowerCase()))
            return {comics: match ? [book] : [], maxPage: 1}
        }
    }
    explore = [{title: "最新一期", type: "multiPageComicList", load: () => this.search.load("")}]
    comic = {
        idMatch: "^[1-9][0-9]{0,8}$",
        link: {
            domains: ["xkcd.com", "www.xkcd.com"],
            linkToId: text => text.match(/^https?:\/\/(?:www\.)?xkcd\.com\/([1-9][0-9]{0,8})\/?(?:[?#].*)?$/i)?.[1]
        },
        loadInfo: id => this.issue(id),
        loadEp: async id => ({images: [(await this.issue(id)).cover]})
    }
}
