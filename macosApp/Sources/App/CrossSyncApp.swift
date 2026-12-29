import SwiftUI

extension Notification.Name {
    static let openAndroidScreen = Notification.Name("CrossSync.openAndroidScreen")
    static let openFileTransfer = Notification.Name("CrossSync.openFileTransfer")
    static let fileReceived = Notification.Name("CrossSync.fileReceived")
}
@preconcurrency import CrossSyncShared

@main
struct CrossSyncApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    var body: some Scene {
        Window("CrossSync", id: "main") {
            MainScene(delegate: delegate)
        }
        .defaultSize(width: 600, height: 758)
        .defaultLaunchBehavior(.presented)
        .commands {
            CommandGroup(after: .appInfo) {
                Button("Open CrossSync") { delegate.openMain() }
                Button("File Transfer") { delegate.openFiles() }
                    .keyboardShortcut("u", modifiers: [.command, .shift])
                Button("Android Screen") { delegate.openScreen() }
                    .keyboardShortcut("m", modifiers: [.command, .shift])
                Button("Quick Access") { delegate.openQuickAccess() }
                    .keyboardShortcut("v", modifiers: [.command, .shift])
            }
            CommandMenu("Navigate") {
                ForEach(MainSection.allCases) { section in
                    Button(section.title) {
                        AppEnvironment.shared.show(section)
                        delegate.openMain()
                    }
                }
            }
            CommandGroup(replacing: .appSettings) {
                Button("Settings…") { delegate.openSettings() }.keyboardShortcut(",", modifiers: .command)
            }
        }
        Window("File Transfer", id: "file-transfer") {
            FileTransferWindow()
        }
        .defaultSize(width: 520, height: 420)
        .defaultLaunchBehavior(.suppressed)
        Window("Android Screen", id: "android-screen") {
            ScreenMirrorWindow()
        }
        .defaultSize(width: 440, height: 420)
        .defaultLaunchBehavior(.suppressed)
        .windowStyle(.hiddenTitleBar)
    }
}

private struct MainScene: View {
    let delegate: AppDelegate
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        MainWindow(environment: AppEnvironment.shared, onOpenScreen: delegate.startScreen)
            .onAppear {
                delegate.openMainAction = {
                    openWindow(id: "main")
                    NSApp.activate(ignoringOtherApps: true)
                    DispatchQueue.main.async { AppDelegate.restoreVisibleWindows() }
                }
                delegate.openFilesAction = {
                    openWindow(id: "file-transfer")
                    NSApp.activate(ignoringOtherApps: true)
                }
                delegate.openScreenAction = {
                    openWindow(id: "android-screen")
                    NSApp.activate(ignoringOtherApps: true)
                }
                delegate.openSettingsAction = {
                    AppEnvironment.shared.show(.settings)
                    delegate.openMain()
                }
            }
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    var openMainAction: (() -> Void)?
    var openSettingsAction: (() -> Void)?
    var openScreenAction: (() -> Void)?
    var openFilesAction: (() -> Void)?
    private let finderService = FinderFileService()
    private var commands: [NSObjectProtocol] = []
    private var statusItem: NSStatusItem?
    private let connectedStatusImage = AppDelegate.statusImage(named: "crosssync-mark")
    private let offlineStatusImage = AppDelegate.statusImage(named: "crosssync-mark-offline")
    private let bonjourAdvertiser = MacBonjourAdvertiser()
    private var quickAccess: QuickAccessController?
    private var shortcut: GlobalShortcut?
    private var panels: NotificationPanels?
    private var systemActions: NotificationsScreenModel?
    private var subscription: StateSubscription?
    private var systemActionSubscription: StateSubscription?
    private var lastSystemActionError: String?
    private var screenObserver: NSObjectProtocol?

    func applicationDidFinishLaunching(_ notification: Notification) {
        let environment = AppEnvironment.shared
        NSApp.servicesProvider = finderService
        NSUpdateDynamicServices()
        commands = [
            NotificationCenter.default.addObserver(forName: .openFileTransfer, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.openFiles() } },
            NotificationCenter.default.addObserver(forName: .openAndroidScreen, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.openScreen() } },
            NotificationCenter.default.addObserver(forName: .openCrossSync, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.openMain() } },
            NotificationCenter.default.addObserver(forName: .openCrossSyncSettings, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.openSettings() } }
        ]
        quickAccess = QuickAccessController(environment: environment)
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.button?.image = environment.state.connected ? connectedStatusImage : offlineStatusImage
        item.button?.toolTip = "CrossSync"
        item.button?.target = self; item.button?.action = #selector(statusClicked)
        item.button?.sendAction(on: [.leftMouseUp, .rightMouseUp])
        statusItem = item
        shortcut = GlobalShortcut { [weak self] in self?.quickAccess?.toggle() }
        if shortcut?.register() == false { item.button?.toolTip = "⌘⇧V is unavailable. Open Quick Access from this menu." }
        panels = NotificationPanels(
            environment: environment,
            openHistory: { [weak self] in self?.openNotificationHistory() },
            menuBarAnchor: { [weak self] in self?.menuBarAnchor() },
        )
        screenObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil,
            queue: .main,
        ) { _ in
            MainActor.assumeIsolated { Self.restoreVisibleWindows() }
        }
        systemActions = environment.runtime.notificationsScreen()
        systemActionSubscription = systemActions?.watchActions { [weak self] state in
            MainActor.assumeIsolated {
                guard let self, state.actionError != self.lastSystemActionError else { return }
                self.lastSystemActionError = state.actionError
                if let error = state.actionError {
                    environment.systemActionError = error
                    self.openMain()
                }
            }
        }
        environment.notifications.onAction = { [weak self] id, index, text in
            guard let index, let model = self?.systemActions else {
                self?.openNotifications()
                return
            }
            model.handleSystemAction(id: id, index: index, reply: text, attemptId: UUID().uuidString) { [weak self] in
                MainActor.assumeIsolated { self?.openNotifications() }
            }
        }
        subscription = environment.runtime.watch { [weak self] state in
            MainActor.assumeIsolated {
                self?.statusItem?.button?.image = state.connected ? self?.connectedStatusImage : self?.offlineStatusImage
                FileTransferService.shared.clearDisconnectedTransfers(connectedDevices: state.connectedDeviceIds)
                self?.bonjourAdvertiser.update(port: state.serverPort?.intValue)
            }
        }
    }
    @objc private func statusClicked() {
        if NSApp.currentEvent?.type == .rightMouseUp {
            let menu = NSMenu()
            for (title, action) in [("Open CrossSync", #selector(openMain)), ("Notifications", #selector(openNotifications)), ("Devices", #selector(openDevices)), ("File Transfer", #selector(openFiles)), ("Android Screen", #selector(openScreen)), ("Settings…", #selector(openSettings)), ("Quit CrossSync", #selector(quit))] {
                let item = NSMenuItem(title: title, action: action, keyEquivalent: title == "Quit CrossSync" ? "q" : "")
                item.target = self; menu.addItem(item)
            }
            statusItem?.menu = menu
            statusItem?.button?.performClick(nil)
            statusItem?.menu = nil
        } else { quickAccess?.toggle() }
    }
    @objc func openMain() { openMainAction?() }
    @objc func openFiles() { openFilesAction?() }
    @objc func openScreen() { openScreenAction?() }
    func startScreen(_ deviceID: String) {
        ScreenRequestState.shared.request(deviceID: deviceID)
        openScreen()
    }
    @objc func openQuickAccess() { quickAccess?.show() }
    @objc private func openNotifications() {
        AppEnvironment.shared.show(.notifications)
        openMain()
    }

    @objc private func openDevices() {
        AppEnvironment.shared.show(.devices)
        openMain()
    }

    private func openNotificationHistory() {
        AppEnvironment.shared.notificationsNavigation.archive = true
        openNotifications()
    }
    @objc func openSettings() { openSettingsAction?() }
    private func menuBarAnchor() -> (rect: NSRect, screen: NSScreen)? {
        guard let statusItem, statusItem.isVisible,
              let button = statusItem.button,
              let window = button.window,
              window.isVisible,
              !button.isHidden,
              let screen = window.screen
        else { return nil }
        return (window.convertToScreen(button.convert(button.bounds, to: nil)), screen)
    }

    private static func statusImage(named name: String) -> NSImage? {
        guard let url = Bundle.main.url(forResource: name, withExtension: "svg"),
              let image = NSImage(contentsOf: url) else { return nil }
        image.size = NSSize(width: 22, height: 22)
        image.isTemplate = true
        image.accessibilityDescription = "CrossSync"
        return image
    }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag { openMain() }
        DispatchQueue.main.async { Self.restoreVisibleWindows() }
        return true
    }
    static func restoreVisibleWindows() {
        let screens = NSScreen.screens.map(\.visibleFrame)
        guard !screens.isEmpty else { return }
        let mainWindowTitles = Set(MainSection.allCases.map(\.title) + ["CrossSync", "Clipboard Item"])
        for window in NSApp.windows where window.isVisible && !(window is NSPanel) {
            guard mainWindowTitles.contains(window.title) || window.title == "CrossSync Settings",
                  let frame = NativeWindowPlacement.accessibleFrame(for: window.frame, on: screens),
                  frame != window.frame
            else { continue }
            window.setFrame(frame, display: true, animate: false)
        }
    }
    @objc private func quit() { NSApp.terminate(nil) }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }
    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        commands.forEach(NotificationCenter.default.removeObserver)
        if let screenObserver { NotificationCenter.default.removeObserver(screenObserver) }
        bonjourAdvertiser.stop()
        subscription?.cancel(); systemActionSubscription?.cancel(); systemActions?.close(); systemActions = nil
        shortcut?.stop(); quickAccess?.close(); panels?.close()
        AppEnvironment.shared.close { NSApp.reply(toApplicationShouldTerminate: true) }
        return .terminateLater
    }
}
