import AppKit
import CoreGraphics
import Foundation
import SwiftUI

// MARK: - Brimdrop Design Tokens (Native macOS Sonoma / Sequoia)

public enum Brim {
    // MARK: Brand & Semantic Colors

    /// Display orange (#FF4D1A) for shapes, brand mark, progress bar, drop outline, pairing checkmark.
    /// Never use for body or button text on white/light backgrounds.
    public static let accent = Color(red: 1.0, green: 0.302, blue: 0.102)

    /// High-contrast orange fill (#D63A0A) for primary filled buttons with white label (4.7:1 WCAG AA).
    public static let accentFill = Color(red: 0.839, green: 0.227, blue: 0.039)

    /// Adaptive orange text link color (#D63A0A light / #FF6A3D dark, >= 4.7:1).
    public static let accentText = adaptiveColor(
        light: NSColor(srgbRed: 0.839, green: 0.227, blue: 0.039, alpha: 1.0),
        dark: NSColor(srgbRed: 1.0, green: 0.416, blue: 0.239, alpha: 1.0)
    )

    /// Quiet flat fill for action tiles and hover rows — zero nested frosted materials.
    public static let fillQuiet = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.05),
        dark: NSColor.labelColor.withAlphaComponent(0.07)
    )

    /// Hover state over quiet fills or plain rows.
    public static let fillHover = adaptiveColor(
        light: NSColor.labelColor.withAlphaComponent(0.09),
        dark: NSColor.labelColor.withAlphaComponent(0.12)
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

    /// Destructive / Stop ringing color — native macOS system red.
    public static let danger = Color(nsColor: .systemRed)

    // MARK: 4pt Spacing Grid

    public static let sp4: CGFloat = 4
    public static let sp8: CGFloat = 8
    public static let sp12: CGFloat = 12
    public static let sp16: CGFloat = 16

    // MARK: Popover Dimensions

    public static let popoverWidth: CGFloat = 360
    public static let popoverMaxHeight: CGFloat = 600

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

// MARK: - Shared Native Primitives

struct BrimDivider: View {
    var body: some View {
        Rectangle()
            .fill(Brim.hairline)
            .frame(height: 0.5)
    }
}

struct BrimSectionLabel: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.subheadline.weight(.medium))
            .foregroundStyle(.secondary)
    }
}

/// Flat native action tile for the 3-column popover action bar.
struct BrimTileButtonStyle: ButtonStyle {
    var isActive: Bool = false
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.callout.weight(.medium))
            .foregroundStyle(isActive ? Brim.accentText : .primary)
            .frame(maxWidth: .infinity)
            .frame(height: 36)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(backgroundColor(isPressed: configuration.isPressed))
            }
            .overlay {
                if isActive {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(Brim.accent.opacity(0.45), lineWidth: 1)
                }
            }
            .opacity(isEnabled ? 1.0 : 0.4)
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }

    private func backgroundColor(isPressed: Bool) -> Color {
        if isActive {
            return Brim.accent.opacity(isPressed ? 0.16 : 0.11)
        }
        if isPressed {
            return Brim.fillPressed
        }
        return isHovered ? Brim.fillHover : Brim.fillQuiet
    }
}

/// Borderless icon button with subtle hover background (28×28 hit target).
struct BrimIconButtonStyle: ButtonStyle {
    var isTinted: Bool = false
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: 28, height: 28)
            .foregroundStyle(isTinted ? Brim.accentText : .secondary)
            .background {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(
                        configuration.isPressed
                            ? Brim.fillPressed
                            : (isHovered ? Brim.fillQuiet : Color.clear)
                    )
            }
            .opacity(isEnabled ? 1.0 : 0.4)
            .contentShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
            .onHover { hovering in
                isHovered = hovering
            }
    }
}

/// Solid orange primary CTA button with guaranteed 4.7:1 white-on-#D63A0A contrast.
struct BrimPrimaryButtonStyle: ButtonStyle {
    @State private var isHovered = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.callout.weight(.semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 14)
            .frame(height: 32)
            .background {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(Brim.accentFill.opacity(configuration.isPressed ? 0.85 : (isHovered ? 0.94 : 1.0)))
            }
            .opacity(isEnabled ? 1.0 : 0.45)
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

// MARK: - Brand Bridge Mark (For Unpaired Header & Pro Screen)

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
