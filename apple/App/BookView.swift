import SwiftUI

/// C2 stops at the resolved destination. The offline examples contain no chapter pages.
struct BookView: View {
    let destination: HomeSession.Destination

    var body: some View {
        let book = destination.book
        let action = destination.command
        ScrollView {
            VStack(spacing: 16) {
                cover(book).frame(maxWidth: 246)
                    .shadow(color: .black.opacity(0.12), radius: 12, y: 6)
                    .padding(.bottom, 8)
                Text(book.title)
                    .font(.largeTitle.bold())
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("destination.title")
                Text("\(sourceName(action.sourceKey)) · ID \(action.comicId)")
                    .font(.headline).foregroundStyle(.secondary)
                    .accessibilityIdentifier("detail.source")
                if let group = action.chapterGroup, let episode = action.episode, let page = action.page {
                    Text("第 \(group) 组 · 第 \(episode) 话 · 第 \(page) 页")
                        .font(.title3.bold())
                        .accessibilityIdentifier("reader.position")
                    if let chapter = action.chapterId {
                        Text("章节 ID \(chapter)").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                Text("内置样例仅用于核对跳转位置，不含漫画正文。")
                    .font(.footnote).foregroundStyle(.secondary)
                    .padding(.top, 8)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(24)
        }
        .background(Color(uiColor: .systemGroupedBackground))
        .navigationTitle(destination.command.action == "resume" ? "续读位置" : "作品详情")
        .navigationBarTitleDisplayMode(.inline)
    }
}
