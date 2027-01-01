// Same book ID as the first source, different book and account state.
class OtherShelf extends ComicSource {
    name = '另一个书架'
    key = 'b2_other'
    version = '1.0.0'

    async init() {
        await Promise.resolve()
        this.saveData('marker', this.key)
    }

    search = {
        load: () => {
            if (this.isLogged || this.loadData('marker') !== this.key) throw new Error('Source failure')
            return { comics: [{ id: '007', title: '另一部' }], maxPage: 1 }
        }
    }
}
