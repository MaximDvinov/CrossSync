import SwiftUI
import Combine
@preconcurrency import CrossSyncShared

@MainActor
final class NotificationPanels {
    private let preferredWidth: CGFloat = 380
    private let maximumHeight: CGFloat = 520
    private let environment: AppEnvironment
    private let openHistory: () -> Void
    private let menuBarAnchor: () -> (rect: NSRect, screen: NSScreen)?
    private var popup: NotificationPanel?
    private var livePanel: NotificationPanel?
    private var liveItem: NSStatusItem?
    private var subscription: StateSubscription?
    private var screenObserver: NSObjectProtocol?
    private var fileObserver: NSObjectProtocol?
    private var filePanel: NotificationPanel?
    private var filePanelShowsIncoming = false
    private var fileDismiss: Task<Void, Never>?
    private var fileSubscription: AnyCancellable?
    private var fileStatusItem: NSStatusItem?
    private var dismissedTransfers: Set<UUID> = []
    init(
        environment: AppEnvironment,
        openHistory: @escaping () -> Void = {},
        menuBarAnchor: @escaping () -> (rect: NSRect, screen: NSScreen)?,
    ) {
        self.environment = environment
        self.openHistory = openHistory
        self.menuBarAnchor = menuBarAnchor
        fileSubscription = FileTransferService.shared.$incoming.sink { [weak self] transfers in
            MainActor.assumeIsolated { self?.updateFileTransfers(transfers) }
        }
        fileObserver = NotificationCenter.default.addObserver(forName: .fileReceived, object: nil, queue: .main) { [weak self] notification in
            guard let url = notification.object as? URL, let id = notification.userInfo?["id"] as? UUID else { return }
            MainActor.assumeIsolated { self?.showReceivedFile(url, id: id) }
        }
        subscription = environment.runtime.watch { [weak self] value in
            MainActor.assumeIsolated { self?.update(value) }
        }
        screenObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil,
            queue: .main,
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.refreshPanelPositions() }
        }
    }
    private func update(_ state: MacRuntimeState) {
        if state.popups.isEmpty {
            closePopup()
        } else {
            presentPopups()
        }
        if let notification = state.liveUpdate {
            if liveItem == nil {
                liveItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
                liveItem?.button?.target = self
                liveItem?.button?.action = #selector(toggleLive)
            }
            let title = notification.hasPreview ? (notification.shortCriticalText.isEmpty ? notification.title : notification.shortCriticalText) : notification.appName
            liveItem?.button?.title = String(title.prefix(35))
            liveItem?.button?.image = NSImage(systemSymbolName: "bolt.circle", accessibilityDescription: "Live update")
        } else {
            if let liveItem { NSStatusBar.system.removeStatusItem(liveItem) }
            liveItem = nil
            closeLivePanel()
        }
    }
    @objc private func toggleLive() {
        if livePanel?.isVisible == true { closeLivePanel() }
        else if environment.state.liveUpdate != nil { showLive() }
    }
    private func showLive() {
        if livePanel == nil {
            let panel = makePanel(title: "Live Update")
            let content = NSHostingView(rootView: LiveNotification(environment: environment) { [weak self, weak panel] height in
                guard let self, let panel, livePanel === panel else { return }
                _ = positionLivePanel(panel, height: height)
            })
            content.sizingOptions = []
            panel.contentView = content
            livePanel = panel
        }
        guard let livePanel, positionLivePanel(livePanel) else {
            closeLivePanel()
            return
        }
        show(livePanel)
    }
    private func presentPopups() {
        let panel: NotificationPanel
        if let popup {
            panel = popup
        } else {
            panel = makePanel(title: "Notifications")
            let content = NSHostingView(rootView: PopupNotifications(environment: environment, openHistory: openHistory) { [weak self, weak panel] height in
                guard let self, let panel, popup === panel else { return }
                _ = positionPopup(panel, height: height)
            })
            content.sizingOptions = []
            panel.contentView = content
            popup = panel
        }
        guard positionPopup(panel) else {
            closePopup()
            return
        }
        show(panel)
    }
    private func refreshPanelPositions() {
        if let filePanel, filePanel.isVisible, let anchor = menuBarAnchor() {
            _ = position(filePanel, below: anchor.rect, on: anchor.screen, height: filePanel.preferredContentHeight)
        }
        if !environment.state.popups.isEmpty {
            presentPopups()
        }
        if let livePanel, livePanel.isVisible {
            if positionLivePanel(livePanel) { livePanel.orderFrontRegardless() }
            else { closeLivePanel() }
        }
    }
    private func closePopup() {
        popup?.orderOut(nil)
        popup?.contentView = nil
        popup = nil
    }

    private func closeLivePanel() {
        livePanel?.orderOut(nil)
        livePanel?.contentView = nil
        livePanel = nil
    }
    private func positionPopup(_ panel: NotificationPanel, height: CGFloat? = nil) -> Bool {
        guard let anchor = menuBarAnchor() else { return false }
        return position(panel, below: anchor.rect, on: anchor.screen, height: height)
    }
    private func positionLivePanel(_ panel: NotificationPanel, height: CGFloat? = nil) -> Bool {
        guard let liveItem,
              let button = liveItem.button,
              let window = button.window,
              window.isVisible,
              !button.isHidden,
              let screen = window.screen
        else { return false }
        let anchor = window.convertToScreen(button.convert(button.bounds, to: nil))
        return position(panel, below: anchor, on: screen, height: height)
    }

    private func position(_ panel: NotificationPanel, below anchor: NSRect, on screen: NSScreen, height: CGFloat?) -> Bool {
        if let height { panel.preferredContentHeight = height }
        let visible = screen.visibleFrame
        let gap: CGFloat = 8
        let availableHeight = min(anchor.minY, visible.maxY) - visible.minY - gap * 2
        let size = NSSize(
            width: min(preferredWidth, visible.width - gap * 2),
            height: min(panel.preferredContentHeight, maximumHeight, availableHeight),
        )
        guard let frame = BannerPlacement.frame(below: anchor, size: size, visibleFrame: visible, gap: gap) else { return false }
        if panel.frame != frame {
            panel.setFrame(frame, display: panel.isVisible)
            panel.invalidateShadow()
        }
        return true
    }

    private func makePanel(title: String) -> NotificationPanel {
        let panel = NotificationPanel(
            contentRect: NSRect(x: 0, y: 0, width: preferredWidth, height: 160),
            styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false,
        )
        panel.title = title
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.level = .floating
        panel.hidesOnDeactivate = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        return panel
    }

    private func show(_ panel: NSPanel) {
        guard !panel.isVisible, !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion else {
            panel.orderFrontRegardless()
            return
        }
        panel.alphaValue = 0
        panel.orderFrontRegardless()
        NSAnimationContext.runAnimationGroup { context in
            context.duration = 0.16
            panel.animator().alphaValue = 1
        }
    }

    private func showReceivedFile(_ url: URL, id: UUID) {
        if dismissedTransfers.remove(id) != nil {
            return
        }
        fileDismiss?.cancel()
        filePanel?.orderOut(nil)
        let panel = makePanel(title: "File Received")
        panel.preferredContentHeight = 100
        panel.contentView = NSHostingView(rootView:
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("File received").font(.headline)
                    Spacer()
                    Button("Close") { [weak self] in self?.closeFilePanel() }
                        .buttonStyle(.borderless)
                }
                Text(url.lastPathComponent).lineLimit(1).truncationMode(.middle)
                Button("Show in Finder") { NSWorkspace.shared.activateFileViewerSelecting([url]) }
            }
            .padding(16)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
        )
        filePanel = panel
        filePanelShowsIncoming = false
        guard let anchor = menuBarAnchor(), position(panel, below: anchor.rect, on: anchor.screen, height: 100) else { return }
        show(panel)
        fileDismiss = Task { [weak self, weak panel] in
            try? await Task.sleep(for: .seconds(6))
            guard !Task.isCancelled else { return }
            panel?.orderOut(nil)
            self?.filePanel = nil
        }
    }

    private func updateFileTransfers(_ transfers: [FileTransferService.Incoming]) {
        if let transfer = transfers.last {
            if fileStatusItem == nil {
                fileStatusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
                fileStatusItem?.button?.target = self
                fileStatusItem?.button?.action = #selector(showFileTransfers)
            }
            fileStatusItem?.button?.image = progressImage(transfer.progress)
            fileStatusItem?.button?.toolTip = "Receiving \(transfer.name) · \(Int(transfer.progress * 100))%"
            if !dismissedTransfers.contains(transfer.id) {
                if filePanel != nil && !filePanelShowsIncoming { closeFilePanel() }
                if filePanel == nil {
                    let panel = makePanel(title: "Receiving files")
                    panel.preferredContentHeight = 120
                    panel.contentView = NSHostingView(rootView: IncomingFileBanner { [weak self] in
                        self?.dismissFileTransfers()
                    })
                    filePanel = panel
                    filePanelShowsIncoming = true
                    if let anchor = menuBarAnchor(), position(panel, below: anchor.rect, on: anchor.screen, height: 120) {
                        show(panel)
                    }
                }
            }
        } else {
            if let fileStatusItem { NSStatusBar.system.removeStatusItem(fileStatusItem) }
            fileStatusItem = nil
            if filePanelShowsIncoming { closeFilePanel() }
        }
    }

    @objc private func showFileTransfers() {
        if filePanelShowsIncoming && filePanel?.isVisible == true {
            dismissFileTransfers()
            return
        }
        dismissedTransfers.removeAll()
        updateFileTransfers(FileTransferService.shared.incoming)
    }

    private func dismissFileTransfers() {
        dismissedTransfers.formUnion(FileTransferService.shared.incoming.map(\.id))
        closeFilePanel()
    }

    private func closeFilePanel() {
        fileDismiss?.cancel()
        filePanel?.orderOut(nil)
        filePanel = nil
        filePanelShowsIncoming = false
    }

    private func progressImage(_ progress: Double) -> NSImage {
        let image = NSImage(size: NSSize(width: 18, height: 18), flipped: false) { rect in
            let bounds = rect.insetBy(dx: 2, dy: 2)
            NSColor.labelColor.withAlphaComponent(0.25).setStroke()
            let track = NSBezierPath(ovalIn: bounds)
            track.lineWidth = 2
            track.stroke()
            NSColor.labelColor.setStroke()
            let arc = NSBezierPath()
            arc.lineWidth = 2
            arc.lineCapStyle = .round
            arc.appendArc(withCenter: NSPoint(x: rect.midX, y: rect.midY),
                          radius: bounds.width / 2, startAngle: 90,
                          endAngle: 90 - 360 * min(1, max(0, progress)), clockwise: true)
            arc.stroke()
            return true
        }
        image.isTemplate = true
        return image
    }
    func close() {
        fileSubscription?.cancel()
        if let fileStatusItem { NSStatusBar.system.removeStatusItem(fileStatusItem) }
        fileDismiss?.cancel()
        filePanel?.orderOut(nil)
        if let fileObserver { NotificationCenter.default.removeObserver(fileObserver) }
        if let screenObserver { NotificationCenter.default.removeObserver(screenObserver) }
        subscription?.cancel()
        closePopup()
        closeLivePanel()
        if let liveItem { NSStatusBar.system.removeStatusItem(liveItem) }
    }
}

private struct IncomingFileBanner: View {
    @ObservedObject private var transfers = FileTransferService.shared
    let dismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Receiving file").font(.headline)
                Spacer()
                Button("Close", action: dismiss).buttonStyle(.borderless)
            }
            if let file = transfers.incoming.last {
                HStack {
                    Text(file.name).lineLimit(1).truncationMode(.middle)
                    Spacer()
                    Text(file.progress, format: .percent.precision(.fractionLength(0))).monospacedDigit()
                }
                ProgressView(value: file.progress)
                    .animation(.linear(duration: 0.15), value: file.progress)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
    }
}

private final class NotificationPanel: NSPanel {
    var preferredContentHeight: CGFloat = 160
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
}

private struct PopupNotifications: View {
    let environment: AppEnvironment
    let openHistory: () -> Void
    let updateHeight: (CGFloat) -> Void
    @State private var store: NotificationsStore?
    var body: some View {
        let items = environment.state.popups.map(NotificationItem.init)
        NotificationPanelContent(updateHeight: updateHeight) {
            Text("Notifications")
                .font(.system(size: 13, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            Text(items.count.formatted())
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(.primary.opacity(0.08), in: Capsule())
                .accessibilityLabel("\(items.count) notifications")
            Spacer(minLength: 4)
            headerButton("Open History") {
                openHistory()
                dismissAllPopups()
            }
            headerButton(items.count > 1 ? "Dismiss All" : "Dismiss", action: dismissAllPopups)
        } rows: {
            if let store {
                ForEach(items) { item in
                    NotificationCard(
                        notification: item.notification,
                        state: store.state,
                        onEvent: store.send,
                        popupDismiss: { environment.runtime.dismissPopup(id: item.id) },
                        drafts: environment.notificationDraftBinding,
                        compact: true,
                    )
                }
            }
        }
        .preferredColorScheme(environment.appearance)
        .onAppear { store = environment.observeNotifications() }
        .onDisappear { store?.close(); store = nil }
    }

    private func dismissAllPopups() {
        for notification in environment.state.popups {
            environment.runtime.dismissPopup(id: notificationID(notification))
        }
    }

    private func headerButton(_ title: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(title, action: action)
            .buttonStyle(.glass)
    }
}

private struct LiveNotification: View {
    let environment: AppEnvironment
    let updateHeight: (CGFloat) -> Void
    @State private var store: NotificationsStore?
    var body: some View {
        NotificationPanelContent(updateHeight: updateHeight) {
            Text("Live Update")
                .font(.system(size: 13, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 4)
        } rows: {
            if let store, let notification = environment.state.liveUpdate {
                NotificationCard(
                    notification: notification,
                    state: store.state,
                    onEvent: store.send,
                    drafts: environment.notificationDraftBinding,
                    compact: true,
                )
            }
        }
        .preferredColorScheme(environment.appearance)
        .onAppear { store = environment.observeNotifications() }
        .onDisappear { store?.close(); store = nil }
    }
}

private struct NotificationPanelContent<Header: View, Rows: View>: View {
    let updateHeight: (CGFloat) -> Void
    @ViewBuilder let header: () -> Header
    @ViewBuilder let rows: () -> Rows
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    private let inset: CGFloat = 10
    private let headerHeight: CGFloat = 30
    private let spacing: CGFloat = 8

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20)
        VStack(spacing: spacing) {
            HStack(spacing: 6, content: header)
                .frame(height: headerHeight)
                .controlSize(.small)
                .padding(.horizontal, inset)

            ScrollView {
                VStack(spacing: spacing, content: rows)
                    .fixedSize(horizontal: false, vertical: true)
                    .onGeometryChange(for: CGFloat.self) { geometry in
                        ceil(geometry.size.height)
                    } action: { height in
                        guard height > 0 else { return }
                        updateHeight(height + headerHeight + spacing + inset * 2)
                    }
                    .padding(.horizontal, inset)
            }
        }
        .padding(.vertical, inset)
        .modifier(WorkspacePage())
        .clipShape(shape)
        .overlay {
            shape.strokeBorder(WorkspacePalette(scheme, contrast).rule)
                .allowsHitTesting(false)
        }
    }
}
