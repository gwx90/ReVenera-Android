// Offline protocol fixture. All URLs use the reserved .invalid domain.
class ProtocolShelf extends ComicSource {
    name = '卷册'
    key = 'b2_local'
    version = '1.0.0'

    async init() {
        await Promise.resolve()
        this.saveData('marker', this.key)
        this.deleteData('pending')
    }

    search = {
        books: [{ id: '007', title: '风眼' }, { id: '卷/二', title: '风向' }],
        ready: () => this.loadData('marker') === this.key,
        pending: () => this.saveData('pending', true),
        async load(keyword, options, page) {
            if (!this.ready()) throw new Error('Init failed')
            if (keyword === 'cancel') {
                this.pending()
                return new Promise(() => {})
            }
            if (keyword === 'error') throw new Error('Source failure')
            const hits = this.books.filter(book => book.title.includes(keyword))
            if (options.includes('reverse')) hits.reverse()
            return { comics: hits.slice(page - 1, page), maxPage: hits.length }
        },
        async loadNext(keyword, options, next) {
            if (next !== null && next !== '2:+/风') throw new Error('Source failure')
            const { comics } = await this.load(keyword, options, next === null ? 1 : 2)
            return { comics, next: next === null ? '2:+/风' : null }
        }
    }

    categoryComics = {
        ranking: {
            options: ['day-日榜', 'month-月榜'],
            logged: () => this.isLogged,
            async load(period, page) {
                if (!this.logged()) throw new Error('Login required')
                if (period !== 'day') throw new Error('Source failure')
                const books = [{ id: '卷/二', title: '风向' }, { id: '007', title: '风眼' }]
                return { comics: books.slice(page - 1, page), maxPage: books.length }
            },
            async loadWithNext(period, next) {
                if (next !== null && next !== 'rank:007') throw new Error('Source failure')
                const { comics } = await this.load(period, next === null ? 1 : 2)
                return { comics, next: next === null ? 'rank:007' : null }
            }
        }
    }

    comic = {
        loadInfo(id) {
            if (id === '007') {
                return { title: '风眼', chapters: { '上卷': { '01': '启程' }, '下卷': { 'e/2': '归途' } } }
            }
            if (id === '卷/二') return { title: '风向' }
            if (id === 'extras') {
                return {
                    title: '附录',
                    onProbe() { return true },
                    bytes: new Uint8Array([1]),
                    extras: [() => 1, new Uint8Array([2])]
                }
            }
            throw new Error('Source failure')
        },
        loadEp(id, chapter) {
            if (id === '007' && chapter === 'e/2') {
                return { images: ['https://shelf.invalid/2/1.png', 'https://shelf.invalid/2/2.png'] }
            }
            if (id === '卷/二' && chapter === null) return { images: ['https://shelf.invalid/one.png'] }
            throw new Error('Source failure')
        }
    }

    account = {
        async login(reader, answer) {
            await Promise.resolve()
            if (reader === 'fixture' && answer === 'object') return { accepted: true }
            return reader === 'fixture' && answer === 'accept'
        },
        logout() {}
    }
}
