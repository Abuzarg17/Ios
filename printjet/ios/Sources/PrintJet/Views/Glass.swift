import SwiftUI

/*
 Liquid Glass on iOS 26 and later; iOS 17 to 25 keep the look they had.

 Every iOS 26 API PrintJet uses is in this file, behind #available, so the screens read the same
 for both. `#if compiler(>=6.2)` (Xcode 26 and later) keeps the file building with an older Xcode
 that has no iOS 26 SDK.
 */
enum LiquidGlass {
    /// The tab bar accessory can show and hide (iOS 26.1), so the print screen can step aside
    /// while its job runs and come back from the accessory.
    static var hasJobAccessory: Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.1, *) { return true }
        #endif
        return false
    }
}

extension View {
    /// The screen's one main action (Print, Print sheet): prominent glass, a filled button before iOS 26.
    @ViewBuilder
    func primaryActionStyle() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            buttonStyle(.glassProminent)
        } else {
            buttonStyle(.borderedProminent)
        }
        #else
        buttonStyle(.borderedProminent)
        #endif
    }

    /// Actions beside the main one: clear glass, a bordered button before iOS 26.
    @ViewBuilder
    func secondaryActionStyle() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            buttonStyle(.glass)
        } else {
            buttonStyle(.bordered)
        }
        #else
        buttonStyle(.bordered)
        #endif
    }

    /// A bar on the bottom edge, in thumb reach. On iOS 26 the content scrolls under it with the
    /// scroll edge effect; before, it sits on the bar material above a hairline.
    ///
    /// The edge effect is the hard one: the bar has text on it, and the hard style stays opaque
    /// enough to read it. (The soft one also renders see-through on iOS 27 for apps built with
    /// the iOS 26 SDK, Apple FB23086400.)
    @ViewBuilder
    func bottomBar<Bar: View>(@ViewBuilder _ bar: () -> Bar) -> some View {
        let content = bar()
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            scrollEdgeEffectStyle(.hard, for: .bottom)
                .safeAreaBar(edge: .bottom) { content }
        } else {
            safeAreaInset(edge: .bottom, spacing: 0) { MaterialBar(content: content) }
        }
        #else
        safeAreaInset(edge: .bottom, spacing: 0) { MaterialBar(content: content) }
        #endif
    }

    /// The tab bar shrinks while the content scrolls down (iOS 26, iPhone).
    @ViewBuilder
    func minimizingTabBar() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            tabBarMinimizeBehavior(.onScrollDown)
        } else {
            self
        }
        #else
        self
        #endif
    }

    /// [accessory] above the tab bar, or inline beside it when it has shrunk, while [isEnabled]
    /// (iOS 26.1 and later; nothing before).
    @ViewBuilder
    func tabAccessory<Accessory: View>(isEnabled: Bool, @ViewBuilder _ accessory: () -> Accessory) -> some View {
        let content = accessory()
        #if compiler(>=6.2)
        if #available(iOS 26.1, *) {
            tabViewBottomAccessory(isEnabled: isEnabled) { content }
        } else {
            self
        }
        #else
        self
        #endif
    }
}

/// Glass controls that sit together, drawn as one group so their glass matches and can blend
/// when they move. [spacing] is how close two shapes must be to merge: keep it below the gaps
/// between the controls so they stay apart at rest. A plain group before iOS 26.
struct GlassGroup<Content: View>: View {
    var spacing: CGFloat? = nil
    @ViewBuilder var content: Content

    var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) { content }
        } else {
            content
        }
        #else
        content
        #endif
    }
}

/// The bottom bar before iOS 26: a hairline and the system bar material.
private struct MaterialBar<Content: View>: View {
    var content: Content

    var body: some View {
        VStack(spacing: 0) {
            Divider()
            content
        }
        .background(.bar)
    }
}
