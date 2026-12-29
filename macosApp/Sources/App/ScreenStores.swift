import SwiftUI
import Observation
import ServiceManagement
@preconcurrency import CrossSyncShared

enum ClipboardEvent {
    case selectCategory(Int64)
    case searchHistory(String)
    case loadMoreHistory
    case copy(Int64, @MainActor (String?, String?) -> Void)
    case delete(Int64)
    case move(Int64, Int64)
    case clear
    case setPinned(Int64, Bool)
}

enum SettingsEvent {
    case autoStart(Bool), theme(String), retention(Int32), quickSize(Int32)
    case notificationRetention(Int32), delivery(String), clipboardImages(Bool), syncPaused(Bool), notificationRule(String, String)
    case addCategory(String), renameCategory(Int64, String), deleteCategory(Int64), categorySync(Int64, Bool)
    case exclude(String), include(String), pair((Bool) -> Void), cancelPairing, unpair(String)
    case requestNotifications(@MainActor @Sendable (String) -> Void)
    case enablePaste, openPermissions(Bool), openLoginItems
}

@MainActor @Observable
final class ClipboardStore {
    let model: ClipboardScreenModel
    var state: ClipboardState
    private var subscription: StateSubscription?
    init(runtime: MacRuntime) {
        model = runtime.clipboardScreen()
        state = model.current
        subscription = model.watch { [weak self] value in
            MainActor.assumeIsolated { self?.state = value }
        }
    }
    func send(_ event: ClipboardEvent) {
        switch event {
        case .selectCategory(let id): model.selectCategory(id: id)
        case .searchHistory(let query): model.searchHistory(query: query)
        case .loadMoreHistory: model.loadMoreHistory()
        case .copy(let id, let completed):
            model.doCopyWithRevision(id: id) { error, revision in
                MainActor.assumeIsolated { completed(error, revision) }
            }
        case .delete(let id): model.delete(id: id)
        case .move(let id, let category): model.moveToCategory(id: id, categoryId: category)
        case .clear: model.clear()
        case .setPinned(let id, let pinned): model.setPinned(id: id, pinned: pinned)
        }
    }
    func close() {
        guard subscription != nil else { return }
        subscription?.cancel(); subscription = nil; model.close()
    }
    isolated deinit { close() }
}

@MainActor @Observable
final class NotificationsStore {
    let model: NotificationsScreenModel
    var state: NotificationState
    private var subscription: StateSubscription?
    init(model: NotificationsScreenModel) {
        self.model = model
        state = model.current
        subscription = model.watch { [weak self] value in
            MainActor.assumeIsolated { self?.state = value }
        }
    }
    func send(_ event: NotificationsEvent) {
        switch event {
        case .dismiss(let notification): model.dismiss(notification: notification)
        case .open(let notification): model.open(notification: notification)
        case .invoke(let notification, let index): model.invoke(notification: notification, index: index)
        case .reply(let notification, let index, let text, let attemptId):
            model.reply(notification: notification, index: index, text: text, attemptId: attemptId)
        case .clear: model.clear()
        }
    }
    func close() {
        subscription?.cancel()
        subscription = nil
    }
    isolated deinit { close() }
}

@MainActor @Observable
final class SettingsStore {
    let model: SettingsScreenModel
    var state: SettingState
    private var subscription: StateSubscription?
    init(runtime: MacRuntime) {
        model = runtime.settingsScreen()
        state = model.current
        subscription = model.watch { [weak self] value in
            MainActor.assumeIsolated { self?.state = value }
        }
    }
    func send(_ event: SettingsEvent) {
        switch event {
        case .autoStart(let enabled): model.setAutoStart(enabled: enabled)
        case .theme(let value): model.setTheme(value: value)
        case .retention(let days): model.setRetention(days: days)
        case .quickSize(let size): model.setQuickSize(size: size)
        case .notificationRetention(let days): model.setNotificationRetention(days: days)
        case .delivery(let value): model.setDelivery(value: value)
        case .clipboardImages(let enabled): model.setClipboardImagesEnabled(enabled: enabled)
        case .syncPaused(let paused): model.setSyncPaused(paused: paused)
        case .notificationRule(let id, let value): model.setNotificationRule(packageName: id, value: value)
        case .addCategory(let name): model.addCategory(name: name)
        case .renameCategory(let id, let name): model.renameCategory(id: id, name: name)
        case .deleteCategory(let id): model.deleteCategory(id: id)
        case .categorySync(let id, let enabled): model.setCategorySynced(id: id, enabled: enabled)
        case .exclude(let id): model.exclude(id: id)
        case .include(let id): model.include(id: id)
        case .pair(let completed): completed(model.pair())
        case .cancelPairing: model.cancelPairing()
        case .unpair(let id): model.unpair(id: id)
        case .requestNotifications(let completed): AppEnvironment.shared.notifications.requestAuthorization(completed: completed)
        case .enablePaste: NativePaste.requestAccessibility()
        case .openPermissions(let notifications):
            if notifications, let url = URL(string: "x-apple.systempreferences:com.apple.preference.notifications") {
                NSWorkspace.shared.open(url)
            } else { NativePaste.openAccessibilitySettings() }
        case .openLoginItems: SMAppService.openSystemSettingsLoginItems()
        }
    }
    func isCategorySynced(_ id: Int64) -> Bool { model.isCategorySynced(id: id) }
    func close() {
        guard subscription != nil else { return }
        subscription?.cancel(); subscription = nil; model.close()
    }
    isolated deinit { close() }
    var colorScheme: ColorScheme? {
        switch state.themeMode.name {
        case "LIGHT": .light
        case "DARK": .dark
        default: nil
        }
    }
}

@MainActor @Observable
final class AppEnvironment {
    static let shared = AppEnvironment()
    let desktop = MacDesktopServices()
    let crypto = CryptoKitOperations()
    let notifications = SystemNotifications()
    let runtime: MacRuntime
    var state: MacRuntimeState
    var appearance: ColorScheme?
    var systemActionError: String?
    var notificationDrafts: [String: NotificationDraft] = [:]
    var notificationDraftBinding: Binding<[String: NotificationDraft]> {
        Binding(get: { self.notificationDrafts }, set: { self.notificationDrafts = $0 })
    }
    private var sharedNotificationsModel: NotificationsScreenModel?
    private var notificationActions: StateSubscription?
    var navigationPath: [MainSection] = []
    var mainSection: MainSection { navigationPath.last ?? .clipboard }

    func show(_ section: MainSection) {
        guard section != mainSection else { return }
        withAnimation(WorkspaceLayout.navigationMotion) {
            if section == .clipboard {
                navigationPath.removeAll()
            } else if let lastIndex = navigationPath.lastIndex(of: section) {
                navigationPath.removeSubrange(navigationPath.index(after: lastIndex)...)
            } else {
                navigationPath.append(section)
            }
        }
    }

    func goBack() {
        guard !navigationPath.isEmpty else { return }
        withAnimation(WorkspaceLayout.navigationMotion) {
            _ = navigationPath.removeLast()
        }
    }
    var notificationsNavigation = NotificationsNavigationState()
    private var subscription: StateSubscription?
    private let appearanceModel: SettingsScreenModel
    private var appearanceSubscription: StateSubscription?
    private init() {
        runtime = MacRuntime(desktop: desktop, crypto: crypto, system: notifications,
                             dataDirectory: MacDesktopServices.dataDirectory.path, settingsSuite: "com.cross.sync.macos.preferences", listenPort: 33333)
        state = runtime.current
        appearanceModel = runtime.settingsScreen()
        subscription = runtime.watch { [weak self] value in
            MainActor.assumeIsolated { self?.state = value }
        }
        appearanceSubscription = appearanceModel.watch { [weak self] value in
            MainActor.assumeIsolated {
                self?.appearance = value.themeMode.name == "LIGHT" ? .light : value.themeMode.name == "DARK" ? .dark : nil
            }
        }
    }
    var quickAccessSize: Int { Int(appearanceModel.current.quickAccessHistorySize) }
    func observeNotifications() -> NotificationsStore {
        if let sharedNotificationsModel { return NotificationsStore(model: sharedNotificationsModel) }
        let model = runtime.notificationsScreen()
        sharedNotificationsModel = model
        notificationActions = model.watchActions { [weak self] state in
            MainActor.assumeIsolated {
                guard let self else { return }
                for (id, draft) in self.notificationDrafts {
                    if let attemptID = draft.attemptID, let outcome = state.replyOutcomes[id],
                       replyDraftShouldClear(text: draft.text, attemptId: attemptID, outcome: outcome) {
                        self.notificationDrafts.removeValue(forKey: id)
                    }
                }
            }
        }
        return NotificationsStore(model: model)
    }

    func close(completed: @escaping () -> Void) {
        subscription?.cancel(); appearanceSubscription?.cancel()
        notificationActions?.cancel()
        appearanceModel.close(); runtime.close(completed: completed)
    }
}
