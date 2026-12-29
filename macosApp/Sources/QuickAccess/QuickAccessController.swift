import SwiftUI
import Accessibility
@preconcurrency import CrossSyncShared

@MainActor
final class QuickAccessController {
    private var panel: NSPanel?
    private var previousApplication: NSRunningApplication?
    private var lastExternalApplication: NSRunningApplication?
    private var activationObserver: NSObjectProtocol?
    private let feedback = QuickAccessFeedback()
    private let selection = QuickAccessSelection()
    private let environment: AppEnvironment
    init(environment: AppEnvironment) {
        self.environment = environment
        activationObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification,
            object: nil,
            queue: .main,
        ) { [weak self] notification in
            guard let application = notification.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication,
                  application.processIdentifier != NSRunningApplication.current.processIdentifier
            else { return }
            MainActor.assumeIsolated { self?.lastExternalApplication = application }
        }
    }
    func toggle() {
        if let panel, panel.isVisible { hide(); return }
        show()
    }
    func show(notifications: Bool = false) {
        if let panel {
            guard panel.isVisible else { return }
            selection.setNotificationsVisible(notifications)
            panel.makeKeyAndOrderFront(nil)
            return
        }
        feedback.pasteMessage = nil
        selection.clipboardNavigation = ClipboardNavigationState()
        let frontmost = NSWorkspace.shared.frontmostApplication
        previousApplication = frontmost?.processIdentifier == NSRunningApplication.current.processIdentifier
            ? lastExternalApplication
            : frontmost ?? lastExternalApplication
        selection.showNotifications = notifications
        let mouse = NSEvent.mouseLocation
        let visible = NSScreen.screens.first(where: { NSMouseInRect(mouse, $0.frame, false) })?.visibleFrame ?? NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1000, height: 800)
        let panel = QuickAccessPanel(contentRect: NSRect(x: 0, y: 0, width: min(440, visible.width - 16), height: min(560, visible.height - 16)), styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        panel.onCancel = { [weak self] in
            guard let self else { return }
            if !selection.showNotifications && selection.clipboardNavigation.searching {
                selection.clipboardNavigation.closeSearch()
            } else {
                hide()
            }
        }
        panel.becomesKeyOnlyIfNeeded = false
        panel.title = "CrossSync"
        panel.isOpaque = false; panel.backgroundColor = .clear; panel.hasShadow = true
        panel.level = .floating; panel.isFloatingPanel = true
        panel.hidesOnDeactivate = false; panel.isReleasedWhenClosed = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        let content = NSHostingView(rootView: QuickAccessView(
            environment: environment,
            feedback: feedback,
            selection: selection,
            close: { [weak self] in self?.hide() },
            paste: { [weak self] revision in self?.paste(revision) },
        ))
        content.sizingOptions = []
        panel.contentView = content
        panel.setFrameOrigin(Self.position(mouse: mouse, visible: visible, size: panel.frame.size))
        self.panel = panel
        panel.makeKeyAndOrderFront(nil)
    }
    func hide(restoreFocus: Bool = true) {
        panel?.orderOut(nil); panel?.contentView = nil; panel = nil
        if restoreFocus { previousApplication?.activate(options: []) }
    }
    func close() {
        hide(restoreFocus: false)
        if let activationObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(activationObserver)
            self.activationObserver = nil
        }
    }
    private func paste(_ clipboardRevision: String?) {
        guard let panel, panel.isVisible else { return }
        panel.orderOut(nil)
        NativePaste.paste(into: previousApplication, clipboardRevision: clipboardRevision) { [weak self, weak panel] message in
            guard let self, let panel, self.panel === panel else { return }
            if let message {
                self.feedback.pasteMessage = message
                panel.makeKeyAndOrderFront(nil)
            } else {
                self.hide(restoreFocus: false)
            }
        }
    }
    static func position(mouse: NSPoint, visible: NSRect, size: NSSize) -> NSPoint {
        NSPoint(x: max(visible.minX + 8, min(mouse.x - size.width / 2, visible.maxX - size.width - 8)),
                y: max(visible.minY + 8, min(mouse.y - size.height, visible.maxY - size.height - 8)))
    }
}

@MainActor
private final class QuickAccessPanel: NSPanel {
    var onCancel: (() -> Void)?
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
    override func cancelOperation(_ sender: Any?) { onCancel?() }
    override func performKeyEquivalent(with event: NSEvent) -> Bool {
        if event.keyCode == 53 { onCancel?(); return true }
        return super.performKeyEquivalent(with: event)
    }
}

@MainActor
private final class QuickAccessFeedback: ObservableObject {
    @Published var pasteMessage: String?
}

@MainActor
private final class QuickAccessSelection: ObservableObject {
    @Published var showNotifications = false
    @Published var clipboardNavigation = ClipboardNavigationState()

    func setNotificationsVisible(_ visible: Bool) {
        withAnimation(WorkspaceLayout.navigationMotion) {
            showNotifications = visible
        }
    }
}

private struct QuickAccessView: View {
    let environment: AppEnvironment
    @ObservedObject var feedback: QuickAccessFeedback
    @ObservedObject var selection: QuickAccessSelection
    let close: () -> Void
    let paste: (String?) -> Void
    @State private var clipboard: ClipboardStore?
    @State private var notifications: NotificationsStore?
    @State private var notificationsNavigation = NotificationsNavigationState()
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        NavigationStack {
            page(notificationsVisible: false) {
                if let clipboard {
                    ClipboardView(state: clipboard.state, onEvent: clipboard.send, limit: environment.quickAccessSize,
                                  paste: paste, compact: true, navigation: $selection.clipboardNavigation)
                }
            }
            .navigationDestination(isPresented: $selection.showNotifications) {
                page(notificationsVisible: true) {
                    if let notifications {
                        NotificationsView(state: notifications.state, onEvent: notifications.send, compact: true,
                                          navigation: $notificationsNavigation, drafts: environment.notificationDraftBinding)
                    }
                }
            }
        }
        .modifier(WorkspacePage())
        .clipShape(RoundedRectangle(cornerRadius: 20))
        .overlay {
            RoundedRectangle(cornerRadius: 20)
                .strokeBorder(WorkspacePalette(scheme, contrast).rule)
                .allowsHitTesting(false)
        }
        .preferredColorScheme(environment.appearance)
        .onAppear {
            clipboard = ClipboardStore(runtime: environment.runtime)
            notifications = environment.observeNotifications()
        }
        .onDisappear { clipboard?.close(); notifications?.close(); clipboard = nil; notifications = nil }
        .onChange(of: feedback.pasteMessage) { _, message in
            if let message { AccessibilityNotification.Announcement(message).post() }
        }
        .onExitCommand(perform: close)
    }

    private func page<Content: View>(notificationsVisible: Bool, @ViewBuilder content: () -> Content) -> some View {
        content()
            .modifier(WorkspaceScrollHeader {
                VStack(spacing: 0) {
                    toolbar(notificationsVisible: notificationsVisible)
                    if let message = feedback.pasteMessage {
                        Label(message, systemImage: "command")
                            .font(.caption).foregroundStyle(WorkspacePalette(scheme, contrast).secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(8)
                            .background(WorkspacePalette(scheme, contrast).surface, in: RoundedRectangle(cornerRadius: 8))
                            .padding(.horizontal, 10).padding(.bottom, 8)
                    }
                }
            })
            .modifier(WorkspacePage())
            .navigationBarBackButtonHidden()
    }

    private func toolbar(notificationsVisible: Bool) -> some View {
        HStack(spacing: 8) {
            if notificationsVisible {
                WorkspaceIconButton(.back, "Back to clipboard", compact: true) {
                    selection.setNotificationsVisible(false)
                }
                Text("Notifications")
                    .font(.system(size: 16, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
            } else {
                Button { open(.openCrossSync) } label: {
                    HStack(spacing: 6) {
                        ReiconGlyph(brandIcon, size: 30)
                        Text("CrossSync").font(.system(size: 16, weight: .semibold))
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Open CrossSync")
                .help("Open CrossSync")
            }
            Spacer(minLength: 4)
            if notificationsVisible {
                WorkspaceIconButton(brandIcon, "Open CrossSync", compact: true) {
                    open(.openCrossSync)
                }
            } else {
                if !NativePaste.isTrusted { pasteOptions }
                WorkspaceIconButton(.bell, "Notifications", compact: true) {
                    selection.setNotificationsVisible(true)
                }
            }
            WorkspaceIconButton(.settings, "Settings", compact: true) {
                open(.openCrossSyncSettings)
            }
            WorkspaceIconButton(.xmark, "Close", compact: true, action: close)
                .help("Close (Escape)")
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
    }

    private var brandIcon: ReiconGlyph.Icon {
        environment.state.connected ? .brand : .brandOffline
    }

    private var pasteOptions: some View {
        Menu {
            Button("Enable Automatic Paste…") { NativePaste.requestAccessibility() }
        } label: {
            WorkspaceIconLabel(icon: .more, label: "Paste options", compact: true)
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .frame(width: WorkspaceLayout.compactControl, height: WorkspaceLayout.compactControl)
        .modifier(WorkspaceGlass(radius: WorkspaceLayout.compactControl / 2))
        .accessibilityLabel("Paste options")
        .help("Paste options")
    }

    private func open(_ destination: Notification.Name) {
        close()
        NotificationCenter.default.post(name: destination, object: nil)
    }
}

extension Notification.Name {
    static let openCrossSync = Notification.Name("CrossSync.OpenMain")
    static let openCrossSyncSettings = Notification.Name("CrossSync.OpenSettings")
}
