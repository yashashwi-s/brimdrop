import AppKit
import CoreGraphics
import Foundation
import SwiftUI

// MARK: - Brimdrop Design Tokens (Calm Apple-Native Monochrome)

public enum Brim {
    // MARK: Restrained Monochrome Palette

    /// High-contrast inverted monochrome CTA fill (#18181B light / #F4F4F5 dark).
    public static let primaryButtonBg = adaptiveColor(
        light: NSColor(srgbRed: 0.094, green: 0.094, blue: 0.106, alpha: 1.0),
        dark: NSColor(srgbRed: 0.957, green: 0.957, blue: 0.965, alpha: 1.0)
    )

    /// High-contrast inverted monochrome CTA text (#FFFFFF light / #111113 dark).
    public static let primaryButtonFg = adaptiveColor(
        light: NSColor.white,
        dark: NSColor(srgbRed: 0.067, green: 0.067, blue: 0.075, alpha: 1.0)
    )

    /// Quiet Apple system green — strictly for the tiny 6pt connected status dot.
    public static let statusOnline = Color(nsColor: .systemGreen).opacity(0.85)

    /// Quiet muted amber — strictly for tiny connecting/waiting dots.
    public static let statusWarning = Color(nsColor: .systemOrange).opacity(0.80)

    /// Quiet muted system red — strictly for destructive text/icons (never loud neon fills).
    public static let danger = Color(nsColor: .systemRed).opacity(0.88)

    // MARK: Neutral Layered Surfaces

    /// Settings right-hand detail canvas background (Apple alabaster / dark graphite).
    public static let canvasBackground = adaptiveColor(
        light: NSColor(srgbRed: 0.961, green: 0.961, blue: 0.969, alpha: 1.0),
        dark: NSColor(srgbRed: 0.086, green: 0.086, blue: 0.094, alpha: 1.0)
    )

    /// Quiet elevated card surface over popover vibrancy or Settings canvas.
    public static let surfaceCard = adaptiveColor(
        light: NSColor.white.withAlphaComponent(0.76),
        dark: NSColor.white.withAlphaComponent(0.048)
    )

    /// Raised interactive surface for hover/focused cards and buttons.
    public static let surfaceCardElevated = adaptiveColor(
        light: NSColor.white.withAlphaComponent(0.95),
        dark: NSColor.white.withAlphaComponent(0.085)
    )

    /// Subtle recessed well for icon sockets, progress tracks, and metric tiles.
    public static let surfaceWell = Color.primary.opacity(0.05)

    /// Crisp 0.5pt card border.
    public static let borderSubtle = Color.primary.opacity(0.10)

    /// Quiet flat fill for buttons and subtle rows.
    public static let fillQuiet = Color.primary.opacity(0.055)

    /// Hover state over quiet fills or plain rows.
    public static let fillHover = Color.primary.opacity(0.095)

    /// Pressed state over quiet fills.
    public static let fillPressed = Color.primary.opacity(0.135)

    /// Crisp 0.5pt hairline divider.
    public static let hairline = Color.primary.opacity(0.08)

    // MARK: 4pt Spacing Grid

    public static let sp4: CGFloat = 4
    public static let sp8: CGFloat = 8
    public static let sp12: CGFloat = 12
    public static let sp16: CGFloat = 16

    // MARK: Popover Dimensions

    public static let popoverWidth: CGFloat = 368
    public static let popoverMaxHeight: CGFloat = 620

    // MARK: Motion (Honors Reduce Motion)

    public static func snap(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.86)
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
            .tracking(0.55)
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
                .tracking(0.55)
                .foregroundStyle(.secondary)

            if let count, count > 0 {
                Text("\(count)")
                    .font(.system(size: 10, weight: .medium).monospacedDigit())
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

/// Sleek 3pt monochrome capsule progress track (determinate or subtle indeterminate shimmer).
struct BrimProgressTrack: View {
    var progress: Double? = nil
    var height: CGFloat = 3

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shimmerPhase: CGFloat = -0.35

    var body: some View {
        GeometryReader { geo in
            let width = max(1, geo.size.width)
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.primary.opacity(0.10))

                if let progress {
                    let clamped = min(max(progress, 0.02), 1.0)
                    Capsule()
                        .fill(Color.primary.opacity(0.80))
                        .frame(width: max(height, width * clamped))
                        .animation(Brim.fade(reduceMotion: reduceMotion), value: clamped)
                } else {
                    let segmentWidth = max(28, width * 0.34)
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: [
                                    Color.primary.opacity(0.14),
                                    Color.primary.opacity(0.55),
                                    Color.primary.opacity(0.14),
                                ],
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

/// Calm monochrome SF Symbol socket used across Settings cards (zero neon/rainbow fills).
struct BrimIconWell: View {
    let systemName: String
    var size: CGFloat = 26
    var iconSize: CGFloat = 12.5
    var emphasized: Bool = false

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.26, style: .continuous)
                .fill(Brim.surfaceWell)
            RoundedRectangle(cornerRadius: size * 0.26, style: .continuous)
                .strokeBorder(Brim.hairline, lineWidth: 0.5)
            Image(systemName: systemName)
                .font(.system(size: iconSize, weight: .medium))
                .foregroundStyle(emphasized ? .primary : .secondary)
        }
        .frame(width: size, height: size)
    }
}

/// Calm grouped card container with 0.5pt neutral border.
struct BrimSettingsCard<Content: View>: View {
    var cornerRadius: CGFloat = 10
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
                .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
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
                .font(.system(size: 19, weight: .semibold))
                .tracking(-0.25)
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
            .tracking(0.55)
            .foregroundStyle(.secondary)
            .padding(.leading, 4)
    }
}

struct BrimSettingsRow<Trailing: View>: View {
    let icon: String
    let title: String
    let subtitle: String
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 12) {
            BrimIconWell(systemName: icon)

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 13, weight: .medium))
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

// MARK: - Monochrome Native Button Styles

/// Clean flat monochrome tile button for popover actions (Files / Folder / Link).
struct BrimTileButtonStyle: ButtonStyle {
    var isActive: Bool = false
    var height: CGFloat = 34
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(.primary)
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        isActive ? Color.primary.opacity(0.26) : Brim.borderSubtle,
                        lineWidth: isActive ? 0.75 : 0.5
                    )
            }
            .opacity(isEnabled ? 1.0 : 0.40)
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        if isPressed {
            return Brim.fillPressed
        }
        if isActive {
            return Color.primary.opacity(0.11)
        }
        return isHovered ? Brim.fillHover : Brim.fillQuiet
    }
}

/// Compact calm monochrome button for utility controls (Reveal / Choose / Reconnect / Quit).
struct BrimPillButtonStyle: ButtonStyle {
    var tone: Tone = .neutral
    var compact: Bool = false
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    enum Tone {
        case neutral
        case prominent
        case destructive
    }

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: compact ? 11.5 : 12, weight: .medium))
            .foregroundStyle(foregroundColor)
            .padding(.horizontal, compact ? 9 : 11)
            .frame(height: compact ? 24 : 27)
            .background {
                RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous)
                    .strokeBorder(borderColor, lineWidth: 0.5)
            }
            .opacity(isEnabled ? 1.0 : 0.40)
            .contentShape(RoundedRectangle(cornerRadius: compact ? 6 : 7, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private var foregroundColor: Color {
        switch tone {
        case .neutral: return .primary
        case .prominent: return Brim.primaryButtonFg
        case .destructive: return Brim.danger
        }
    }

    private var borderColor: Color {
        switch tone {
        case .neutral: return Brim.borderSubtle
        case .prominent: return Color.clear
        case .destructive: return Color(nsColor: .systemRed).opacity(0.22)
        }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        switch tone {
        case .neutral:
            if isPressed { return Brim.fillPressed }
            return isHovered ? Brim.fillHover : Brim.fillQuiet
        case .prominent:
            return Brim.primaryButtonBg.opacity(isPressed ? 0.80 : (isHovered ? 0.90 : 1.0))
        case .destructive:
            return Color(nsColor: .systemRed).opacity(isPressed ? 0.14 : (isHovered ? 0.10 : 0.06))
        }
    }
}

/// Borderless monochrome toolbar icon button (28×28 hit target).
struct BrimIconButtonStyle: ButtonStyle {
    var isActive: Bool = false
    var size: CGFloat = 28
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: size, height: size)
            .foregroundStyle(isActive || isHovered ? .primary : .secondary)
            .background {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                if isActive {
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.18), lineWidth: 0.5)
                }
            }
            .opacity(isEnabled ? 1.0 : 0.35)
            .contentShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        if isPressed {
            return Brim.fillPressed
        }
        if isActive {
            return Color.primary.opacity(isHovered ? 0.14 : 0.10)
        }
        return isHovered ? Brim.fillHover : Color.clear
    }
}

/// High-contrast monochrome inverted primary CTA button (Apple / Linear aesthetic).
struct BrimPrimaryButtonStyle: ButtonStyle {
    var height: CGFloat = 31
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(Brim.primaryButtonFg)
            .padding(.horizontal, 14)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(Brim.primaryButtonBg.opacity(configuration.isPressed ? 0.78 : (isHovered ? 0.90 : 1.0)))
            }
            .opacity(isEnabled ? 1.0 : 0.40)
            .contentShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }
}

/// Calm neutral secondary button paired with `BrimPrimaryButtonStyle` (e.g. Decline / Accept).
struct BrimSecondaryButtonStyle: ButtonStyle {
    var height: CGFloat = 31
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(.primary)
            .padding(.horizontal, 14)
            .frame(height: height)
            .background {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(
                        configuration.isPressed
                            ? Brim.fillPressed
                            : (isHovered ? Brim.fillHover : Brim.fillQuiet)
                    )
            }
            .overlay {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
            }
            .opacity(isEnabled ? 1.0 : 0.40)
            .contentShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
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
                    .fill(Brim.primaryButtonBg)
                Image(systemName: "iphone.and.arrow.forward")
                    .font(.system(size: size * 0.44, weight: .semibold))
                    .foregroundStyle(Brim.primaryButtonFg)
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
