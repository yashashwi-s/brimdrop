import AppKit
import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation

/// Generates crisp, non-interpolated QR code `NSImage`s using native `CoreImage`.
public enum QRCodeGenerator {
    /// Canonical public download & sideload guide page for the direct Brimdrop Android APK.
    public static let androidApkDownloadURL = "https://brimdrop.app/android"

    private static let context = CIContext(options: [.useSoftwareRenderer: false])

    /// Generates a sharp QR code `NSImage` for the given payload string.
    /// - Parameters:
    ///   - payload: UTF-8 string (e.g. `brimdrop://pair?...`). Empty strings return `nil`.
    ///   - dimension: Target point size (width and height).
    /// - Returns: Rendered crisp `NSImage` or `nil` if input is empty/unencodable.
    public static func generate(from payload: String, dimension: CGFloat = 240) -> NSImage? {
        let trimmed = payload.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, dimension > 0, let data = trimmed.data(using: .utf8) else {
            return nil
        }

        let filter = CIFilter.qrCodeGenerator()
        filter.message = data
        filter.correctionLevel = "M"

        guard let outputImage = filter.outputImage else {
            return nil
        }

        let extent = outputImage.extent.integral
        guard extent.width > 0, extent.height > 0 else {
            return nil
        }

        // Render at 2x Retina pixel scale with integer-friendly crisp scaling.
        let targetPixels = max(dimension * 2.0, extent.width)
        let scale = floor(targetPixels / extent.width).clamped(min: 1.0, max: 64.0)
        let scaled = outputImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale))

        guard let cgImage = context.createCGImage(scaled, from: scaled.extent) else {
            return nil
        }

        let image = NSImage(size: NSSize(width: dimension, height: dimension))
        image.lockFocus()
        if let graphicsContext = NSGraphicsContext.current {
            graphicsContext.imageInterpolation = .none
        }
        NSColor.white.setFill()
        NSRect(origin: .zero, size: image.size).fill()
        let drawRect = NSRect(origin: .zero, size: image.size)
        NSImage(cgImage: cgImage, size: image.size).draw(in: drawRect)
        image.unlockFocus()
        return image
    }
}

private extension CGFloat {
    func clamped(min minValue: CGFloat, max maxValue: CGFloat) -> CGFloat {
        Swift.max(minValue, Swift.min(self, maxValue))
    }
}
