// Public, read-only latest issue. xkcd does not publish a ranking API.
class Xkcd extends ComicSource {
    key = "xkcd"
    name = "xkcd"
    version = "1.0.0"
    search = {
        load: async () => {
            const result = await Network.get("https://xkcd.com/info.0.json")
            if (result.status !== 200) throw new Error()
            const issue = JSON.parse(result.body)
            if (!Number.isInteger(issue.num) || !issue.title) throw new Error()
            return { comics: [{ id: String(issue.num), title: issue.title }], maxPage: 1 }
        }
    }
}
