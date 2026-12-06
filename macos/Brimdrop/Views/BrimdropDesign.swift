import AppKit
import CoreGraphics
import Foundation
import SwiftUI

// MARK: - Brimdrop Design Tokens (Precision Industrial / Native macOS Sonoma & Sequoia)

public enum Brim {
    // MARK: Brand & Semantic Colors

    /// Display orange (#FF4D1A) for shapes, brand mark, progress bar, drop outline, offer urgency.
    /// Never use for body or button text on white/light backgrounds.
    public static let accent = Color(red: 1.0, green: 0.302, blue: 0.102)

    /// High-contrast orange fill (#D63A0A) for primary filled buttons with white label (4.7:1 WCAG AA).
    public static let accentFill = Color(red: 0.839, green: 0.227, blue: 0.039)

    /// Adaptive orange text/icon accent (#D63A0A light / #FF6A3D dark, >= 4.7:1).
    public static let accentText = adaptiveColor(
        light: NSColor(srgbRed: 0.839, green: 0.227, blue: 0.039, alpha: 1.0),
        dark: NSColor(srgbRed: 1.0, green: 0.416, blue: 0.239, alpha: 1.0)
    )

    /// Live connected / verified / healthy battery emerald (#059669 light / #10B981 dark).
    public static let emerald = adaptiveColor(
        light: NSColor(srgbRed: 0.020, green: 0.588, blue: 0.412, alpha: 1.0),
        dark: NSColor(srgbRed: 0.063, green: 0.725, blue: 0.506, alpha: 1.0)
    )

    /// Waiting-for-accept / connecting / OTP shield amber (#D97706 light / #F59E0B dark).
    public static let amber = adaptiveColor(
        light: NSColor(srgbRed: 0.851, green: 0.467, blue: 0.024, alpha: 1.0),
        dark: NSColor(srgbRed: 0.961, green: 0.620, blue: 0.043, alpha: 1.0)
    )

    /// Peer link / clipboard / diagnostic cyan (#0891B2 light / #06B6D4 dark).
    public static let cyan = adaptiveColor(
        light: NSColor(srgbRed: 0.031, green: 0.569, blue: 0.698, alpha: 1.0),
        dark: NSColor(srgbRed: 0.024, green: 0.714, blue: 0.831, alpha: 1.0)
    )

    /// Direct reachable cobalt (#2563EB light / #3B82F6 dark).
    public static let cobalt = adaptiveColor(
        light: NSColor(srgbRed: 0.145, green: 0.388, blue: 0.922, alpha: 1.0),
        dark: NSColor(srgbRed: 0.231, green: 0.510, blue: 0.965, alpha: 1.0)
    )

    /// Destructive / Stop ringing / Transfer error crimson (#DC2626 light / #EF4444 dark).
    public static let danger = adaptiveColor(
        light: NSColor(srgbRed: 0.863, green: 0.149, blue: 0.149, alpha: 1.0),
        dark: NSColor(srgbRed: 0.937, green: 0.267, blue: 0.267, alpha: 1.0)
    )

    // MARK: Layered Elevation Surfaces

    /// Settings right-hand detail canvas background (cool alabaster / obsidian graphite).
    public static let canvasBackground = adaptiveColor(
        light: NSColor(srgbRed: 0.961, green: 0.969, blue: 0.980, alpha: 1.0),
        dark: NSColor(srgbRed: 0.086, green: 0.098, blue: 0.118, alpha: 1.0)
    )

    /// Elevated card islands over popover vibrancy or Settings canvas.
    public static let surfaceCard = adaptiveColor(
        light: NSColor.white.withAlphaComponent(0.76),
        dark: NSColor.white.withAlphaComponent(0.055)
    )

    /// Raised interactive controls (pills, triggers, hero wells).
    public static let surfaceCardElevated = adaptiveColor(
        light: NSColor.white.withAlphaComponent(0.95),
        dark: NSColor.white.withAlphaComponent(0.085)
    )

    /// Recessed surface well for drop zones, icon sockets, and progress tracks.
    public static let surfaceWell = adaptiveColor(
        light: NSColor(srgbRed: 0.059, green: 0.090, blue: 0.165, alpha: 0.045),
        dark: NSColor.black.withAlphaComponent(0.24)
    )

    /// 0.5pt top-edge inner specular highlight on cards and raised buttons.
    public static let specularTop = adaptiveColor(
        light: NSColor.white.withAlphaComponent(0.85),
        dark: NSColor.white.withAlphaComponent(0.10)
    )

    /// Crisp subtle card border.
    public static let borderSubtle = adaptiveColor(
        light: NSColor.black.withAlphaComponent(0.08),
        dark: NSColor.white.withAlphaComponent(0.09)
    )

    /// Quiet flat fill for subtle hover rows and secondary pills.
    public static let fillQuiet = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.048),
        dark: NSColor.labelColor.withAlphaComponent(0.068)
    )

    /// Hover state over quiet fills or plain rows.
    public static let fillHover = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.085),
        dark: NSColor.labelColor.withAlphaComponent(0.115)
    )

    /// Pressed state over quiet fills.
    public static let fillPressed = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.13),
        dark: NSColor.labelColor.withAlphaComponent(0.16)
    )

    /// Crisp 0.5pt hairline divider.
    public static let hairline = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.08),
        dark: NSColor.labelColor.withAlphaComponent(0.10)
    )

    // MARK: 4pt Spacing Grid

    public static let sp4: CGFloat = 4
    public static let sp8: CGFloat = 8
    public static let sp12: CGFloat = 12
    public static let sp16: CGFloat = 16

    // MARK: Popover Dimensions

    public static let popoverWidth: CGFloat = 376
    public static let popoverMaxHeight: CGFloat = 620

    // MARK: Motion (Honors Reduce Motion)

    public static func snap(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.84)
    }

    public static func fade(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .easeOut(duration: 0.14)
    }

    private static func adaptiveColor(light: NSColor, dark: NSColor) -> Color {
        Color(nsColor: NSColor(name: nil) { appearance in
            appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light
        })
    }
}

// MARK: - Shared Structural Primitives

struct BrimDivider: View {
    var leadingInset: CGFloat = 0

    var body: some View {
        Rectangle()
            .fill(Brim.hairline)
            .frame(height: 0.5)
            .padding(.leading, leadingInset)
    }
}

struct BrimSectionLabel: View {
    let title: String

    var body: some View {
        Text(title.uppercased())
            .font(.system(size: 10.5, weight: .semibold))
            .tracking(0.65)
            .foregroundStyle(.secondary)
    }
}

struct BrimSectionHeader<Trailing: View>: View {
    let title: String
    var count: Int? = nil
    @ViewBuilder var trailing: () -> Trailing

    init(
        _ title: String,
        count: Int? = nil,
        @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() }
    ) {
        self.title = title
        self.count = count
        self.trailing = trailing
    }

    var body: some View {
        HStack(spacing: 6) {
            Text(title.uppercased())
                .font(.system(size: 10.5, weight: .semibold))
                .tracking(0.65)
                .foregroundStyle(.secondary)

            if let count, count > 0 {
                Text("\(count)")
                    .font(.system(size: 10, weight: .semibold).monospacedDigit())
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 5)
                    .padding(.vertical, 1)
                    .background(Brim.fillQuiet, in: Capsule())
            }

            Spacer(minLength: 4)

            trailing()
        }
    }
}

/// Live status indicator dot with a refined concentric breathing ring when active.
struct BrimPulsingDot: View {
    let color: Color
    var size: CGFloat = 7
    var isPulsing: Bool = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        ZStack {
            if isPulsing && !reduceMotion {
                Circle()
                    .fill(color.opacity(pulse ? 0.0 : 0.42))
                    .frame(width: size * (pulse ? 2.25 : 1.0), height: size * (pulse ? 2.25 : 1.0))
                    .animation(.easeOut(duration: 1.7).repeatForever(autoreverses: false), value: pulse)
            }
            Circle()
                .fill(color)
                .frame(width: size, height: size)
        }
        .frame(width: size * 2.2, height: size * 2.2)
        .onAppear {
            if isPulsing && !reduceMotion {
                pulse = true
            }
        }
        .onChange(of: isPulsing) { _, active in
            pulse = active && !reduceMotion
        }
    }
}

/// Precision 5pt capsule progress track supporting determinate fill and smooth animated indeterminate pulse.
struct BrimProgressTrack: View {
    var progress: Double? = nil
    var tint: Color = Brim.accent
    var height: CGFloat = 5

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shimmerPhase: CGFloat = -0.35

    var body: some View {
        GeometryReader { geo in
            let width = max(1, geo.size.width)
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Brim.surfaceWell)

                if let progress {
                    let clamped = min(max(progress, 0.02), 1.0)
                    Capsule()
                        .fill(tint)
                        .frame(width: max(height, width * clamped))
                        .animation(Brim.fade(reduceMotion: reduceMotion), value: clamped)
                } else {
                    let segmentWidth = max(28, width * 0.34)
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: [tint.opacity(0.25), tint, tint.opacity(0.25)],
                                startPoint: .leading,
                                endPoint: .trailing
                            )
                        )
                        .frame(width: segmentWidth)
                        .offset(x: reduceMotion ? (width - segmentWidth) * 0.5 : shimmerPhase * width)
                        .onAppear {
                            guard !reduceMotion else { return }
                            shimmerPhase = -0.35
                            withAnimation(.easeInOut(duration: 1.25).repeatForever(autoreverses: true)) {
                                shimmerPhase = 0.72
                            }
                        }
                }
            }
            .clipShape(Capsule())
        }
        .frame(height: height)
    }
}

/// Tinted SF Symbol icon well used across Settings cards and Hero strips.
struct BrimIconWell: View {
    let systemName: String
    let tint: Color
    var size: CGFloat = 28
    var iconSize: CGFloat = 13

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.25, style: .continuous)
                .fill(tint.opacity(0.13))
            RoundedRectangle(cornerRadius: size * 0.25, style: .continuous)
                .strokeBorder(tint.opacity(0.22), lineWidth: 0.5)
            Image(systemName: systemName)
                .font(.system(size: iconSize, weight: .semibold))
                .foregroundStyle(tint)
        }
        .frame(width: size, height: size)
    }
}

/// Elevated layered card container with crisp border + subtle top-edge specular hairline.
struct BrimSettingsCard<Content: View>: View {
    var cornerRadius: CGFloat = 12
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            content()
        }
        .background {
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .fill(Brim.surfaceCard)
        }
        .overlay {
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .strokeBorder(
                    LinearGradient(
                        colors: [Brim.specularTop, Brim.borderSubtle],
                        startPoint: .top,
                        endPoint: .bottom
                    ),
                    lineWidth: 0.75
                )
        }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

struct BrimSettingsPaneHeader: View {
    let title: String
    let subtitle: String

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title)
                .font(.system(size: 20, weight: .semibold))
                .tracking(-0.3)
                .foregroundStyle(.primary)
            Text(subtitle)
                .font(.system(size: 12.5))
                .foregroundStyle(.secondary)
        }
    }
}

struct BrimSettingsSectionHeader: View {
    let title: String

    var body: some View {
        Text(title.uppercased())
            .font(.system(size: 10.5, weight: .semibold))
            .tracking(0.65)
            .foregroundStyle(.secondary)
            .padding(.leading, 4)
    }
}

struct BrimSettingsRow<Trailing: View>: View {
    let icon: String
    let tint: Color
    let title: String
    let subtitle: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 12) {
            BrimIconWell(systemName: icon, tint: tint)

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.primary)
                Text(subtitle)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            Spacer(minLength: 12)

            trailing()
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }
}

// MARK: - Tactile Button Styles

/// Elevated surface trigger tile used for Drop Zone actions & quick actions.
struct BrimTileButtonStyle: ButtonStyle {
    var isActive: Bool = false
    var height: CGFloat = 34
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(isActive ? Brim.accentText : .primary)
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        isActive ? Brim.accent.opacity(0.45) : (isHovered ? Brim.borderSubtle.opacity(1.5) : Brim.borderSubtle),
                        lineWidth: isActive ? 1.0 : 0.75
                    )
            }
            .shadow(color: Color.black.opacity(isHovered ? 0.08 : 0.04), radius: isHovered ? 3 : 1.5, y: 1)
            .opacity(isEnabled ? 1.0 : 0.42)
            .scaleEffect(configuration.isPressed ? 0.985 : 1.0)
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        if isActive {
            return Brim.accent.opacity(isPressed ? 0.18 : 0.12)
        }
        if isPressed {
            return Brim.fillPressed
        }
        return isHovered ? Brim.surfaceCardElevated : Brim.surfaceCard
    }
}

/// Compact tactile surface pill button (replaces generic stock `.bordered` controls).
struct BrimPillButtonStyle: ButtonStyle {
    var tone: Tone = .neutral
    var compact: Bool = false
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    enum Tone {
        case neutral
        case accent
        case danger
    }

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: compact ? 11.5 : 12, weight: .medium))
            .foregroundStyle(foregroundColor)
            .padding(.horizontal, compact ? 9 : 11)
            .frame(height: compact ? 24 : 28)
            .background {
                RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous)
                    .strokeBorder(borderColor, lineWidth: 0.75)
            }
            .opacity(isEnabled ? 1.0 : 0.42)
            .scaleEffect(configuration.isPressed ? 0.98 : 1.0)
            .contentShape(RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private var foregroundColor: Color {
        switch tone {
        case .neutral: return .primary
        case .accent: return Brim.accentText
        case .danger: return Brim.danger
        }
    }

    private var borderColor: Color {
        switch tone {
        case .neutral: return Brim.borderSubtle
        case .accent: return Brim.accent.opacity(0.35)
        case .danger: return Brim.danger.opacity(0.32)
        }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        switch tone {
        case .neutral:
            if isPressed { return Brim.fillPressed }
            return isHovered ? Brim.surfaceCardElevated : Brim.surfaceCard
        case .accent:
            return Brim.accent.opacity(isPressed ? 0.22 : (isHovered ? 0.16 : 0.11))
        case .danger:
            return Brim.danger.opacity(isPressed ? 0.20 : (isHovered ? 0.14 : 0.08))
        }
    }
}

/// Borderless icon button with subtle hover well and optional active pill tint (28×28 hit target).
struct BrimIconButtonStyle: ButtonStyle {
    var isTinted: Bool = false
    var activeTint: Color = Brim.accent
    var size: CGFloat = 28
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: size, height: size)
            .foregroundStyle(isTinted ? activeTint : (isHovered ? .primary : .secondary))
            .background {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                if isTinted {
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .strokeBorder(activeTint.opacity(0.35), lineWidth: 0.85)
                }
            }
            .opacity(isEnabled ? 1.0 : 0.38)
            .scaleEffect(configuration.isPressed ? 0.94 : 1.0)
            .contentShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        if isTinted {
            return activeTint.opacity(isPressed ? 0.22 : (isHovered ? 0.18 : 0.14))
        }
        if isPressed {
            return Brim.fillPressed
        }
        return isHovered ? Brim.fillHover : Color.clear
    }
}

/// Solid orange primary CTA button with guaranteed 4.7:1 white-on-#D63A0A contrast.
struct BrimPrimaryButtonStyle: ButtonStyle {
    var height: CGFloat = 32
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 14)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Brim.accentFill.opacity(configuration.isPressed ? 0.84 : (isHovered ? 0.93 : 1.0)))
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(Color.white.opacity(0.18), lineWidth: 0.5)
            }
            .opacity(isEnabled ? 1.0 : 0.45)
            .scaleEffect(configuration.isPressed ? 0.985 : 1.0)
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }
}

/// Full-height neutral secondary button paired with `BrimPrimaryButtonStyle` (e.g. Decline / Accept).
struct BrimSecondaryButtonStyle: ButtonStyle {
    var height: CGFloat = 32
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(.primary)
            .padding(.horizontal, 14)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(
                        configuration.isPressed
                            ? Brim.fillPressed
                            : (isHovered ? Brim.surfaceCardElevated : Brim.surfaceCard)
                    )
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
            }
            .opacity(isEnabled ? 1.0 : 0.45)
            .scaleEffect(configuration.isPressed ? 0.985 : 1.0)
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }
}

/// Compact relative timestamp formatter updated on a 60-second tick — never ticks every second.
public enum BrimTimeFormatter {
    public static func compactRelative(from date: Date, now: Date = Date()) -> String {
        let elapsed = max(0, Int(now.timeIntervalSince(date)))
        if elapsed < 60 {
            return "now"
        }
        let minutes = elapsed / 60
        if minutes < 60 {
            return "\(minutes)m"
        }
        let hours = minutes / 60
        if hours < 24 {
            return "\(hours)h"
        }
        let days = hours / 24
        return "\(days)d"
    }
}

// MARK: - Brand Bridge Mark (For Unpaired Header, Settings Sidebar & Pro Screen)

struct BrimBrandMark: View {
    var size: CGFloat = 40

    var body: some View {
        if let appIcon = NSApp.applicationIconImage {
            Image(nsImage: appIcon)
                .resizable()
                .interpolation(.high)
                .frame(width: size, height: size)
        } else {
            ZStack {
                RoundedRectangle(cornerRadius: size * 0.24, style: .continuous)
                    .fill(Brim.accent)
                Image(systemName: "iphone.and.arrow.forward")
                    .font(.system(size: size * 0.44, weight: .semibold))
                    .foregroundStyle(.white)
            }
            .frame(width: size, height: size)
        }
    }
}

// MARK: - Bespoke 18x18 Monochrome Template Menu-Bar Icon (M1 Cutout Bridge)

public enum BrimdropMenuBarIcon {
    /// Renders a razor-sharp 18×18pt true-monochrome template `NSImage` in the Device Bridge
    /// silhouette (solid phone pill + framed Mac display with negative-space knockout span bar).
    public static func render(state: FfiConnectionState) -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let image = NSImage(size: size, flipped: true) { _ in
            guard let ctx = NSGraphicsContext.current?.cgContext else {
                return false
            }

            let alpha: CGFloat
            switch state {
            case .connected:
                alpha = 1.0
            case .connecting, .reconnecting:
                alpha = 0.70
            case .idle, .stopped:
                alpha = 0.45
            }
            let ink = NSColor.black.withAlphaComponent(alpha).cgColor

            // 1. Left Android phone pill (solid)
            let phoneRect = CGRect(x: 1.4, y: 3.2, width: 3.9, height: 11.6)
            let phonePath = CGPath(roundedRect: phoneRect, cornerWidth: 1.45, cornerHeight: 1.45, transform: nil)
            ctx.setFillColor(ink)
            ctx.addPath(phonePath)
            ctx.fillPath()

            // 2. Right Mac display frame (stroked rounded rect)
            let macRect = CGRect(x: 8.3, y: 4.0, width: 7.7, height: 10.0)
            let macPath = CGPath(roundedRect: macRect, cornerWidth: 1.8, cornerHeight: 1.8, transform: nil)
            ctx.setStrokeColor(ink)
            ctx.setLineWidth(1.65)
            ctx.setLineJoin(.round)
            ctx.addPath(macPath)
            ctx.strokePath()

            // 3. Negative-space halo cutout around the span bar
            let cutoutRect = CGRect(x: 2.9, y: 6.45, width: 10.4, height: 5.1)
            let cutoutPath = CGPath(roundedRect: cutoutRect, cornerWidth: 2.55, cornerHeight: 2.55, transform: nil)
            ctx.saveGState()
            ctx.setBlendMode(.clear)
            ctx.addPath(cutoutPath)
            ctx.fillPath()
            ctx.restoreGState()

            // 4. Center horizontal span bridge pill
            let spanRect = CGRect(x: 4.0, y: 7.65, width: 8.2, height: 2.7)
            let spanPath = CGPath(roundedRect: spanRect, cornerWidth: 1.35, cornerHeight: 1.35, transform: nil)
            ctx.setFillColor(ink)
            ctx.addPath(spanPath)
            ctx.fillPath()

            return true
        }
        image.isTemplate = true
        return image
    }
}

// MARK: - Recent Photos Thumbnail Decoder

public enum BrimdropThumbnailDecoder {
    /// Decodes a base64 JPEG/PNG thumbnail string into an `NSImage`.
    public static func decodeImage(fromBase64 base64: String) -> NSImage? {
        let trimmed = base64.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              let data = Data(base64Encoded: trimmed, options: .ignoreUnknownCharacters),
              let image = NSImage(data: data),
              image.size.width > 0,
              image.size.height > 0
        else {
            return nil
        }
        return image
    }
}
