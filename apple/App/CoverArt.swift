import Foundation
import SwiftUI

/// C1 has no cover URLs. Keep the offline artwork in the view, outside the shared book data.
struct CoverArt: View {
    let sourceKey: String
    let comicID: String

    var body: some View {
        Canvas(opaque: true) { context, size in
            context.scaleBy(x: size.width / 120, y: size.height / 160)
            let art = Landscape(context: context)
            switch (sourceKey, comicID) {
            case ("source_a", "42"): art.journey()
            case ("source_a", "57"): art.storm()
            case ("source_a", "31"): art.harbor()
            case ("source_a", "90"): art.flight()
            case ("source_b", "42"): art.letter()
            case ("source_b", "18"): art.rain()
            case ("source_b", "66"): art.flowers()
            case ("source_b", "11"): art.station()
            default: art.sky(0x8376be, 0x322c61)
            }
        }
        .clipped()
        .accessibilityHidden(true)
    }
}

private struct Landscape {
    let context: GraphicsContext
    typealias Ink = UInt32
    typealias Point = (CGFloat, CGFloat)

    private func color(_ rgb: Ink) -> Color {
        Color(red: Double(rgb >> 16) / 255, green: Double(rgb >> 8 & 255) / 255, blue: Double(rgb & 255) / 255)
    }

    func sky(_ inks: Ink...) {
        let gradient = Gradient(colors: inks.map(color))
        context.fill(
            Path(CGRect(x: 0, y: 0, width: 120, height: 160)),
            with: .linearGradient(gradient, startPoint: .zero, endPoint: CGPoint(x: 0, y: 160))
        )
    }

    private func rect(_ ink: Ink, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        context.fill(Path(CGRect(x: x, y: y, width: w, height: h)), with: .color(color(ink)))
    }

    private func disc(_ ink: Ink, _ x: CGFloat, _ y: CGFloat, _ r: CGFloat) {
        let bounds = CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r)
        context.fill(Path(ellipseIn: bounds), with: .color(color(ink)))
    }

    private func shape(_ ink: Ink, _ points: Point...) {
        let path = Path { p in
            for (i, point) in points.enumerated() {
                let vertex = CGPoint(x: point.0, y: point.1)
                if i == 0 { p.move(to: vertex) } else { p.addLine(to: vertex) }
            }
            p.closeSubpath()
        }
        context.fill(path, with: .color(color(ink)))
    }

    private func gulls(_ ink: Ink, _ x: CGFloat, _ y: CGFloat) {
        for (dx, dy, r): (CGFloat, CGFloat, CGFloat) in [(0, 0, 6), (11, -7, 3), (-6, -10, 2)] {
            let a = x + dx
            let b = y + dy
            shape(ink, (a - r, b - r / 3), (a, b), (a + r, b - r / 2), (a, b + r / 3))
        }
    }

    private func pines(_ ink: Ink, _ x: CGFloat, _ y: CGFloat, _ h: CGFloat) {
        for i in 0..<10 {
            let a = x + CGFloat(i) * 6
            let top = y - h * CGFloat(4 + i * 7 % 9) / 12
            shape(ink, (a - 7, y), (a, top), (a + 7, y))
        }
    }

    private func train(_ x: CGFloat, _ y: CGFloat, _ paint: Ink) {
        for i in 0..<3 {
            let left = x + CGFloat(i * 32)
            rect(0x373050, left, y, 31, 12)
            rect(paint, left, y + 1, 31, 10)
            rect(0xffeec7, left, y + 7, 31, 1)
            for j in 0..<5 { rect(0x413458, left + 2 + CGFloat(j * 6), y + 2, 4, 4) }
        }
        rect(0x342949, 0, y + 12, 120, 4)
    }

    func journey() {
        sky(0x5643a3, 0xde829e, 0xffaf69, 0xffde95, 0xd66991)
        disc(0xfff3b4, 78, 62, 29)
        shape(0xffb68d, (0, 51), (32, 42), (81, 45), (23, 47))
        shape(0xffd290, (120, 59), (64, 61), (120, 53))
        gulls(0x553067, 36, 32)
        shape(0xba668b, (0, 63), (27, 75), (52, 59), (81, 79), (120, 66), (120, 93), (0, 93))
        shape(0x754885, (0, 71), (44, 87), (59, 80), (83, 88), (120, 72), (120, 96), (0, 96))
        for i in 0..<9 {
            let y = 97 + CGFloat(i * 6)
            let w = CGFloat(5 + (i * 13) % 27)
            rect(0xffefad, 78 - w / 2, y, w, 1)
        }
        shape(0x492b5e, (0, 90), (22, 93), (65, 94), (120, 90), (65, 95), (22, 94))
        rect(0x492b5e, 20, 86, 1.3, 20)
        rect(0x492b5e, 16, 89, 10, 1.2)
        train(14, 102, 0xe54844)
        for i in 0..<4 { rect(0x342949, 12 + CGFloat(i * 32), 118, 5, 44) }
        shape(0x392858, (0, 120), (55, 151), (120, 131), (120, 160), (0, 160))
        pines(0x241d44, 0, 160, 53)
        pines(0x241d44, 70, 160, 34)
    }

    func letter() {
        sky(0x78d1cc, 0xfff5c8, 0x93d8bb)
        disc(0xffcf69, 36, 52, 20)
        gulls(0x28726e, 63, 34)
        shape(0x75b2a0, (0, 53), (32, 73), (75, 48), (104, 64), (120, 62), (120, 91), (0, 91))
        shape(0x318885, (0, 65), (32, 84), (60, 77), (79, 83), (120, 56), (120, 106), (0, 106))
        shape(0x126266, (0, 79), (74, 109), (120, 83), (120, 160), (0, 160))
        shape(
            0x8fdac0, (0, 99), (85, 107), (50, 117), (111, 138), (69, 160),
            (24, 160), (82, 139), (38, 118), (71, 108))
        pines(0x0a404d, 0, 139, 46)
        pines(0x0a404d, 82, 160, 69)
        shape(0x0a404d, (0, 121), (47, 137), (61, 160), (0, 160))
        shape(0xfffbee, (17, 67), (101, 32), (63, 86), (52, 71), (43, 79), (39, 68))
        shape(0xf48753, (39, 68), (101, 32), (43, 79))
        shape(0xc34734, (43, 79), (49, 66), (53, 71))
    }

    func storm() {
        sky(0x162444, 0x27adae, 0xc0f2d5, 0x195883)

        for i in 0..<6 {
            var spiral = Path()
            for j in 0...42 {
                let angle = CGFloat(i) * .pi / 3 + CGFloat(j) * 0.053
                let radius = 15 + CGFloat(j * j) / 25
                let point = CGPoint(x: 55 + cos(angle) * radius, y: 62 + sin(angle) * radius * 0.86)
                if j == 0 { spiral.move(to: point) } else { spiral.addLine(to: point) }
            }
            context.stroke(spiral, with: .color(color(i.isMultiple(of: 2) ? 0x78e4d7 : 0x277592)), lineWidth: 6)
        }
        disc(0xebffe2, 55, 62, 14)
        shape(0xffffff, (42, 115), (66, 74), (66, 115))
        shape(0xfca342, (69, 82), (83, 115), (69, 115))
        shape(0x132848, (35, 117), (91, 117), (75, 129), (46, 129))
        shape(0xd5f4e0, (0, 99), (50, 125), (120, 96), (120, 127), (0, 137))
        shape(0x167795, (0, 103), (53, 126), (120, 103), (120, 160), (0, 160))
        shape(0x35b9b8, (0, 107), (36, 124), (59, 132), (98, 119), (55, 143), (0, 135))
        shape(0x10365c, (0, 136), (53, 145), (120, 113), (120, 160), (0, 160))
    }

    func harbor() {
        sky(0x304767, 0x97aaba, 0xf8c58e, 0x456889)
        disc(0xffe7a5, 20, 82, 17)
        gulls(0x2d4057, 34, 66)
        shape(0x687d92, (0, 83), (40, 97), (66, 80), (103, 97), (120, 94), (120, 103), (0, 103))
        shape(0xffdda4, (0, 24), (85, 47), (85, 54), (0, 59))
        rect(0x29374c, 75, 44, 20, 15)
        rect(0xffecaa, 77, 47, 16, 7)
        shape(0xbb4841, (71, 44), (85, 33), (99, 44))
        shape(0xffeedd, (77, 59), (93, 59), (100, 126), (70, 126))
        shape(0xd74439, (75, 78), (95, 78), (97, 94), (73, 94))
        rect(0x29374c, 72, 56, 26, 4)
        rect(0x41394a, 82, 108, 6, 15)
        for i in 0..<8 { rect(0xffcb8e, 10 + CGFloat(i * 9 % 11), 105 + CGFloat(i * 5), 12, 1) }
        shape(0x23384d, (0, 154), (39, 136), (58, 121), (102, 117), (120, 101), (120, 160), (0, 160))
    }

    private func city(_ ink: Ink, _ base: CGFloat) {
        for i in 0..<12 {
            let x = CGFloat(i * 10)
            let y = base - CGFloat((i * 7 + Int(base)) % 11 * 3)
            rect(ink, x, y, 10, 161 - y)
            for j in 0..<3 { rect(0xffcb99, x + 2, y + 3 + CGFloat(j * 6), 4, 1.5) }
        }
    }

    func flight() {
        sky(0x1a174a, 0x5045a3, 0xfa9e95, 0xffbf74)
        for i in 0..<38 { disc(0xfff8de, CGFloat(i * 19 % 120), CGFloat((i * i * 7 + i * 13) % 71), 0.6) }
        disc(0xf1e7ff, 35, 45, 18)
        shape(0xffd3cb, (0, 110), (80, 61), (0, 116))
        shape(0xffe8da, (0, 123), (80, 64), (0, 125))
        shape(
            0x211b48, (69, 67), (63, 62), (66, 60), (74, 61), (80, 57),
            (63, 47), (68, 45), (89, 52), (105, 44), (105, 47), (92, 57),
            (89, 78), (84, 80), (84, 61), (76, 66), (73, 73), (70, 73))
        city(0x584578, 139)
        city(0x251c45, 159)
    }

    func rain() {
        sky(0x304062, 0x8673b3, 0xe0b4cc)
        disc(0xedcfb1, 94, 90, 26)
        city(0x635e87, 115)
        city(0x3d426f, 135)
        for i in 0..<80 {
            let x = CGFloat(i * 37 % 120)
            let y = CGFloat(i * 67 % 132)
            shape(0xc4c4ed, (x, y), (x - 2, y + 8), (x - 1, y + 7))
        }
        rect(0x282649, 0, 135, 120, 25)
        disc(0x262547, 59, 88, 10)
        shape(
            0x262547, (51, 93), (66, 93), (73, 102), (80, 125), (71, 126),
            (72, 138), (39, 138), (45, 115), (39, 114), (47, 100))
        shape(0xc82b49, (50, 94), (68, 94), (73, 99), (85, 100), (107, 97), (91, 104), (55, 100))
        rect(0x262547, 58, 37, 2, 60)
        let canopy = Path { path in
            path.move(to: CGPoint(x: 7, y: 79))
            path.addCurve(
                to: CGPoint(x: 111, y: 79), control1: CGPoint(x: 15, y: 30),
                control2: CGPoint(x: 99, y: 27))
        }
        context.fill(canopy, with: .color(color(0x9f213f)))
        shape(0xff5951, (7, 79), (20, 57), (37, 46), (59, 40), (37, 72))
        shape(0xf73740, (37, 72), (59, 40), (81, 72), (59, 76))
        shape(0xdb2039, (81, 72), (59, 40), (84, 46), (103, 61), (111, 79))
        for i in 0..<5 { rect(0x705583, 26 + CGFloat(i * 13 % 23), 137 + CGFloat(i * 4), 53, 1) }
    }

    func flowers() {
        sky(0xf47683, 0xffd589, 0x398373)
        disc(0xffefa9, 78, 59, 27)
        for x in stride(from: -60, to: 180, by: 36) {
            let a = CGFloat(x)
            shape(0x475852, (a, 100), (a + 60, 0), (a + 63, 0), (a + 3, 100))
        }
        rect(0x475852, 0, 35, 120, 3)
        rect(0x475852, 0, 79, 120, 3)
        for i in 0..<20 {
            let x = CGFloat(i * 23 % 130)
            let y = CGFloat(54 + i * 17 % 84)
            let green: Ink = i.isMultiple(of: 2) ? 0x226157 : 0x124741
            shape(green, (x, y), (x + 14, y + 27), (x + 5, 160), (x - 16, 160), (x - 10, y + 35))
        }
        for (x, y, r): (CGFloat, CGFloat, CGFloat) in [
            (15, 70, 10), (55, 100, 15), (104, 74, 12), (20, 144, 14), (97, 135, 16),
        ] {
            for i in 0..<5 {
                let angle = CGFloat(i) * 2 * .pi / 5
                disc(x < 55 ? 0xfff6d3 : 0xff8695, x + r * cos(angle), y + r * sin(angle), r * 0.76)
            }
            disc(0xffbf46, x, y, r * 0.61)
            disc(0xee743c, x, y, r * 0.28)
        }
    }

    func station() {
        sky(0x1586cb, 0x78ddf4, 0xffe7b1)
        for x in stride(from: -5, to: 95, by: 8) {
            let r = CGFloat(20 - abs(38 - x) / 3)
            disc(0xfffce8, CGFloat(x), 65 - r, r)
        }
        shape(0x489c77, (0, 69), (43, 82), (97, 59), (120, 70), (120, 104), (0, 104))
        rect(0xc9bc49, 0, 88, 120, 72)
        train(-7, 93, 0xffb243)
        for i in 0..<3 {
            let y = CGFloat(i * 8)
            shape(0x174354, (0, y), (120, y + 36), (120, y + 37))
        }
        rect(0x153f4f, 87, 12, 4, 148)
        rect(0x153f4f, 72, 27, 34, 3)
        shape(0xf9be26, (61, 46), (65, 38), (116, 68), (112, 76))
        shape(0xf9be26, (61, 68), (112, 38), (116, 46), (65, 76))
        for x: CGFloat in [78, 100] {
            disc(0x17394b, x, 83, 11)
            disc(x == 78 ? 0xff5548 : 0x60738b, x, 83, 6)
        }
        gulls(0x174354, 46, 28)
        for i in 0..<16 {
            let x = CGFloat(i) * 4
            let y = 120 - CGFloat(i * 5 % 14)
            shape(0x51753e, (x, 150), (x - 5, y), (x + 7, 143))
        }
        shape(0x164053, (0, 147), (120, 113), (120, 160), (0, 160))
    }
}
