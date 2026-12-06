import AppKit

/// Full-bounds overlay installed on `NSStatusItem.button` to accept Finder file & folder drags
/// directly onto the macOS menu bar icon, show an International Orange `#FF4D1A` highlight pill,
/// auto-open the popover after a 0.65s drag hover, and distinguish left-click vs right-click menu.
@MainActor
final class StatusItemDropView: NSView {
    var onPrimaryClick: (() -> Void)?
    var onSecondaryClick: ((NSEvent) -> Void)?
    var onDragHoverOpen: (() -> Void)?
    var onDragEnded: (() -> Void)?
    var onDropURLs: (([URL]) -> Void)?

    var hasPendingOffer: Bool = false {
        didSet {
            if oldValue != hasPendingOffer {
                needsDisplay = true
            }
        }
    }

    private var isDragTargeted: Bool = false
    private var hoverOpenTask: Task<Void, Never>?

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        registerForDraggedTypes([.fileURL])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var isOpaque: Bool { false }

    override func mouseDown(with event: NSEvent) {
        if event.modifierFlags.contains(.control) {
            onSecondaryClick?(event)
        } else {
            onPrimaryClick?()
        }
    }

    override func rightMouseDown(with event: NSEvent) {
        onSecondaryClick?(event)
    }

    override func draw(_ dirtyRect: NSRect) {
        super.draw(dirtyRect)

        if isDragTargeted {
            let pillRect = bounds.insetBy(dx: 1.0, dy: 2.0)
            let pillPath = NSBezierPath(roundedRect: pillRect, xRadius: 5.0, yRadius: 5.0)
            NSColor(srgbRed: 1.0, green: 0.302, blue: 0.102, alpha: 0.28).setFill()
            pillPath.fill()
            NSColor(srgbRed: 1.0, green: 0.302, blue: 0.102, alpha: 0.95).setStroke()
            pillPath.lineWidth = 1.5
            pillPath.stroke()
        } else if hasPendingOffer {
            let dotSize: CGFloat = 6.5
            let dotRect = NSRect(
                x: bounds.maxX - dotSize - 2.0,
                y: bounds.maxY - dotSize - 2.5,
                width: dotSize,
                height: dotSize
            )
            let haloRect = dotRect.insetBy(dx: -1.0, dy: -1.0)
            NSColor.windowBackgroundColor.withAlphaComponent(0.85).setFill()
            NSBezierPath(ovalIn: haloRect).fill()

            NSColor(srgbRed: 1.0, green: 0.302, blue: 0.102, alpha: 1.0).setFill()
            NSBezierPath(ovalIn: dotRect).fill()
        }
    }

    // MARK: - NSDraggingDestination

    override func draggingEntered(_ sender: any NSDraggingInfo) -> NSDragOperation {
        guard canReadFileURLs(from: sender.draggingPasteboard) else {
            return []
        }
        isDragTargeted = true
        needsDisplay = true
        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
        scheduleHoverOpen()
        return .copy
    }

    override func draggingUpdated(_ sender: any NSDraggingInfo) -> NSDragOperation {
        canReadFileURLs(from: sender.draggingPasteboard) ? .copy : []
    }

    override func draggingExited(_ sender: (any NSDraggingInfo)?) {
        cancelHoverOpen()
        isDragTargeted = false
        needsDisplay = true
        onDragEnded?()
    }

    override func draggingEnded(_ sender: any NSDraggingInfo) {
        cancelHoverOpen()
        isDragTargeted = false
        needsDisplay = true
        onDragEnded?()
    }

    override func performDragOperation(_ sender: any NSDraggingInfo) -> Bool {
        cancelHoverOpen()
        isDragTargeted = false
        needsDisplay = true

        guard let urls = sender.draggingPasteboard.readObjects(
            forClasses: [NSURL.self],
            options: [.urlReadingFileURLsOnly: true]
        ) as? [URL], !urls.isEmpty else {
            return false
        }

        NSHapticFeedbackManager.defaultPerformer.perform(.generic, performanceTime: .default)
        onDropURLs?(urls)
        return true
    }

    // MARK: - Helpers

    private func canReadFileURLs(from pasteboard: NSPasteboard) -> Bool {
        pasteboard.canReadObject(
            forClasses: [NSURL.self],
            options: [.urlReadingFileURLsOnly: true]
        )
    }

    private func scheduleHoverOpen() {
        hoverOpenTask?.cancel()
        hoverOpenTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(650))
            guard !Task.isCancelled, let self, self.isDragTargeted else { return }
            self.onDragHoverOpen?()
        }
    }

    private func cancelHoverOpen() {
        hoverOpenTask?.cancel()
        hoverOpenTask = nil
    }
}
