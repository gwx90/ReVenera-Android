import SwiftUI

/// The empty library has its own illustration, independent of the example books.
struct WelcomeArt: View {
    var body: some View {
        Canvas { context, size in
            let scale = min(size.width / 320, size.height / 160)
            context.translateBy(x: size.width / 2, y: size.height / 2)
            context.scaleBy(x: scale, y: scale)
            context.translateBy(x: -160, y: -80)
            let violet = Color(red: 0.32, green: 0.20, blue: 0.68)
            let peach = Color(red: 1, green: 0.62, blue: 0.42)
            func wash(_ colors: [Color], _ y: CGFloat, _ end: CGFloat) -> GraphicsContext.Shading {
                .linearGradient(Gradient(colors: colors), startPoint: CGPoint(x: 0, y: y),
                                endPoint: CGPoint(x: 0, y: end))
            }
            func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> Path {
                Path(ellipseIn: CGRect(x: x-r, y: y-r, width: 2*r, height: 2*r))
            }
            context.fill(circle(160, 86, 78), with: wash([violet.opacity(0.20), peach.opacity(0.04)], 8, 140))
            context.fill(circle(178, 58, 30), with: wash([.yellow, peach], 28, 88))
            context.fill(Path(ellipseIn: CGRect(x: 40, y: 133, width: 240, height: 12)),
                         with: .color(violet.opacity(0.14)))
            for side in [-1.0, 1.0] as [CGFloat] {
                var page = context
                page.translateBy(x: 160, y: 137)
                page.scaleBy(x: side, y: 1)
                var cover = Path()
                cover.move(to: .zero)
                cover.addQuadCurve(to: CGPoint(x: 104, y: -8), control: CGPoint(x: 36, y: -14))
                cover.addLine(to: CGPoint(x: 88, y: -68))
                cover.addQuadCurve(to: CGPoint(x: 0, y: -56), control: CGPoint(x: 44, y: -76))
                cover.closeSubpath()
                page.fill(cover, with: .color(violet))
                var sheet = Path()
                sheet.move(to: CGPoint(x: 0, y: -6))
                sheet.addQuadCurve(to: CGPoint(x: 94, y: -16), control: CGPoint(x: 32, y: -23))
                sheet.addLine(to: CGPoint(x: 78, y: -78))
                sheet.addQuadCurve(to: CGPoint(x: 0, y: -56), control: CGPoint(x: 36, y: -89))
                sheet.closeSubpath()
                page.fill(sheet, with: wash([.white, Color(red: 0.84, green: 0.82, blue: 1)], -74, -6))
                page.clip(to: sheet)
                for k in 0..<3 {
                    var hills = Path()
                    let y = CGFloat(k * 13 - 59)
                    hills.move(to: CGPoint(x: 0, y: y + side * 5))
                    hills.addLine(to: CGPoint(x: 36 + CGFloat(k) * 12, y: y - side * 8 - 10))
                    hills.addLine(to: CGPoint(x: 100, y: y + side * 4))
                    hills.addLine(to: CGPoint(x: 100, y: 0))
                    hills.addLine(to: .zero)
                    page.fill(hills, with: .color([peach, .purple, violet][k].opacity(0.78)))
                }
            }
            var ribbon = Path()
            for point in [CGPoint(x: 200, y: 112), CGPoint(x: 216, y: 111), CGPoint(x: 222, y: 152),
                          CGPoint(x: 213, y: 146), CGPoint(x: 206, y: 154)] {
                if ribbon.isEmpty { ribbon.move(to: point) } else { ribbon.addLine(to: point) }
            }
            context.fill(ribbon, with: .color(peach))
            for (x, y, radius) in [(63, 43, 8), (97, 20, 4), (240, 30, 6), (268, 62, 4), (44, 86, 3)] {
                let r = CGFloat(radius)
                var star = Path()
                star.move(to: CGPoint(x: 0, y: -r))
                for (dx, dy) in [(r, 0), (0, r), (-r, 0), (0, -r)] {
                    star.addQuadCurve(to: CGPoint(x: dx, y: dy), control: .zero)
                }
                context.fill(star.offsetBy(dx: CGFloat(x), dy: CGFloat(y)), with: .color(violet.opacity(0.7)))
            }
        }
        .aspectRatio(2, contentMode: .fit)
    }
}
