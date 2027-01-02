// F5 offline fixture. Embedded images are the unmodified pages of protocol/reading/chapters.cbz.
class BrowseShelf extends ComicSource {
    name = '云帆'
    key = 'f5_a'
    version = '1.0.0'

    // No network. The two account names are public fixture inputs.
    account = {
        login: (name, answer) => {
            if (!['first', 'second'].includes(name) || answer !== 'accept') return false
            this.saveData('reader', name)
            return true
        },
        logout: () => this.deleteData('reader')
    }
    translation = {
        en: { '题材':'Genre', '风格':'Style', '冒险':'Adventure', '海洋':'Ocean',
              '排序':'Order', '倒序':'Descending', '正序':'Ascending', '日榜':'Daily', '宽屏':'Wide' },
        zh_TW: { '题材':'題材', '风格':'風格', '冒险':'冒險', '宽屏':'寬螢幕' }
    }
    settings = { wide: { type:'switch', title:'宽屏', default:false } }

    pages = [
        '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'
    ].map(png => 'data:image/png;base64,' + png)

    books = [
        { id: '007', title: '风眼', subtitle: '林舟', cover: this.pages[0], tags: ['冒险', '海洋'] },
        { id: '卷/二', title: '风向', subtitle: '林舟', cover: this.pages[2], tags: ['冒险'] }
    ]
    order = [{ label: '排序', options: ['forward-正序', 'reverse-倒序'] }]
    list = (keyword, options, page) => {
        const hits = this.books.filter(b => b.title.includes(keyword) || b.tags.includes(keyword))
        if (options.includes('reverse')) hits.reverse()
        return { comics: hits.slice(page - 1, page), maxPage: hits.length }
    }
    search = {
        enableTagsSuggestions: true,
        onTagSuggestionSelected: (namespace, key) => namespace + '=' + key,
        optionList: this.order,
        tags: ['冒险', '海洋'],
        suggest: keyword => keyword === 'draft' ? ['script suggestion'] : ['冒险', '海洋'].filter(t => t.includes(keyword)),
        load: (keyword, options, page) => {
            if (keyword === 'whoami') return { comics:[{ id:'me',
                title:[APP.locale, this.loadData('reader') || 'guest', this.loadSetting('wide')].join('/') }], maxPage:1 }
            if (keyword === 'expired') throw new Error('Login expired')
            if (keyword === 'error') throw new Error('Source failure')
            return this.list(keyword, options, page)
        }
    }
    explore = [{
        title: '编辑推荐', type: 'multiPageComicList',
        loadNext: cursor => ({ comics: [this.books[cursor ? 1 : 0]], next: cursor ? null : '2:+/风' })
    }]
    category = {
        title: '分类',
        parts: [{ name: '题材', type: 'fixed', categories: ['冒险', '海洋'], groupParam: 'genre' }]
    }
    categoryComics = {
        optionList: this.order,
        load: (category, param, options, page) => {
            if (param !== 'genre') throw new Error('Wrong category')
            return this.list(category, options, page)
        },
        ranking: { options: ['day-日榜'], load: (period, page) => this.list('', [], page) }
    }
    // No network. Re-mounting restores the same folder state.
    shelf = () => this.loadData("shelf") ?? {
        folders: {main: "书架", later: "稍后读"}, members: {main: [], later: []}, next: 0
    }
    favorites = {
        multiFolder: true,
        loadFolders: id => {
            const {folders, members} = this.shelf()
            return {folders: Object.fromEntries(["main", "later", ...Object.keys(folders)].filter(k => k in folders).map(k => [k, folders[k]])), favorited: Object.keys(folders).filter(key => members[key].includes(id))}
        },
        addFolder: name => {
            const shelf = this.shelf(), key = 'custom-' + ++shelf.next
            shelf.folders[key] = name
            shelf.members[key] = []
            this.saveData('shelf', shelf)
        },
        deleteFolder: key => {
            const shelf = this.shelf()
            delete shelf.folders[key]
            delete shelf.members[key]
            this.saveData('shelf', shelf)
        },
        loadComics: (page, key) => {
            const ids = this.shelf().members[key]
            const comics = ids.slice(page - 1, page).map(id => this.books.find(book => book.id === id))
            return {comics, maxPage: ids.length}
        },
        addOrDelFavorite: (id, key, enabled) => {
            const shelf = this.shelf()
            if (!this.books.some(book => book.id === id)) throw new Error()
            shelf.members[key] = shelf.members[key].filter(value => value !== id)
            if (enabled) shelf.members[key].unshift(id)
            this.saveData('shelf', shelf)
        }
    }
    comic = {
        idMatch: '^00[78]$',
        link: { domains: ['books.example'], linkToId: url => url.match(/^https?:\/\/books\.example\/(007)\/?$/i)?.[1] },
        archive: {
            getArchives: id => id === "007" ? [{ id: "007", title: "Original", description: "Four pages" }] : [],
            getDownloadUrl: () => "https://books.invalid/chapters.cbz"
        },
        onClickTag: (namespace, tag) => (namespace === '题材' && tag === '冒险') ||
            (namespace === '风格' && tag === '海洋')
            ? { page: 'category', attributes: { category: tag, param: 'genre', options: ['reverse'] } }
            : 'search:' + tag,
        loadInfo: id => {
            const book = this.books.find(b => b.id === id)
            if (!book) throw new Error('No book')
            return {
                ...book, author: '林舟', description: '灯塔旁的航海故事。', stars: 4.5,
                tags: { 题材: book.tags, 风格: book.tags.filter(tag => tag === '海洋') },
                recommend: this.books.filter(b => b.id !== id),
                thumbnails: [this.pages[1], this.pages[2]],
                comments: [{ userName: '读者', content: '期待下次出航。' }],
                chapters: id === '007' ? { 上卷: { '01': '启程' }, 下卷: { 'e/2': '归途' } } : null
            }
        },
        loadEp: (id, chapter) => {
            if (id === '007' && chapter === '01') return { images: this.pages.slice(1, 3) }
            if (id === '007' && chapter === 'e/2') return { images: this.pages.slice(3, 5) }
            if (id === '卷/二' && chapter === null) return { images: [this.pages[2]] }
            throw new Error('Wrong episode')
        }
    }
}
