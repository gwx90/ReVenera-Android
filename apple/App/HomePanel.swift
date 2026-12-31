import SwiftUI

struct HomePanel: View {
    let panel: Panel
    let open: (Book) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize

    private var isReading: Bool { panel.component == "ContinueReading" }
    private var heading: String {
        if isReading { return "继续阅读" }
        if let source = panel.sourceKey { return "本周热门 · " + sourceName(source) }
        return "首页布局"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(heading)
                .font(.title2.bold())
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("panel.\(panel.id).\(panel.component ?? "error")")
            if panel.items.isEmpty {
                HStack {
                    Image(systemName: panel.error == nil ? "tray" : "info.circle")
                        .accessibilityHidden(true)
                    Text(status)
                        .accessibilityIdentifier("status.\(panel.id).\(panel.error ?? "empty")")
                }
                .foregroundStyle(.secondary)
                .padding().frame(maxWidth: .infinity, alignment: .leading)
                .background(surface)
            } else if panel.component == "ComicGrid" {
                let column = GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 240 : 128, maximum: 280),
                                      spacing: 14, alignment: .topLeading)
                LazyVGrid(columns: [column], alignment: .leading, spacing: 18) {
                    ForEach(panel.items) { button($0) }
                }
            } else {
                VStack(spacing: 0) {
                    ForEach(panel.items) { book in
                        if book.id != panel.items.first?.id { Divider() }
                        button(book).padding(.vertical, isReading ? 16 : 10)
                    }
                }
                .padding(.horizontal, 16)
                .background(surface)
            }
        }
    }

    private var surface: some View {
        RoundedRectangle(cornerRadius: 20, style: .continuous)
            .fill(Color(uiColor: .secondarySystemGroupedBackground))
    }

    private var status: String {
        switch panel.error {
        case "denied": return isReading ? "尚未授权读取历史记录" : "尚未授权查询该漫画源的排行"
        case "missing-source": return "找不到所选漫画源"
        case "no-week": return "该漫画源没有周榜"
        case "future-layout": return "请升级应用以打开新版首页布局"
        case "future-manifest": return "请升级应用以使用新版模块"
        case nil: return isReading ? "暂无阅读记录" : "本周暂无上榜作品"
        default: return "暂时无法显示此模块"
        }
    }

    private func button(_ book: Book) -> some View {
        Button { open(book) } label: {
            Group {
                if let progress = book.progress {
                    reading(book, progress)
                } else if panel.component == "ComicGrid" {
                    VStack(alignment: .leading, spacing: 8) {
                        cover(book)
                        Text(book.title).font(.headline)
                    }
                } else {
                    HStack(spacing: 12) {
                        if panel.component == "RankedList", let rank = book.rank {
                            Text(String(format: "%02d", rank))
                                .font(.system(.headline, design: .rounded).monospacedDigit())
                                .foregroundStyle(.indigo)
                        }
                        if !typeSize.isAccessibilitySize { cover(book).frame(width: 48) }
                        Text(book.title).font(.headline).frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.secondary)
                    }
                    .frame(minHeight: 48)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(book.spokenLabel))
        .accessibilityHint(book.progress == nil ? "打开作品详情" : "继续阅读")
        .accessibilityIdentifier("book.\(panel.id).\(book.sourceKey).\(book.comicId)")
    }

    private func reading(_ book: Book, _ progress: ReadingProgress) -> some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 14))
            : AnyLayout(HStackLayout(spacing: 18))
        return layout {
            cover(book).frame(width: 96)
            VStack(alignment: .leading, spacing: 8) {
                Text(book.title).font(.title2.bold())
                Text("第 \(progress.episode) 话 · \(progress.page) / \(progress.maxPage) 页")
                    .font(.subheadline).foregroundStyle(.secondary)
                ProgressView(value: Double(progress.page), total: Double(progress.maxPage))
                    .frame(maxWidth: 360)
                Label("接着读", systemImage: "book.fill")
                    .font(.subheadline.bold())
                    .foregroundStyle(.indigo)
                    .padding(.top, 4)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

func sourceName(_ key: String) -> String {
    switch key {
    case "source_a": return "漫画源 A"
    case "source_b": return "漫画源 B"
    default: return key
    }
}

func cover(_ book: Book) -> some View {
    Color.clear.aspectRatio(0.75, contentMode: .fit)
        .overlay { CoverArt(sourceKey: book.sourceKey, comicID: book.comicId) }
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
}

private extension Book {
    var spokenLabel: String {
        let name = "\(title)，\(sourceName(sourceKey))"
        if let p = progress { return "\(name)，第 \(p.chapterGroup) 组，第 \(p.episode) 话，第 \(p.page) 页" }
        if let rank { return "\(name)，第 \(rank) 名" }
        return name
    }
}
