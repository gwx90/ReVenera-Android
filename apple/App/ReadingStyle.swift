import SwiftUI

enum ReadingFont {
    static let book = Font.largeTitle.bold()
    static let heading = Font.title2.bold()
    static let title = Font.headline
    static let body = Font.body
    static let metadata = Font.subheadline
    static let note = Font.footnote
    static let rank = Font.system(.headline, design: .rounded).monospacedDigit()
}

struct ReadingColors {
    #if os(macOS)
    static let page = Color(nsColor: .windowBackgroundColor)
    static let surface = Color(nsColor: .controlBackgroundColor)
    #else
    static let page = Color(uiColor: .systemGroupedBackground)
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
    #endif
    let accent, supporting: Color

    init(dark: Bool, strong: Bool) {
        let ink = ReadingInk(dark: dark)
        accent = strong ? .primary : Self.color(ink.accent)
        supporting = strong ? .primary : Self.color(ink.supporting)
    }

    private static func color(_ rgb: Int) -> Color {
        Color(.sRGB, red: Double(rgb >> 16) / 255,
              green: Double(rgb >> 8 & 255) / 255, blue: Double(rgb & 255) / 255)
    }
}

extension EnvironmentValues {
    // Test the app's fallback deterministically without changing simulator-wide preferences.
    var readingHighContrast: Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-reviewReduced") { return true }
        #endif
        return colorSchemeContrast == .increased
    }

    var readingColors: ReadingColors {
        ReadingColors(dark: colorScheme == .dark, strong: readingHighContrast)
    }

    var readingReducedMotion: Bool {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-reviewReduced") { return true }
        #endif
        return accessibilityReduceMotion
    }

    var opaqueControls: Bool { accessibilityReduceTransparency || readingHighContrast }
}

/// Measure the actual content column, excluding any sidebar or other split view.
struct ReadingPage<Content: View>: View {
    @Environment(\.dynamicTypeSize) private var type
    @ViewBuilder let content: (ReadingLayout) -> Content

    var body: some View {
        GeometryReader { area in
            let layout = ReadingLayout(width: area.size.width, largeText: type > .xxLarge)
            ScrollView {
                content(layout)
                    .frame(width: layout.contentWidth, alignment: .leading)
                    .padding(.vertical, layout.margin)
                    .frame(maxWidth: .infinity)
            }
        }
        .background(ReadingColors.page)
    }
}

private struct Paper: ViewModifier {
    @Environment(\.readingHighContrast) private var outline

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: Metric.radius, style: .continuous)
        return content
            .background(ReadingColors.surface, in: shape)
            .overlay {
                if outline {
                    shape.strokeBorder(.primary).allowsHitTesting(false)
                }
                #if os(macOS)
                if !outline {
                    shape.strokeBorder(Color(nsColor: .separatorColor)).allowsHitTesting(false)
                }
                #endif
            }
    }
}

extension View {
    func readingSurface() -> some View { modifier(Paper()) }
}

struct BookCover: View {
    let book: Book
    var radius = Metric.coverRadius

    var body: some View {
        Color.clear.aspectRatio(Metric.coverRatio, contentMode: .fit)
            .overlay { CoverArt(sourceKey: book.sourceKey, comicID: book.comicId) }
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .accessibilityHidden(true)
    }
}

func sourceName(_ key: String) -> String {
    switch key {
    case "source_a": return "漫画源 A"
    case "source_b": return "漫画源 B"
    default: return key
    }
}
