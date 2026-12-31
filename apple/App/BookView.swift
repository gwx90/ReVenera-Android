import SwiftUI

/// C2 stops at the resolved destination. The offline examples contain no chapter pages.
struct BookView: View {
    let destination: HomeSession.Destination
    @Environment(\.readingColors) private var colors

    var body: some View {
        ReadingPage { layout in
            let stack = layout.canPair
                ? AnyLayout(HStackLayout(alignment: .top, spacing: Space.page))
                : AnyLayout(VStackLayout(spacing: Space.section))
            stack {
                BookCover(book: destination.book)
                    .frame(width: min(layout.contentWidth, layout.largeText ? Metric.wideReadingCover : Metric.detailCover))
                details
            }
            .frame(maxWidth: .infinity)
        }
        .navigationTitle(destination.command.action == "resume" ? "续读位置" : "作品详情")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var details: some View {
        let action = destination.command
        return VStack(alignment: .leading, spacing: Space.section) {
            VStack(alignment: .leading, spacing: Space.related) {
                Text(destination.book.title)
                    .font(ReadingFont.book)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("destination.title")
                Text("\(sourceName(action.sourceKey)) · ID \(action.comicId)")
                    .font(ReadingFont.body).foregroundStyle(colors.supporting)
                    .accessibilityIdentifier("detail.source")
            }
            VStack(alignment: .leading, spacing: Space.related) {
                if let group = action.chapterGroup, let episode = action.episode, let page = action.page {
                    Text("第 \(group) 组 · 第 \(episode) 话 · 第 \(page) 页")
                        .font(ReadingFont.title)
                        .accessibilityIdentifier("reader.position")
                    if let progress = destination.book.progress {
                        ProgressView(value: Double(page), total: Double(progress.maxPage))
                            .tint(colors.accent)
                            .accessibilityLabel("章节进度")
                    }
                    if let chapter = action.chapterId {
                        Text("章节 ID \(chapter)")
                            .font(ReadingFont.metadata).foregroundStyle(colors.supporting)
                    }
                } else if let rank = destination.book.rank {
                    Label("本周热门 · 第 \(rank) 名", systemImage: "chart.bar.fill")
                        .font(ReadingFont.title)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Space.inset)
            .readingSurface()
            Text("内置样例仅用于核对跳转位置，不含漫画正文。")
                .font(ReadingFont.note)
                .foregroundStyle(colors.supporting)
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
