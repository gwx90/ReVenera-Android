import Foundation

// Test the same width and contrast rules the SwiftUI views use.
for width in 280...1600 {
    for large in [false, true] {
        let layout = ReadingLayout(width: CGFloat(width), largeText: large)
        precondition(layout.contentWidth + 2 * layout.margin <= CGFloat(width))
        precondition(layout.contentWidth <= 1024)
        precondition(layout.fitsColumns == (width >= 744))
        precondition(layout.canPair == (width >= 744 && !large))
        for paired in [false, true] where !paired || layout.canPair {
            let panel = layout.panelWidth(paired: paired)
            if paired { precondition(panel >= 336) }
            let count = layout.gridColumns(paired: paired)
            precondition([1, 2, 4].contains(count))
            if large { precondition(count == 1) }
            let cover = (panel - CGFloat(count - 1) * Space.inset) / CGFloat(count)
            precondition(count == 1 || cover >= 128)
        }
    }
}
precondition(ReadingLayout(width: 320, largeText: false).gridColumns(paired: false) == 2)
precondition(ReadingLayout(width: 1024, largeText: false).gridColumns(paired: true) == 2)
precondition(ReadingLayout(width: 1024, largeText: false).gridColumns(paired: false) == 4)
precondition(Metric.target >= 44)
for distance in [Space.tight, Space.related, Space.item, Space.inset, Space.section, Space.page] {
    precondition(distance.truncatingRemainder(dividingBy: 4) == 0)
}

func luminance(_ rgb: Int) -> Double {
    func linear(_ value: Int) -> Double {
        let c = Double(value & 255) / 255
        return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * linear(rgb >> 16) + 0.7152 * linear(rgb >> 8) + 0.0722 * linear(rgb)
}

var lowest = Double.infinity
for dark in [false, true] {
    let ink = ReadingInk(dark: dark)
    for rgb in [ink.accent, ink.supporting] {
        // The grouped list in a dark sheet is one level lighter than the shelf.
        for background in (dark ? [0x000000, 0x1C1C1E, 0x2C2C2E] : [0xFFFFFF, 0xF2F2F7]) {
            let a = luminance(rgb), b = luminance(background)
            lowest = min(lowest, (max(a, b) + 0.05) / (min(a, b) + 0.05))
        }
    }
}
precondition(lowest >= 4.5)
print(String(format: "Layout: 280...1600 pt, two text modes. Minimum solid-surface contrast %.2f:1", lowest))
