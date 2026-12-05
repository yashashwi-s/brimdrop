import AppKit
import CoreGraphics
import Foundation
import SwiftUI

// MARK: - Brimdrop Brand Palette (Precision Industrial / Swiss Tooling)

public enum BrimdropPalette {
    /// Signal Cobalt — primary interactive action, active route highlight, brand ribbon (`#2563EB` light / `#3B82F6` dark).
    public static let signalCobalt = adaptiveColor(
        light: NSColor(srgbRed: 0.145, green: 0.388, blue: 0.922, alpha: 1.0),
        dark: NSColor(srgbRed: 0.231, green: 0.510, blue: 0.965, alpha: 1.0)
    )

    /// Span Cyan — direct QUIC path accent and active transfer streams (`#0891B2` light / `#06B6D4` dark).
    public static let spanCyan = adaptiveColor(
        light: NSColor(srgbRed: 0.031, green: 0.569, blue: 0.698, alpha: 1.0),
        dark: NSColor(srgbRed: 0.024, green: 0.714, blue: 0.831, alpha: 1.0)
    )

    /// Status Emerald — connected, SHA-256 verified, battery healthy (`#059669` light / `#10B981` dark).
    public static let emerald = adaptiveColor(
        light: NSColor(srgbRed: 0.020, green: 0.588, blue: 0.412, alpha: 1.0),
        dark: NSColor(srgbRed: 0.063, green: 0.725, blue: 0.506, alpha: 1.0)
    )

    /// Status Amber — Demo Mode badge, OTP-redacted privacy shield, skipped LAN fallback (`#F59E0B`).
    public static let amber = Color(red: 0.96, green: 0.62, blue: 0.04)

    /// High-contrast Amber ink for Light & Dark appearances (`#B45309` light / `#F59E0B` dark).
    public static let amberInk = adaptiveColor(
        light: NSColor(srgbRed: 0.706, green: 0.325, blue: 0.035, alpha: 1.0),
        dark: NSColor(srgbRed: 0.961, green: 0.620, blue: 0.043, alpha: 1.0)
    )

    /// Status Crimson — errors, revoke session, Stop Ringing alert (`#DC2626` light / `#EF4444` dark).
    public static let crimson = adaptiveColor(
        light: NSColor(srgbRed: 0.863, green: 0.149, blue: 0.149, alpha: 1.0),
        dark: NSColor(srgbRed: 0.937, green: 0.267, blue: 0.267, alpha: 1.0)
    )

    /// Crisp structural 0.5pt hairline border.
    public static let hairline = Color.primary.opacity(0.08)

    /// Elevated border on hover / focus.
    public static let hairlineFocused = Color.primary.opacity(0.16)

    private static func adaptiveColor(light: NSColor, dark: NSColor) -> Color {
        Color(nsColor: NSColor(name: nil) { appearance in
            appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? dark : light
        })
    }
}

// MARK: - Fluid Interruptible Spring Motion

public enum BrimdropMotion {
    public static let snappy: Animation = .spring(response: 0.26, dampingFraction: 0.84)
    public static let tactile: Animation = .spring(response: 0.18, dampingFraction: 0.78)

    public static func snappy(reduceMotion: Bool) -> Animation? {
        reduceMotion ? .easeOut(duration: 0.12) : snappy
    }

    public static func tactile(reduceMotion: Bool) -> Animation? {
        reduceMotion ? nil : tactile
    }
}

// MARK: - Native macOS Vibrancy & Hairline Surface Helpers

extension View {
    func brimdropSurface(
        tint: Color? = nil,
        tintOpacity: Double = 0.07,
        cornerRadius: CGFloat = 9,
        material: Material = .ultraThinMaterial
    ) -> some View {
        self
            .background {
                ZStack {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(material)
                    if let tint {
                        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                            .fill(tint.opacity(tintOpacity))
                    }
                }
            }
            .overlay {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(
                        tint.map { $0.opacity(0.22) } ?? BrimdropPalette.hairline,
                        lineWidth: 0.75
                    )
            }
    }
}

// MARK: - Bespoke 18x18 Monochrome Template Menu-Bar Icon (M1 Cutout Bridge)

public enum BrimdropMenuBarIcon {
    /// Renders a razor-sharp 18×18pt true-monochrome template `NSImage` in the Option B
    /// Device Bridge silhouette (M1 Cutout Bridge: solid phone pill + framed Mac display
    /// with negative-space knockouts around the horizontal span bar).
    public static func render(state: FfiConnectionState, isDemoMode: Bool) -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let image = NSImage(size: size, flipped: true) { _ in
            guard let ctx = NSGraphicsContext.current?.cgContext else {
                return false
            }

            let alpha: CGFloat
            if isDemoMode || state == .connected {
                alpha = 1.0
            } else if state == .connecting || state == .reconnecting {
                alpha = 0.70
            } else {
                alpha = 0.42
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

            // 3. Negative-space halo cutout around the span bar so shapes never fuse in 1-bit monochrome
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

// MARK: - Recent Photos Thumbnail Decoder & Procedural Demo Thumbnail Generator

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

    /// Generates a crisp, tasteful procedural photography preview (alpine dusk, coastal mist,
    /// architectural golden hour, forest ridge, studio twilight) encoded as compact base64 JPEG.
    /// Zero external image files required.
    public static func makeDemoThumbnailBase64(seed: Int, isVideo: Bool = false, width: Int = 144, height: Int = 108) -> String {
        guard let colorSpace = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(
                data: nil,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: 0,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
              )
        else {
            return ""
        }

        let w = CGFloat(width)
        let h = CGFloat(height)

        // Curated photographic palettes (sky top -> horizon -> terrain silhouette -> sun/lamp specular)
        let palettes: [(top: [CGFloat], mid: [CGFloat], ridgeBack: [CGFloat], ridgeFront: [CGFloat], sun: [CGFloat], sunPos: CGPoint)] = [
            // 0: Alpine Golden Hour (slate cobalt -> warm amber horizon)
            ([0.08, 0.14, 0.24, 1], [0.85, 0.56, 0.24, 1], [0.16, 0.22, 0.30, 1], [0.07, 0.10, 0.16, 1], [0.99, 0.86, 0.58, 0.95], CGPoint(x: 0.72, y: 0.62)),
            // 1: Pacific Coastal Mist (deep slate -> span cyan horizon)
            ([0.06, 0.16, 0.24, 1], [0.22, 0.62, 0.72, 1], [0.10, 0.28, 0.36, 1], [0.05, 0.13, 0.19, 1], [0.88, 0.96, 0.98, 0.90], CGPoint(x: 0.28, y: 0.68)),
            // 2: Emerald Forest Ridge (cool sky -> sage mist)
            ([0.11, 0.20, 0.28, 1], [0.32, 0.54, 0.48, 1], [0.11, 0.29, 0.24, 1], [0.05, 0.15, 0.13, 1], [0.94, 0.96, 0.88, 0.85], CGPoint(x: 0.62, y: 0.74)),
            // 3: Architectural Dusk Video (obsidian night -> cobalt reflection)
            ([0.05, 0.08, 0.14, 1], [0.18, 0.34, 0.58, 1], [0.09, 0.14, 0.22, 1], [0.04, 0.06, 0.10, 1], [0.96, 0.68, 0.22, 0.92], CGPoint(x: 0.48, y: 0.58)),
            // 4: Desert Sandstone Morning (steel blue -> terracotta sand)
            ([0.15, 0.28, 0.44, 1], [0.86, 0.66, 0.48, 1], [0.54, 0.34, 0.24, 1], [0.26, 0.15, 0.12, 1], [1.0, 0.92, 0.76, 0.92], CGPoint(x: 0.35, y: 0.72)),
        ]
        let p = palettes[abs(seed) % palettes.count]

        // 1. Sky gradient
        let colors = [
            CGColor(colorSpace: colorSpace, components: p.mid)!,
            CGColor(colorSpace: colorSpace, components: p.top)!,
        ] as CFArray
        if let gradient = CGGradient(colorsSpace: colorSpace, colors: colors, locations: [0.28, 1.0]) {
            ctx.drawLinearGradient(
                gradient,
                start: CGPoint(x: w * 0.5, y: 0),
                end: CGPoint(x: w * 0.5, y: h),
                options: [.drawsBeforeStartLocation, .drawsAfterEndLocation]
            )
        }

        // 2. Soft sun/moon light disk + atmospheric glow
        let sunCenter = CGPoint(x: w * p.sunPos.x, y: h * p.sunPos.y)
        let glowColors = [
            CGColor(colorSpace: colorSpace, components: p.sun)!,
            CGColor(colorSpace: colorSpace, components: [p.sun[0], p.sun[1], p.sun[2], 0.0])!,
        ] as CFArray
        if let radial = CGGradient(colorsSpace: colorSpace, colors: glowColors, locations: [0.0, 1.0]) {
            ctx.drawRadialGradient(
                radial,
                startCenter: sunCenter,
                startRadius: 2,
                endCenter: sunCenter,
                endRadius: h * 0.36,
                options: []
            )
        }
        ctx.setFillColor(CGColor(colorSpace: colorSpace, components: p.sun)!)
        ctx.fillEllipse(in: CGRect(x: sunCenter.x - 8, y: sunCenter.y - 8, width: 16, height: 16))

        // 3. Back ridge silhouette
        ctx.setFillColor(CGColor(colorSpace: colorSpace, components: p.ridgeBack)!)
        ctx.beginPath()
        ctx.move(to: CGPoint(x: 0, y: 0))
        ctx.addLine(to: CGPoint(x: 0, y: h * 0.40))
        ctx.addQuadCurve(to: CGPoint(x: w * 0.45, y: h * 0.48), control: CGPoint(x: w * 0.22, y: h * 0.56))
        ctx.addQuadCurve(to: CGPoint(x: w, y: h * 0.36), control: CGPoint(x: w * 0.74, y: h * 0.32))
        ctx.addLine(to: CGPoint(x: w, y: 0))
        ctx.closePath()
        ctx.fillPath()

        // 4. Foreground ridge / architectural silhouette
        ctx.setFillColor(CGColor(colorSpace: colorSpace, components: p.ridgeFront)!)
        ctx.beginPath()
        ctx.move(to: CGPoint(x: 0, y: 0))
        if isVideo {
            // Subtle architectural skyline silhouette for video clip preview
            ctx.addLine(to: CGPoint(x: 0, y: h * 0.26))
            ctx.addLine(to: CGPoint(x: w * 0.22, y: h * 0.26))
            ctx.addLine(to: CGPoint(x: w * 0.22, y: h * 0.44))
            ctx.addLine(to: CGPoint(x: w * 0.38, y: h * 0.44))
            ctx.addLine(to: CGPoint(x: w * 0.38, y: h * 0.22))
            ctx.addLine(to: CGPoint(x: w * 0.65, y: h * 0.22))
            ctx.addLine(to: CGPoint(x: w * 0.65, y: h * 0.38))
            ctx.addLine(to: CGPoint(x: w * 0.84, y: h * 0.38))
            ctx.addLine(to: CGPoint(x: w * 0.84, y: h * 0.24))
            ctx.addLine(to: CGPoint(x: w, y: h * 0.24))
        } else {
            ctx.addLine(to: CGPoint(x: 0, y: h * 0.28))
            ctx.addQuadCurve(to: CGPoint(x: w * 0.56, y: h * 0.24), control: CGPoint(x: w * 0.28, y: h * 0.16))
            ctx.addQuadCurve(to: CGPoint(x: w, y: h * 0.34), control: CGPoint(x: w * 0.80, y: h * 0.38))
        }
        ctx.addLine(to: CGPoint(x: w, y: 0))
        ctx.closePath()
        ctx.fillPath()

        guard let cgImage = ctx.makeImage() else { return "" }
        let rep = NSBitmapImageRep(cgImage: cgImage)
        guard let jpegData = rep.representation(using: .jpeg, properties: [.compressionFactor: 0.78]) else {
            return ""
        }
        return jpegData.base64EncodedString()
    }
}
