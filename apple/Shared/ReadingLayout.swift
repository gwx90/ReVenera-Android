import Foundation

/// App-owned spacing in points. Native controls retain their system metrics.
enum Space {
    static let tight: CGFloat = 4
    static let related: CGFloat = 8
    static let item: CGFloat = 12
    static let inset: CGFloat = 16
    static let section: CGFloat = 24
    static let page: CGFloat = 32
}

enum Metric {
    static let target: CGFloat = 44
    static let radius: CGFloat = 20
    static let coverRadius: CGFloat = 12
    static let thumbnail: CGFloat = 40
    static let wideThumbnail: CGFloat = 72
    static let readingCover: CGFloat = 96
    static let wideReadingCover: CGFloat = 120
    static let detailCover: CGFloat = 240
    static let maxWidth: CGFloat = 1024
    static let minPanel: CGFloat = 336
    static let minTile: CGFloat = 128
    static let coverRatio: CGFloat = 3 / 4
}

struct ReadingLayout {
    let contentWidth: CGFloat
    let margin: CGFloat
    let largeText: Bool

    init(width: CGFloat, largeText: Bool) {
        margin = width < 600 ? Space.inset : Space.section
        contentWidth = min(Metric.maxWidth, max(0, width - 2 * margin))
        self.largeText = largeText
    }

    var fitsColumns: Bool { contentWidth >= 2 * Metric.minPanel + Space.section }
    var canPair: Bool { !largeText && fitsColumns }

    func panelWidth(paired: Bool) -> CGFloat {
        paired ? (contentWidth - Space.section) / 2 : contentWidth
    }

    func gridColumns(paired: Bool) -> Int {
        if largeText { return 1 }
        let available = panelWidth(paired: paired)
        if available >= 4 * Metric.minTile + 3 * Space.inset { return 4 }
        if available >= 2 * Metric.minTile + Space.inset { return 2 }
        return 1
    }
}

/// Text and accents on solid, grouped backgrounds. Glass uses system foreground styles.
struct ReadingInk {
    let accent, supporting: Int

    init(dark: Bool) {
        accent = dark ? 0xC6B9FF : 0x5035AE
        supporting = dark ? 0xC5C3D1 : 0x545160
    }
}
