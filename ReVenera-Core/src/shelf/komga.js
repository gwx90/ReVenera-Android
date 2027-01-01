// The host supplies the configured base URL and HTTP Basic header as data.
class Komga extends ComicSource {
    key = "komga"
    name = "Komga"
    version = "1.1.0"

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
    segment = id => {
        if (!id || id === "." || id === "..") throw new Error()
        return encodeURIComponent(id)
    }
    series = s => ({
        id: String(s.id), title: s.metadata?.title || s.name,
        subtitle: s.metadata?.publisher || "", cover: "/api/v1/series/" + this.segment(s.id) + "/thumbnail",
        tags: [...(s.metadata?.genres || []), ...(s.metadata?.tags || [])]
    })
    page = result => ({
        comics: (Array.isArray(result) ? result : result.content).map(this.series),
        maxPage: result.totalPages ?? 1
    })
    order = [{label: "排序", options: ["title-按标题", "latest-最近更新", "added-最近添加"]}]
    list = async (keyword, library, options, page) => {
        const sort = options[0] === "latest" ? "lastModifiedDate,desc" :
            options[0] === "added" ? "createdDate,desc" : "metadata.titleSort,asc"
        const body = {}
        if (keyword.trim()) body.fullTextSearch = keyword.trim()
        if (library) body.condition = {libraryId: {operator: "is", value: library}}
        return this.page(await this.request("/api/v1/series/list?page=" + (page - 1) + "&size=20&sort=" + sort,
            "POST", JSON.stringify(body)))
    }
    explore = [{title: "全部系列", type: "multiPageComicList", load: page => this.list("", null, [], page)}]
    search = {
        optionList: this.order,
        load: (keyword, options, page) => this.list(keyword, null, options, page)
    }
    category = {title: "书库", parts: [{
        name: "书库", type: "dynamic",
        loader: async () => {
            if (!this.isLogged) return []
            const libraries = await this.request("/api/v1/libraries")
            return libraries.map(library => ({label: library.name,
                target: {page: "category", attributes: {category: library.name, param: library.id}}}))
        }
    }]}
    categoryComics = {
        optionList: this.order,
        load: (name, id, options, page) => this.list("", id, options, page),
        ranking: {
            options: ["new-最近入库", "updated-最近更新"],
            load: async (period, page) => {
                if (period !== "new" && period !== "updated") throw new Error()
                return this.page(await this.request("/api/v1/series/" + period + "?page=" + (page - 1) + "&size=20"))
            }
        }
    }
    image = path => {
        if (!path.startsWith("/api/v1/")) throw new Error()
        return {url: this.loadData("server") + path,
            headers: {Authorization: this.loadData("auth"), Accept: "image/jpeg, image/png, image/webp"}}
    }
    comic = {
        onThumbnailLoad: this.image,
        onImageLoad: this.image,
        loadInfo: async id => {
            const path = "/api/v1/series/" + this.segment(id)
            const series = await this.request(path)
            const result = await this.request(path + "/books?unpaged=true&media_status=READY&deleted=false")
            const books = Array.isArray(result) ? result : result.content
            const chapters = new Map()
            for (const book of books) {
                if (book.deleted || book.media?.pagesCount === 0) continue
                const number = book.metadata?.number
                const title = book.metadata?.title || book.name
                chapters.set(String(book.id), number ? number + " · " + title : title)
            }
            return {...this.series(series), chapters, author: series.booksMetadata?.authors?.map(a => a.name),
                description: series.metadata?.summary || series.booksMetadata?.summary}
        },
        loadEp: async (id, chapter) => {
            const path = "/api/v1/books/" + this.segment(chapter) + "/pages"
            const pages = await this.request(path)
            return {images: pages.map(p => {
                if (!Number.isInteger(p.number) || p.number < 1) throw new Error()
                return path + "/" + p.number
            })}
        }
    }
}
