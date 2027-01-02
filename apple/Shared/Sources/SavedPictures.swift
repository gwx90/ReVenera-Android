import SwiftUI
import PDFKit
import UniformTypeIdentifiers
import ImageIO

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
            Label(LocalizedStringKey(mark == nil ? "收藏本页图片" : "取消图片收藏"), systemImage: mark == nil ? "heart" : "heart.fill")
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
    var showPage = false

    var body: some View {
        let saved = library.marked(mark)
        let title = (saved ? "取消图片收藏" : "收藏本页图片") + (showPage ? " · " + mark.label : "")
        Button { library.toggleMark(mark) } label: {
            Label(title, systemImage: saved ? "heart.fill" : "heart")
        }
        .accessibilityIdentifier(saved ? "localPicture.remove" : "localPicture.save")
    }
}

struct SavedPictures: View {
    @ObservedObject var local: ReaderLibrary
    let read: (ShelfTitle, PageMark) -> Void
    @ObservedObject private var store = SavedStore.shared
    @State private var selected: PictureSelection?
    @State private var query = ""
    @State private var reading: SavedLaunch?

    var body: some View {
        List {
            SavedStatus()
            TextField("搜索书名、标签或章节", text: $query).textFieldStyle(.roundedBorder)
            let localMarks = local.bookmarks.filter { mark in
                guard let copy = local.book(mark.book) else { return false }
                return copy.savedBook.matches(query, origin: mark.label)
            }
            if let library = store.value {
                let pictures = library.pictures.filter { $0.book.matches(query, origin: $0.chapter.label) }
                if pictures.isEmpty && localMarks.isEmpty {
                    Label(query.isEmpty ? "暂无图片收藏" : "没有找到匹配的图片", systemImage: "photo.on.rectangle")
                    if query.isEmpty { Text("在阅读器中点按爱心，收藏当前页。").foregroundStyle(.secondary) }
                }
                ForEach(pictures, id: \.cover) { point in
                    onlineRow(point)
                }
            }
            ForEach(localMarks, id: \.self) { point in
                if let copy = local.book(point.book) {
                    HStack(spacing: Space.item) {
                        Button { selected = PictureSelection(book: copy.savedBook, file: copy.file, mark: point) } label: {
                            LocalCover(book: copy, mark: point).frame(width: Metric.wideThumbnail)
                        }.buttonStyle(.plain).accessibilityLabel("查看大图，" + copy.name + "，" + point.label)
                        Button { read(copy, point) } label: {
                            caption(copy.name, point.label).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        PageStar(library: local, mark: point).buttonStyle(.borderless)
                    }
                }
            }
        }
        .savedReader($reading)
        .sheet(item: $selected) { point in
            SourceSheet(title: point.book.title) { PicturePreview(selection: point) }
        }
    }

    private func onlineRow(_ point: SavedPicture) -> some View {
        let text = point.chapter.label + " · 第 \(ReaderPage.number(point.page)) 页"
        return HStack(spacing: Space.item) {
            Button { selected = PictureSelection(book: point.book, cover: point.cover) } label: {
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

private struct PictureSelection: Identifiable {
    let id = UUID()
    let book: BrowseBook
    var cover: String?
    var file: URL?
    var mark: PageMark?
}

private struct PictureFile {
    let image: CGImage
    let document: SavedFile
    let type: UTType

    static func decode(_ data: Data) throws -> PictureFile {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 4096
        ]
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let raw = CGImageSourceGetType(source),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            throw SourceFailure("missing_page")
        }
        if let type = UTType(raw as String), type == .png || type == .jpeg {
            return PictureFile(image: image, document: SavedFile(data), type: type)
        }
        return try png(image)
    }

    static func local(_ url: URL, _ mark: PageMark) throws -> PictureFile {
        if !mark.key.isEmpty { return try decode(ComicFile.bytes(url, key: mark.key)) }
        guard let page = PDFDocument(url: url)?.page(at: mark.page) else { throw SourceFailure("missing_page") }
        let thumbnail = page.thumbnail(of: CGSize(width: 2048, height: 2732), for: .mediaBox)
        #if os(macOS)
        let image = thumbnail.cgImage(forProposedRect: nil, context: nil, hints: nil)
        #else
        let image = thumbnail.cgImage
        #endif
        guard let image else { throw SourceFailure("missing_page") }
        return try png(image)
    }

    static func png(_ image: CGImage) throws -> PictureFile {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(data as CFMutableData, UTType.png.identifier as CFString, 1, nil) else {
            throw SourceFailure("storage")
        }
        CGImageDestinationAddImage(destination, image, nil)
        guard CGImageDestinationFinalize(destination) else { throw SourceFailure("storage") }
        return PictureFile(image: image, document: SavedFile(data as Data), type: .png)
    }
}

private struct PicturePreview: View {
    let selection: PictureSelection
    @State private var file: PictureFile?
    @State private var failed = false
    @State private var saving = false
    @State private var saveFailed = false
    @State private var scale: CGFloat = 1
    @GestureState private var magnification: CGFloat = 1

    var body: some View {
        Group {
            if let file {
                let artwork = Image(file.image, scale: 1, label: Text(selection.book.title))
                let zoom = max(1, min(6, scale * magnification))
                GeometryReader { area in
                    ScrollView([.horizontal, .vertical]) {
                        artwork.resizable().scaledToFit()
                            .frame(width: area.size.width * zoom, height: area.size.height * zoom)
                    }
                    .simultaneousGesture(MagnificationGesture()
                        .updating($magnification) { value, state, _ in state = value }
                        .onEnded { scale = max(1, min(6, scale * $0)) })
                }
                .toolbar {
                    ToolbarItemGroup(placement: .primaryAction) {
                        Button { saving = true } label: { Label("保存图片", systemImage: "square.and.arrow.down") }
                        ShareLink(item: artwork, preview: SharePreview(selection.book.title, image: artwork)) {
                            Label("分享图片", systemImage: "square.and.arrow.up")
                        }
                    }
                }
                .fileExporter(isPresented: $saving, document: file.document, contentType: file.type,
                              defaultFilename: "ReVenera") { result in
                    if case .failure(let error) = result, (error as? CocoaError)?.code != .userCancelled { saveFailed = true }
                }
                .alert("保存图片失败，请检查文件权限和可用空间。", isPresented: $saveFailed) { Button("好") {} }
            } else if failed {
                Label("无法显示此图片，原文件可能已更改。", systemImage: "exclamationmark.triangle")
            } else { ProgressView("正在读取图片").task { await load() } }
        }
    }

    private func load() async {
        do {
            let image: PictureFile
            if let url = selection.file, let mark = selection.mark {
                image = try await Task.detached { try PictureFile.local(url, mark) }.value
            } else if let cover = selection.cover {
                let query = SourceRequest(op: "image", key: selection.book.key, url: cover)
                let page: BrowseImage = try await SourceStore.shared.perform(query)
                image = try await Task.detached {
                    guard let bytes = Data(base64Encoded: page.bytes) else { throw SourceFailure("missing_page") }
                    return try PictureFile.decode(bytes)
                }.value
            } else { throw SourceFailure("missing_page") }
            if !Task.isCancelled { file = image }
        } catch { if !Task.isCancelled { failed = true } }
    }
}
