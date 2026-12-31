import CoreText
import SwiftUI

/**
 * The web app's palette (`web/src/styles.css`), as the Android app has it in `Theme.kt`: neutral chrome, and colour in
 * small doses where it means something. Dark mode follows the system.
 *
 * Nonisolated because SwiftUI also resolves these colours off the main thread, while animating.
 */
nonisolated enum Theme {
    static let background = dynamic(0xFFFFFF, 0x0A0A0A)
    static let foreground = dynamic(0x0A0A0A, 0xFAFAFA)
    /** Cards and fields on the background. */
    static let surface = dynamic(0xF5F5F5, 0x171717)
    static let muted = dynamic(0x737373, 0xA1A1A1)
    static let primary = dynamic(0x111111, 0xF5F5F5)
    static let onPrimary = dynamic(0xFAFAFA, 0x171717)
    static let border = dynamic(0xE5E5E5, 0x232323)
    static let destructive = dynamic(0xE7000B, 0xFF6467)

    /** Money in: refunds here. */
    static let income = dynamic(0x168B49, 0x54C57A)

    /** `--hue-1` to `--hue-8`: tell categories and people apart (`Hues.swift`). */
    static let hues = [
        dynamic(0xC65954, 0xF28881), dynamic(0xC48225, 0xEFB062), dynamic(0x749331, 0xA4C665), dynamic(0x00906F, 0x5FC8A6),
        dynamic(0x0091AD, 0x4DC3DD), dynamic(0x4072C5, 0x7EABF6), dynamic(0x8959BA, 0xBE95EC), dynamic(0xC0558D, 0xEE8DBD),
    ]

    private static func dynamic(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(rgb: dark) : UIColor(rgb: light) })
    }
}

nonisolated private extension UIColor {
    convenience init(rgb: UInt32) {
        self.init(
            red: CGFloat(rgb >> 16 & 0xFF) / 255, green: CGFloat(rgb >> 8 & 0xFF) / 255, blue: CGFloat(rgb & 0xFF) / 255, alpha: 1
        )
    }
}

/** Geist for text and Geist Mono for amounts, the web's faces. Sizes follow the user's text size setting. */
enum AppFont {
    static let headline = Font.custom("Geist", size: 24, relativeTo: .title2).weight(.bold)
    static let title = Font.custom("Geist", size: 17, relativeTo: .headline).weight(.medium)
    static let body = Font.custom("Geist", size: 16, relativeTo: .body)
    static let label = Font.custom("Geist", size: 13, relativeTo: .footnote).weight(.medium)
    static let small = Font.custom("Geist", size: 13, relativeTo: .footnote)

    static let amount = Font.custom("Geist Mono", size: 15, relativeTo: .body)
    static let amountLarge = Font.custom("Geist Mono", size: 19, relativeTo: .title3)

    /** Registered here rather than in Info.plist, so the plist stays generated. */
    static func register() {
        for name in ["Geist-Variable", "GeistMono-Variable"] {
            guard let url = Bundle.main.url(forResource: name, withExtension: "ttf") else {
                assertionFailure("Missing font \(name)")
                continue
            }
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        }
        // SwiftUI has no way to set the font of navigation titles.
        let bar = UINavigationBar.appearance()
        bar.largeTitleTextAttributes = [.font: uiFont(size: 28, weight: .bold, style: .largeTitle)]
        bar.titleTextAttributes = [.font: uiFont(size: 17, weight: .semibold, style: .headline)]
    }

    private static func uiFont(size: CGFloat, weight: UIFont.Weight, style: UIFont.TextStyle) -> UIFont {
        let descriptor = UIFontDescriptor(fontAttributes: [
            .family: "Geist", .traits: [UIFontDescriptor.TraitKey.weight: weight],
        ])
        return UIFontMetrics(forTextStyle: style).scaledFont(for: UIFont(descriptor: descriptor, size: size))
    }
}
