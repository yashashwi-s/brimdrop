import AppKit
import Observation
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate, NSPopoverDelegate {
    let bridge: CoreBridge
    let store: StoreManager

    private var statusItem: NSStatusItem?
    private var statusDropView: StatusItemDropView?
    private var popover: NSPopover?
    private var settingsWindowController: SettingsWindowController?
    private var isTemporarilyPinnedForDragHover: Bool = false
    private var dragHoverResetTask: Task<Void, Never>?
    private var globalClickMonitor: Any?

    static var isRunningUnderXCTest: Bool {
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
    }

    override init() {
        let runningTests = Self.isRunningUnderXCTest
        self.bridge = CoreBridge(enableSystemObservers: !runningTests)
        self.store = StoreManager()
        super.init()
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        guard !Self.isRunningUnderXCTest else { return }

        SettingsNavigator.shared.openHandler = { [weak self] in
            self?.showSettingsWindow()
        }
        bridge.onIncomingFileOffer = { [weak self] _ in
            self?.presentPopoverForIncomingOffer()
        }
        bridge.onRequestOpenPopover = { [weak self] in
            self?.showPopover(activateApp: true)
        }

        setupPopover()
        setupStatusItem()
        observeBridgeState()

        NSApp.servicesProvider = self
        NSUpdateDynamicServices()

        store.startObservingTransactions()
        Task { @MainActor [weak self] in
            await self?.bridge.start(localOnly: false)
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        removeGlobalClickMonitor()
    }

    // MARK: - Status Item & Popover Setup

    private func setupPopover() {
        let hostingController = NSHostingController(
            rootView: MenuBarPopoverView(bridge: bridge, store: store)
        )
        hostingController.sizingOptions = [.preferredContentSize]

        let pop = NSPopover()
        pop.contentViewController = hostingController
        pop.contentSize = NSSize(width: Brim.popoverWidth, height: 480)
        pop.animates = true
        pop.behavior = .transient
        pop.delegate = self
        popover = pop
    }

    private func setupStatusItem() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        statusItem = item

        guard let button = item.button else { return }
        button.image = bridge.menuBarIcon
        button.imagePosition = .imageOnly
        button.toolTip = "Brimdrop — Click to open, or drop files & folders here"
        button.setAccessibilityLabel("Brimdrop")

        let dropView = StatusItemDropView(frame: button.bounds)
        dropView.autoresizingMask = [.width, .height]
        dropView.hasPendingOffer = !bridge.displayedPendingFileOffers.isEmpty
        dropView.onPrimaryClick = { [weak self] in
            self?.togglePopover()
        }
        dropView.onSecondaryClick = { [weak self] _ in
            self?.showStatusMenu()
        }
        dropView.onDragHoverOpen = { [weak self] in
            guard let self else { return }
            self.dragHoverResetTask?.cancel()
            self.isTemporarilyPinnedForDragHover = true
            self.syncPopoverBehavior()
            self.showPopover(activateApp: false)
        }
        dropView.onDragEnded = { [weak self] in
            guard let self else { return }
            self.dragHoverResetTask?.cancel()
            self.dragHoverResetTask = Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(1500))
                guard !Task.isCancelled, let self else { return }
                self.isTemporarilyPinnedForDragHover = false
                self.syncPopoverBehavior()
            }
        }
        dropView.onDropURLs = { [weak self] urls in
            guard let self else { return }
            self.dragHoverResetTask?.cancel()
            self.isTemporarilyPinnedForDragHover = false
            self.syncPopoverBehavior()
            self.showPopover(activateApp: true)
            Task { @MainActor [weak self] in
                await self?.bridge.sendItems(urls)
            }
        }

        button.addSubview(dropView)
        statusDropView = dropView
    }

    // MARK: - Observation & Behavior Sync

    private var shouldStayPinned: Bool {
        bridge.isPopoverPinned
            || !bridge.displayedPendingFileOffers.isEmpty
            || isTemporarilyPinnedForDragHover
    }

    private func observeBridgeState() {
        withObservationTracking {
            _ = bridge.displayedConnectionStatus.state
            _ = bridge.displayedPendingFileOffers.isEmpty
            _ = bridge.isPopoverPinned
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.syncStatusItemAndPopoverState()
                self.observeBridgeState()
            }
        }
    }

    private func syncStatusItemAndPopoverState() {
        statusItem?.button?.image = bridge.menuBarIcon
        statusDropView?.hasPendingOffer = !bridge.displayedPendingFileOffers.isEmpty
        syncPopoverBehavior()
    }

    private func syncPopoverBehavior() {
        popover?.behavior = shouldStayPinned ? .applicationDefined : .transient
    }

    // MARK: - Popover Presentation

    func togglePopover() {
        guard let popover else { return }
        if popover.isShown {
            closePopover()
        } else {
            showPopover(activateApp: true)
        }
    }

    func showPopover(activateApp: Bool = true) {
        guard let popover, let button = statusItem?.button else { return }
        syncPopoverBehavior()
        if activateApp {
            NSApp.activate(ignoringOtherApps: true)
        }
        if !popover.isShown {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            installGlobalClickMonitor()
        }
    }

    func closePopover() {
        dragHoverResetTask?.cancel()
        isTemporarilyPinnedForDragHover = false
        popover?.performClose(nil)
    }

    func presentPopoverForIncomingOffer() {
        syncPopoverBehavior()
        showPopover(activateApp: false)
        NSHapticFeedbackManager.defaultPerformer.perform(.levelChange, performanceTime: .default)
    }

    func popoverDidShow(_ notification: Notification) {
        bridge.isPopoverOpen = true
        installGlobalClickMonitor()
    }

    func popoverDidClose(_ notification: Notification) {
        bridge.isPopoverOpen = false
        isTemporarilyPinnedForDragHover = false
        dragHoverResetTask?.cancel()
        removeGlobalClickMonitor()
    }

    private func installGlobalClickMonitor() {
        guard globalClickMonitor == nil else { return }
        globalClickMonitor = NSEvent.addGlobalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown]) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, let popover = self.popover, popover.isShown else { return }
                if !self.shouldStayPinned {
                    self.closePopover()
                }
            }
        }
    }

    private func removeGlobalClickMonitor() {
        if let monitor = globalClickMonitor {
            NSEvent.removeMonitor(monitor)
            globalClickMonitor = nil
        }
    }

    // MARK: - Settings Window

    func showSettingsWindow() {
        if !bridge.isPopoverPinned && bridge.displayedPendingFileOffers.isEmpty {
            closePopover()
        }
        if settingsWindowController == nil {
            settingsWindowController = SettingsWindowController(bridge: bridge, store: store)
        }
        settingsWindowController?.showSettings()
    }

    // MARK: - Status Item Context Menu (Right-Click)

    private func showStatusMenu() {
        guard let button = statusItem?.button else { return }
        let menu = NSMenu()
        menu.autoenablesItems = false

        let isConnected = bridge.displayedConnectionStatus.state == .connected
        let hasDevice = bridge.activeDevice != nil
        let phoneName = bridge.activePhoneName

        let sendFilesItem = NSMenuItem(
            title: "Send Files…",
            action: #selector(menuSendFiles),
            keyEquivalent: ""
        )
        sendFilesItem.target = self
        sendFilesItem.isEnabled = isConnected
        sendFilesItem.image = NSImage(systemSymbolName: "doc.badge.plus", accessibilityDescription: nil)
        menu.addItem(sendFilesItem)

        let sendFolderItem = NSMenuItem(
            title: "Send Folder…",
            action: #selector(menuSendFolder),
            keyEquivalent: ""
        )
        sendFolderItem.target = self
        sendFolderItem.isEnabled = isConnected
        sendFolderItem.image = NSImage(systemSymbolName: "folder.badge.plus", accessibilityDescription: nil)
        menu.addItem(sendFolderItem)

        let syncClipItem = NSMenuItem(
            title: "Sync Clipboard to \(phoneName)",
            action: #selector(menuSyncClipboard),
            keyEquivalent: ""
        )
        syncClipItem.target = self
        syncClipItem.isEnabled = hasDevice
        syncClipItem.image = NSImage(systemSymbolName: "doc.on.clipboard", accessibilityDescription: nil)
        menu.addItem(syncClipItem)

        let ringTitle = bridge.displayedIsRinging ? "Stop Ringing \(phoneName)" : "Ring \(phoneName)"
        let ringItem = NSMenuItem(
            title: ringTitle,
            action: #selector(menuToggleRing),
            keyEquivalent: ""
        )
        ringItem.target = self
        ringItem.isEnabled = isConnected || bridge.displayedIsRinging
        ringItem.image = NSImage(
            systemSymbolName: bridge.displayedIsRinging ? "bell.slash" : "bell",
            accessibilityDescription: nil
        )
        menu.addItem(ringItem)

        menu.addItem(.separator())

        let pinItem = NSMenuItem(
            title: "Pin Window",
            action: #selector(menuTogglePin),
            keyEquivalent: ""
        )
        pinItem.target = self
        pinItem.state = bridge.isPopoverPinned ? .on : .off
        pinItem.image = NSImage(
            systemSymbolName: bridge.isPopoverPinned ? "pin.fill" : "pin",
            accessibilityDescription: nil
        )
        menu.addItem(pinItem)

        let settingsItem = NSMenuItem(
            title: "Settings…",
            action: #selector(menuOpenSettings),
            keyEquivalent: ","
        )
        settingsItem.target = self
        settingsItem.image = NSImage(systemSymbolName: "gearshape", accessibilityDescription: nil)
        menu.addItem(settingsItem)

        menu.addItem(.separator())

        let quitItem = NSMenuItem(
            title: "Quit Brimdrop",
            action: #selector(menuQuit),
            keyEquivalent: "q"
        )
        quitItem.target = self
        menu.addItem(quitItem)

        menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.minY - 4), in: button)
    }

    @objc private func menuSendFiles() {
        presentPickerAndSend(chooseFiles: true, chooseDirectories: false, prompt: "Send Files")
    }

    @objc private func menuSendFolder() {
        presentPickerAndSend(chooseFiles: false, chooseDirectories: true, prompt: "Send Folder")
    }

    @objc private func menuSyncClipboard() {
        bridge.sendCurrentPasteboard()
        showPopover(activateApp: true)
    }

    @objc private func menuToggleRing() {
        bridge.ringPhone(stop: bridge.displayedIsRinging)
        showPopover(activateApp: true)
    }

    @objc private func menuTogglePin() {
        bridge.isPopoverPinned.toggle()
        syncPopoverBehavior()
        if bridge.isPopoverPinned {
            showPopover(activateApp: true)
        }
    }

    @objc private func menuOpenSettings() {
        SettingsNavigator.shared.open(tab: .general)
    }

    @objc private func menuQuit() {
        NSApp.terminate(nil)
    }

    private func presentPickerAndSend(chooseFiles: Bool, chooseDirectories: Bool, prompt: String) {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.canChooseFiles = chooseFiles
        panel.canChooseDirectories = chooseDirectories
        panel.allowsMultipleSelection = true
        panel.prompt = prompt
        guard panel.runModal() == .OK, !panel.urls.isEmpty else { return }
        let urls = panel.urls
        showPopover(activateApp: true)
        Task { @MainActor [weak self] in
            await self?.bridge.sendItems(urls)
        }
    }

    // MARK: - Finder Services (`NSServices`)

    @objc(sendFilesFromFinderService:userData:error:)
    func sendFilesFromFinderService(
        _ pboard: NSPasteboard,
        userData: String?,
        error: AutoreleasingUnsafeMutablePointer<NSString?>
    ) {
        guard let urls = pboard.readObjects(
            forClasses: [NSURL.self],
            options: [.urlReadingFileURLsOnly: true]
        ) as? [URL], !urls.isEmpty else {
            error.pointee = "No files or folders selected." as NSString
            return
        }
        showPopover(activateApp: true)
        Task { @MainActor [weak self] in
            await self?.bridge.sendItems(urls)
        }
    }
}
