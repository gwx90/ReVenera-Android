import SwiftUI

/// Pair the two charts only when adjacent. Moving a card never changes its reading order.
struct ShelfPanels: View {
    let panels: [Panel]
    let layout: ReadingLayout
    let open: (Panel, Book) -> Void

    private var rows: [[Panel]] {
        var rows: [[Panel]] = []
        for panel in panels {
            if layout.canPair, panel.sourceKey != nil, let last = rows.last,
               last.count == 1, last[0].sourceKey != nil {
                rows[rows.count - 1].append(panel)
            } else {
                rows.append([panel])
            }
        }
        return rows
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.section) {
            ForEach(rows, id: \.first?.id) { row in
                HStack(alignment: .top, spacing: Space.section) {
                    ForEach(row) { panel in
                        HomePanel(panel: panel, layout: layout, paired: row.count == 2) { book in
                            open(panel, book)
                        }
                        #if os(iOS)
                        // Read each chart's heading and entries together, even in a two-column row.
                        .accessibilityElement(children: .contain)
                        #endif
                        .frame(width: layout.panelWidth(paired: row.count == 2), alignment: .leading)
                    }
                }
            }
        }
    }
}

struct HomePanel: View {
    let panel: Panel
    let layout: ReadingLayout
    let paired: Bool
    let open: (Book) -> Void
    @Environment(\.readingColors) private var colors

    private var isReading: Bool { panel.component == "ContinueReading" }
    private var heading: String {
        if isReading { return "继续阅读" }
        if let source = panel.sourceKey { return "本周热门 · " + sourceName(source) }
        return "首页布局"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.item) {
            Text(heading)
                .font(ReadingFont.heading)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("panel.\(panel.id).\(panel.component ?? "error")")
            if panel.items.isEmpty {
                statusRow
            } else if panel.component == "ComicGrid" && !layout.largeText {
                let column = GridItem(.flexible(), spacing: Space.inset, alignment: .topLeading)
                let columns = Array(repeating: column, count: layout.gridColumns(paired: paired))
                LazyVGrid(columns: columns, alignment: .leading, spacing: Space.inset) {
                    ForEach(panel.items) { button($0) }
                }
            } else {
                VStack(spacing: 0) {
                    ForEach(panel.items) { book in
                        if book.id != panel.items.first?.id { Divider() }
                        button(book)
                    }
                }
                .readingSurface()
            }
        }
    }

    private var statusRow: some View {
        HStack(alignment: .firstTextBaseline, spacing: Space.item) {
            Image(systemName: panel.error == nil ? "tray" : "info.circle")
                .foregroundStyle(colors.supporting)
                .accessibilityHidden(true)
            Text(status)
                .font(ReadingFont.body)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("status.\(panel.id).\(panel.error ?? "empty")")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Space.inset)
        .readingSurface()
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
                    reading(book, progress).padding(Space.inset)
                } else if panel.component == "ComicGrid" && !layout.largeText {
                    VStack(alignment: .leading, spacing: Space.related) {
                        BookCover(book: book)
                        Text(book.title).font(ReadingFont.title)
                    }
                } else {
                    row(book)
                        .padding(.horizontal, Space.inset)
                        .padding(.vertical, layout.canPair || layout.largeText ? Space.item : Space.related)
                }
            }
            .frame(maxWidth: .infinity, minHeight: Metric.target, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        #if os(iOS)
        .keyboardShortcut(book.progress == nil ? nil : KeyboardShortcut("r", modifiers: [.command, .shift]))
        #endif
        .accessibilityLabel(Text(book.spokenLabel))
        .accessibilityHint(book.progress == nil ? "打开作品详情" : "继续阅读")
        .accessibilityIdentifier("book.\(panel.id).\(book.sourceKey).\(book.comicId)")
    }

    private func row(_ book: Book) -> some View {
        HStack(spacing: Space.item) {
            if panel.component != "ComicList", let rank = book.rank {
                Text(String(format: "%02d", rank))
                    .font(ReadingFont.rank)
                    .foregroundStyle(colors.accent)
                    .fixedSize()
            }
            if !layout.largeText {
                BookCover(book: book)
                    .frame(width: paired ? Metric.wideThumbnail : Metric.thumbnail)
            }
            Text(book.title)
                .font(ReadingFont.title)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "chevron.forward")
                .font(ReadingFont.note.bold())
                .foregroundStyle(colors.supporting)
        }
    }

    private func reading(_ book: Book, _ progress: ReadingProgress) -> some View {
        let stack = layout.largeText
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: Space.item))
            : AnyLayout(HStackLayout(spacing: Space.inset))
        return stack {
            BookCover(book: book)
                .frame(width: layout.canPair ? Metric.wideReadingCover : Metric.readingCover)
            VStack(alignment: .leading, spacing: Space.related) {
                Text(book.title).font(ReadingFont.heading)
                Text("第 \(progress.episode) 话 · \(progress.page) / \(progress.maxPage) 页")
                    .font(ReadingFont.metadata).foregroundStyle(colors.supporting)
                    .fixedSize(horizontal: false, vertical: true)
                ProgressView(value: Double(progress.page), total: Double(progress.maxPage))
                    .tint(colors.accent)
                    .accessibilityHidden(true)
                if !layout.canPair { resume }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if layout.canPair {
                resume.padding(.horizontal, Space.inset)
            }
        }
    }

    private var resume: some View {
        Label("接着读", systemImage: "book.fill")
            .font(ReadingFont.title)
            .foregroundStyle(colors.accent)
    }
}

private extension Book {
    var spokenLabel: String {
        let name = "\(title)，\(sourceName(sourceKey))"
        if let p = progress { return "\(name)，第 \(p.chapterGroup) 组，第 \(p.episode) 话，第 \(p.page) 页" }
        if let rank { return "\(name)，第 \(rank) 名" }
        return name
    }
}
