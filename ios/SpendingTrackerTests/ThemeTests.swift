import SwiftUI
import Testing
@testable import SpendingTracker

struct ThemeTests {
    /** SwiftUI's animations resolve colours on a render thread; an actor-isolated provider would crash there. */
    @concurrent @Test func coloursResolveOffTheMainThread() async {
        #expect(pthread_main_np() == 0)
        let foreground = UIColor(Theme.foreground)
        let light = foreground.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light))
        let dark = foreground.resolvedColor(with: UITraitCollection(userInterfaceStyle: .dark))
        #expect(light != dark)
    }

    @MainActor @Test func theFontsAreBundledAndRegistered() {
        for name in ["Geist-Regular", "GeistMono-Regular"] {
            #expect(UIFont(name: name, size: 12) != nil, "\(name)")
        }
    }
}
