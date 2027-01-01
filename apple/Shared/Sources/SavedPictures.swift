import SwiftUI

struct PictureStar: View {
    let book: BrowseBook
    let chapter: BrowseChapter
    let page: Int
    let url: String
    @ObservedObject private var store = SavedStore.shared
    @State private var busy = false
    @State private var message: String?

    var body: some View {
        let mark = store.value?.picture(book, chapter: chapter, page: page)
        Button {
            let request = mark?.removal ?? SourceRequest(op: "picture", url: url, page: page,
                                                         chapter: .info(chapter), book: book)
            busy = true
            Task {
                defer { busy = false }
                do { try await store.apply(request) }
                catch { message = (error as? SourceFailure ?? SourceFailure("storage")).message }
            }
        } label: {
            Label(mark == nil ? "收藏本页图片" : "取消图片收藏", systemImage: mark == nil ? "heart" : "heart.fill")
        }
        .disabled(busy || store.value == nil)
        .accessibilityIdentifier(mark == nil ? "picture.save" : "picture.remove")
        .alert("图片收藏失败", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("好") {}
        } message: { Text(message ?? "") }
    }
}

struct PageStar: View {
    @ObservedObject var library: ReaderLibrary
    let mark: PageMark

    var body: some View {
        let saved = library.marked(mark)
        Button { library.toggleMark(mark) } label: {
            Label(saved ? "取消图片收藏" : "收藏本页图片", systemImage: saved ? "heart.fill" : "heart")
        }
        .accessibilityIdentifier(saved ? "localPicture.remove" : "localPicture.save")
    }
}

struct SavedPictures: View {
    @ObservedObject var local: ReaderLibrary
    let read: (ShelfTitle, PageMark) -> Void
    @ObservedObject private var store = SavedStore.shared
    @State private var selected: SavedPicture?
    @State private var reading: SavedLaunch?

    var body: some View {
        List {
            SavedStatus()
            if let pictures = store.value?.pictures {
                if pictures.isEmpty && local.bookmarks.isEmpty {
                    Label("暂无图片收藏", systemImage: "photo.on.rectangle")
                    Text("在阅读器中点按爱心，收藏当前页。").foregroundStyle(.secondary)
                }
                ForEach(pictures, id: \.cover) { point in
                    onlineRow(point)
                }
            }
            ForEach(local.bookmarks, id: \.self) { point in
                if let copy = local.book(point.book) {
                    HStack(spacing: Space.item) {
                        Button { read(copy, point) } label: {
                            HStack(spacing: Space.item) {
                                LocalCover(book: copy, mark: point).frame(width: Metric.wideThumbnail)
                                caption(copy.name, point.label)
                            }.contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        PageStar(library: local, mark: point).buttonStyle(.borderless)
                    }
                }
            }
        }
        .savedReader($reading)
        .sheet(isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } })) {
            if let point = selected {
                SourceSheet(title: point.book.title) {
                    BrowsePicture(key: point.book.key, reference: point.cover, revision: 0, page: true,
                                  label: point.chapter.label + " · 第 \(point.page + 1) 页")
                }
            }
        }
    }

    private func onlineRow(_ point: SavedPicture) -> some View {
        let text = point.chapter.label + " · 第 \(point.page + 1) 页"
        return HStack(spacing: Space.item) {
            Button { selected = point } label: {
                BrowsePicture(key: point.book.key, reference: point.cover, revision: 0)
                    .frame(width: Metric.wideThumbnail, height: Metric.readingCover)
                    .clipShape(RoundedRectangle(cornerRadius: Metric.coverRadius))
            }.buttonStyle(.plain).accessibilityLabel("查看大图，" + point.book.title + "，" + text)
            Button {
                let offline = store.value?.offline(point.book, chapter: point.chapter) != nil
                reading = SavedLaunch(book: point.book, chapter: point.chapter, page: point.page, offline: offline)
            } label: { caption(point.book.title, text).contentShape(Rectangle()) }
            .buttonStyle(.plain)
            .accessibilityHint("回到对应章节的原页")
            .accessibilityIdentifier("picture.read." + point.book.key + "." + point.book.id)
            Button(role: .destructive) { store.send(point.removal) } label: {
                Label("取消图片收藏", systemImage: "heart.fill")
            }.labelStyle(.iconOnly).buttonStyle(.borderless)
                .frame(minWidth: Metric.target, minHeight: Metric.target)
        }
    }

    private func caption(_ name: String, _ page: String) -> some View {
        VStack(alignment: .leading, spacing: Space.tight) {
            Text(name).font(ReadingFont.title)
            Text(page).foregroundStyle(.secondary).font(ReadingFont.metadata)
            Label("回到原页", systemImage: "book").foregroundStyle(.tint)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}
