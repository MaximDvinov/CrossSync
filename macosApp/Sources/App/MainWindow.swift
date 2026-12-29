import SwiftUI
import Accessibility
@preconcurrency import CrossSyncShared

enum MainSection: String, CaseIterable, Identifiable {
    case clipboard
    case notifications
    case devices
    case settings

    var id: String { rawValue }
    var title: String {
        switch self {
        case .clipboard: "Clipboard"
        case .notifications: "Notifications"
        case .devices: "Devices"
        case .settings: "Settings"
        }
    }
}

struct MainWindow: View {
    let environment: AppEnvironment
    var onOpenScreen: (String) -> Void = { _ in }
    @State private var clipboard: ClipboardStore?
    @State private var notifications: NotificationsStore?
    @State private var settings: SettingsStore?
    @State private var clipboardNavigation = ClipboardNavigationState()
    @State private var clipboardDetailsOpen = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var clearingNotifications = false
    @State private var pairing = false
    @State private var pairingBusy = false
    @State private var privateSendTarget: PrivateSendTarget?
    @State private var privateSendResult: String?
    @State private var copiedItemID: Int64?
    @State private var copyError: String?

    private struct PrivateSendTarget {
        let itemID: Int64
        let deviceID: String
        let deviceName: String
    }

    private var section: MainSection { environment.mainSection }

    var body: some View {
        VStack(spacing: 0) {
            if let error = environment.state.serverError { errorBanner(error) }
            if let error = environment.systemActionError {
                errorBanner(error) { environment.systemActionError = nil }
            }
            NavigationStack(path: Binding(
                get: { environment.navigationPath },
                set: { environment.navigationPath = $0 },
            )) {
                page(.clipboard)
                    .navigationDestination(for: MainSection.self) { destination in
                        page(destination)
                    }
            }
            .modifier(WorkspaceScrollHeader { workspaceHeader })
        }
        .modifier(WorkspacePage())
        .toolbarBackgroundVisibility(.hidden, for: .windowToolbar)
        .toolbar(removing: .title)
        .frame(minWidth: 500, minHeight: 398)
        .dropDestination(for: URL.self) { urls, _ in
            guard FileTransferService.shared.addFiles(urls) else { return false }
            NotificationCenter.default.post(name: .openFileTransfer, object: nil)
            return true
        }
        .preferredColorScheme(environment.appearance)
        .onChange(of: section) { _, section in
            if section == .clipboard {
                if clipboardNavigation.searching { clipboardNavigation.restoreSearchFocus = true }
            } else {
                closeClipboardDetails()
            }
            if section != .devices { pairing = false }
        }
        .onChange(of: selectedClipboardItem?.id) { _, _ in copiedItemID = nil }
        .onAppear {
            if clipboard == nil { clipboard = ClipboardStore(runtime: environment.runtime) }
            if notifications == nil { notifications = environment.observeNotifications() }
            if settings == nil { settings = SettingsStore(runtime: environment.runtime) }
        }
        .onDisappear {
            clipboard?.close(); notifications?.close(); settings?.close()
            clipboard = nil; notifications = nil; settings = nil
        }
        .sheet(isPresented: $clipboardDetailsOpen, onDismiss: restoreClipboardFocus) {
            clipboardInspector
                .modifier(WorkspaceScrollHeader {
                    WorkspaceHeader {
                        backButton(closeClipboardDetails)
                        Text("Clipboard Item")
                            .font(.system(size: 28, weight: .semibold))
                            .accessibilityAddTraits(.isHeader)
                        Spacer(minLength: 8)
                    }
                })
                .task(id: copiedItemID) {
                    guard copiedItemID != nil else { return }
                    try? await Task.sleep(for: .seconds(1.5))
                    if !Task.isCancelled { copiedItemID = nil }
                }
                .modifier(WorkspacePage())
                .frame(minWidth: 440, idealWidth: 520, minHeight: 320, idealHeight: 510)
                .onExitCommand(perform: closeClipboardDetails)
                .alert("Unable to copy", isPresented: Binding(
                    get: { copyError != nil },
                    set: { if !$0 { copyError = nil } }
                )) {
                    Button("OK", role: .cancel) { }
                } message: {
                    Text(copyError ?? "")
                }
        }
        .sheet(isPresented: $pairing, onDismiss: { settings?.send(.cancelPairing) }) {
            if let settings {
                PairingView(state: settings.state, retry: startPairing, close: { pairing = false })
                    .frame(width: 420, height: 500)
            }
        }
        .alert("Pairing is already open", isPresented: $pairingBusy) {
            Button("OK", role: .cancel) { }
        } message: {
            Text("Finish or close the pairing window before starting another session.")
        }
        .alert("Send without saving to history?", isPresented: Binding(
            get: { privateSendTarget != nil },
            set: { if !$0 { privateSendTarget = nil } }
        )) {
            Button("Send") {
                guard let target = privateSendTarget else { return }
                privateSendTarget = nil
                environment.runtime.sendPrivateClipboard(id: target.itemID, deviceId: target.deviceID) { error in
                    MainActor.assumeIsolated {
                        privateSendResult = error ?? "Sent to \(target.deviceName) without saving to its history."
                    }
                }
            }
            Button("Cancel", role: .cancel) { privateSendTarget = nil }
        } message: {
            Text("The selected text will be sent to \(privateSendTarget?.deviceName ?? "the device") without saving to its history.")
        }
        .alert("Private Clipboard", isPresented: Binding(
            get: { privateSendResult != nil },
            set: { if !$0 { privateSendResult = nil } }
        )) {
            Button("OK") { privateSendResult = nil }
        } message: {
            Text(privateSendResult ?? "")
        }
    }

    private func closeClipboardDetails() {
        clipboardDetailsOpen = false
    }

    private func restoreClipboardFocus() {
        if clipboardNavigation.searching {
            clipboardNavigation.restoreSearchFocus = true
        } else {
            clipboardNavigation.restoreListFocus = true
        }
    }

    private var workspaceHeader: some View {
        WorkspaceHeader {
            ZStack {
                if section == .clipboard {
                    ReiconGlyph(environment.state.connected ? .brand : .brandOffline, size: WorkspaceLayout.control)
                } else {
                    backButton(goBack)
                }
            }
            .frame(width: WorkspaceLayout.control, height: WorkspaceLayout.control)
            Text(section == .clipboard ? "CrossSync" : LocalizedStringKey(section.title))
                .font(.system(size: section == .clipboard ? 20 : 28, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
                .contentTransition(.opacity)
            Spacer(minLength: 8)
            if section == .clipboard {
                clipboardActions
            } else {
                sectionActions(section)
            }
        }
    }

    private func backButton(_ action: @escaping () -> Void) -> some View {
        WorkspaceIconButton(.back, "Back", action: action)
            .keyboardShortcut("[", modifiers: .command)
    }

    private var clipboardActions: some View {
        HStack(spacing: 10) {
            if clipboardNavigation.searching {
                WorkspaceIconButton(.xmark, "Close search", action: stopClipboardSearch)
            } else {
                WorkspaceIconButton(.search, "Search clipboard history", action: startClipboardSearch)
                    .keyboardShortcut("f", modifiers: .command)
            }
            WorkspaceIconButton(.bell, "Notifications") { show(.notifications) }
            Menu {
                Button("Devices") { show(.devices) }
                Button("File Transfer") { NotificationCenter.default.post(name: .openFileTransfer, object: nil) }
                Button("View Android Screen") { NotificationCenter.default.post(name: .openAndroidScreen, object: nil) }
            } label: {
                WorkspaceIconLabel(icon: .mobile, label: "Devices and sharing")
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .frame(width: WorkspaceLayout.control, height: WorkspaceLayout.control)
            .modifier(WorkspaceGlass(radius: WorkspaceLayout.control / 2))
            .accessibilityLabel("Devices and sharing")
            WorkspaceIconButton(.settings, "Settings") { show(.settings) }
        }
    }

    private var clipboardSearchField: some View {
        WorkspaceSearchField(
            text: $clipboardNavigation.search,
            prompt: "Search clipboard history",
            isPresented: clipboardNavigation.searching,
            restoreFocus: $clipboardNavigation.restoreSearchFocus,
            onSubmit: { openClipboardSearchResult() == .handled },
            onMove: { _ = moveClipboardSelection($0) },
            onCancel: stopClipboardSearch
        )
        .controlSize(.large)
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private func sectionActions(_ section: MainSection) -> some View {
        switch section {
        case .notifications:
            Button(role: .destructive) { clearingNotifications = true } label: {
                Text("Clear All…").workspaceActionLabel()
            }
            .workspaceGlassButton()
            .disabled(notifications?.state.notifications.isEmpty != false)
            .help("Clear notification history")
            .accessibilityLabel("Clear notification history")
            .confirmationDialog("Clear notification history?", isPresented: $clearingNotifications) {
                Button("Clear", role: .destructive) { notifications?.send(.clear) }
            } message: {
                Text("This removes the local history for all devices, including notifications hidden by search.")
            }
        case .devices:
            if settings?.state.devices.isEmpty == false {
                WorkspaceIconButton(.add, "Pair Android Device", action: startPairing)
            }
        case .clipboard, .settings:
            EmptyView()
        }
    }

    private func startPairing() {
        settings?.send(.pair { started in
            if started { pairing = true } else { pairingBusy = true }
        })
    }

    private func startClipboardSearch() {
        clipboardNavigation.searching = true
    }

    private func stopClipboardSearch() {
        clipboardNavigation.closeSearch()
    }

    private var clipboardSearchResults: [CopiedDataStable] {
        guard let state = clipboard?.state, !state.isHistoryLoading,
              state.historyQuery == clipboardNavigation.query else { return [] }
        return state.copiedDataList
    }

    private func moveClipboardSelection(_ direction: Int) -> KeyPress.Result {
        guard let state = clipboard?.state else { return .ignored }
        var position = clipboardNavigation.position(in: state)
        position.moveSelection(direction, among: clipboardSearchResults.map(\.id))
        clipboardNavigation.setPosition(position, in: state)
        return .handled
    }

    private func openClipboardSearchResult() -> KeyPress.Result {
        guard let state = clipboard?.state, let item = selectedClipboardItem ?? clipboardSearchResults.first else {
            return .ignored
        }
        var position = clipboardNavigation.position(in: state)
        position.selected = item.id
        clipboardNavigation.setPosition(position, in: state)
        clipboardDetailsOpen = true
        return .handled
    }

    private func show(_ destination: MainSection) {
        environment.show(destination)
    }

    private func goBack() {
        environment.goBack()
    }

    private var selectedClipboardItem: CopiedDataStable? {
        guard let state = clipboard?.state, state.historyQuery == clipboardNavigation.query,
              let id = clipboardNavigation.position(in: state).selected
        else { return nil }
        return state.copiedDataList.first { $0.id == id }
    }

    @ViewBuilder
    private var clipboardInspector: some View {
        Group {
            if let item = selectedClipboardItem {
                ClipboardItemInspector(item: item) {
                    Button {
                        clipboard?.send(.copy(item.id, { error, _ in
                            copyError = error
                            if error == nil {
                                copiedItemID = item.id
                                AccessibilityNotification.Announcement("Copied to clipboard").post()
                            }
                        }))
                    } label: {
                        Label { Text(copiedItemID == item.id ? "Copied" : "Copy") } icon: { ReiconGlyph() }
                            .workspaceActionLabel()
                    }
                    .workspaceGlassButton(prominent: true)
                    .animation(reduceMotion ? nil : WorkspaceLayout.motion, value: copiedItemID)
                    .accessibilityLabel(copiedItemID == item.id ? "Copied" : "Copy clipboard item")
                }
            } else {
                NativeEmptyState("Select an item", icon: .copy)
            }
        }
    }

    private func page(_ section: MainSection) -> some View {
        sectionContent(section)
            // NavigationStack can keep earlier routes behind the current page.
            .modifier(WorkspacePage())
            .navigationTitle(section == .clipboard ? "CrossSync" : section.title)
            .navigationBarBackButtonHidden()
    }

    @ViewBuilder
    private func sectionContent(_ section: MainSection) -> some View {
        switch section {
        case .clipboard:
            if let clipboard {
                VStack(spacing: 0) {
                    WorkspaceSearchReveal(isPresented: clipboardNavigation.searching, height: 40) {
                        clipboardSearchField
                            .padding(.horizontal, WorkspaceLayout.inset)
                            .padding(.bottom, 8)
                    }
                    ClipboardView(
                        state: clipboard.state,
                        onEvent: clipboard.send,
                        navigation: $clipboardNavigation,
                        onShowDetails: { clipboardDetailsOpen = true },
                        workspaceSearchFocused: clipboardNavigation.searching,
                        privateSendDevices: settings?.state.devices.filter {
                            environment.state.connectedDeviceIds.contains($0.id)
                        } ?? [],
                        onSendPrivately: { item, device in
                            privateSendTarget = PrivateSendTarget(itemID: item.id, deviceID: device.id, deviceName: device.name)
                        }
                    )
                }
            } else {
                ProgressView()
            }
        case .notifications:
            if let notifications {
                NotificationsView(
                    state: notifications.state,
                    onEvent: notifications.send,
                    navigation: Binding(
                        get: { environment.notificationsNavigation },
                        set: { environment.notificationsNavigation = $0 },
                    ),
                    drafts: environment.notificationDraftBinding,
                    needsDevice: settings?.state.devices.isEmpty == true,
                    onShowDevices: { show(.devices) }
                )
            } else {
                ProgressView()
            }
        case .settings:
            if let settings {
                SettingsView(
                    state: settings.state,
                    onEvent: settings.send,
                    isCategorySynced: settings.isCategorySynced,
                    onOpenDevices: { show(.devices) }
                )
            } else {
                ProgressView()
            }
        case .devices:
            if let settings {
                DevicesPage(
                    state: settings.state,
                    connectedDeviceIDs: environment.state.connectedDeviceIds,
                    onEvent: settings.send,
                    onOpenScreen: onOpenScreen,
                    onPair: startPairing
                )
            } else {
                ProgressView()
            }
        }
    }

    private func errorBanner(_ message: String, dismiss: (() -> Void)? = nil) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Label(message, systemImage: "exclamationmark.triangle").font(.callout)
            Spacer()
            if let dismiss { Button("Dismiss", action: dismiss) }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.quaternary)
    }
}
