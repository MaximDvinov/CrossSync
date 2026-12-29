import SwiftUI
@preconcurrency import CrossSyncShared

enum NotificationsEvent {
    case dismiss(SyncedNotification)
    case open(SyncedNotification)
    case invoke(SyncedNotification, Int32)
    case reply(SyncedNotification, Int32, String, String)
    case clear
}

struct NotificationsNavigationState {
    var archive = false
    var searching = false
    var search = "" {
        didSet {
            if oldValue.trimmingCharacters(in: .whitespacesAndNewlines) != query {
                searchScrollAnchors.removeAll()
            }
        }
    }
    var scrollAnchors: [Bool: String] = [:]
    var searchScrollAnchors: [Bool: String] = [:]
    var openGroups = Set<String>()

    var query: String { search.trimmingCharacters(in: .whitespacesAndNewlines) }
}

struct NotificationDraft {
    var text = ""
    var actionIndex: Int32?
    var attemptID: String?
}

struct NotificationsView: View {
    private struct ListScope: Hashable {
        let archive: Bool
        let query: String
    }

    let state: NotificationState
    let onEvent: (NotificationsEvent) -> Void
    var compact = false
    var navigation: Binding<NotificationsNavigationState>? = nil
    var drafts: Binding<[String: NotificationDraft]>? = nil
    var needsDevice = false
    var onShowDevices: (() -> Void)? = nil
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var localNavigation = NotificationsNavigationState()
    @State private var revealed = false
    @FocusState private var searchFocused: Bool
    private var navigationState: Binding<NotificationsNavigationState> { navigation ?? $localNavigation }
    private var archive: Bool { navigationState.archive.wrappedValue }
    private var searching: Bool { navigationState.searching.wrappedValue }
    private var query: String { navigationState.wrappedValue.query }
    private var showsArchive: Bool { archive }
    private var scrollAnchor: Binding<String?> {
        let scope = ListScope(archive: archive, query: query)
        let navigation = navigationState
        let positions = scope.query.isEmpty ? navigation.scrollAnchors : navigation.searchScrollAnchors
        return Binding(
            get: { positions.wrappedValue[scope.archive] },
            set: { anchor in
                guard let anchor, navigation.wrappedValue.query == scope.query else { return }
                positions.wrappedValue[scope.archive] = anchor
            },
        )
    }
    @State private var clearing = false
    private var groups: [NotificationGroup] { visibleGroups(archive: archive, query: query) }

    private func visibleGroups(archive: Bool, query: String) -> [NotificationGroup] {
        let visible = state.notifications.filter {
            (archive ? !$0.isActive : $0.isActive) &&
                (query.isEmpty || $0.appName.localizedCaseInsensitiveContains(query) ||
                 ($0.hasPreview && ($0.title.localizedCaseInsensitiveContains(query) || $0.body.localizedCaseInsensitiveContains(query))))
        }
        let grouped = Dictionary(grouping: visible) { notification in
            notification.groupKey.isEmpty ? notificationID(notification) : "\(notification.deviceId):\(notification.packageName):\(notification.groupKey)"
        }
        return grouped.values.map { entries in
            let children = entries.filter { !$0.isGroupSummary }
            return NotificationGroup(notifications: (children.isEmpty ? entries : children).sorted {
                if $0.updatedAt == $1.updatedAt { return notificationID($0) < notificationID($1) }
                return $0.updatedAt > $1.updatedAt
            })
        }.sorted {
            let first = $0.notifications.first?.updatedAt ?? 0
            let second = $1.notifications.first?.updatedAt ?? 0
            return first == second ? $0.id < $1.id : first > second
        }
    }
    private func count(archive: Bool) -> Int {
        visibleGroups(archive: archive, query: "").reduce(0) { $0 + $1.notifications.count }
    }

    var body: some View {
        results
            .modifier(WorkspaceScrollHeader { controls })
            .confirmationDialog("Clear notification history?", isPresented: $clearing) {
                Button("Clear", role: .destructive) { onEvent(.clear) }
            } message: { Text("This removes the local history for all devices, including notifications hidden by search.") }
    }

    private var controls: some View {
        VStack(spacing: 0) {
            if let error = state.actionError {
                Label(error, systemImage: "exclamationmark.triangle")
                    .font(.callout)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(10)
                    .background(WorkspacePalette(scheme, contrast).surface, in: RoundedRectangle(cornerRadius: 10))
                    .padding(.horizontal, contentInset)
                    .padding(.bottom, 8)
            }
            HStack(spacing: 8) {
                filter
                if compact { clearButton }
            }
            .padding(.horizontal, contentInset)
            .padding(.bottom, compact ? 6 : 12)
            searchField
                .padding(.horizontal, contentInset)
                .padding(.bottom, 8)
            if let lastSync {
                Text("Last synced \(lastSync, style: .relative) ago")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, contentInset)
                    .padding(.bottom, 8)
            }
        }
    }

    @ViewBuilder private var results: some View {
        if state.isLoaded {
            cardList
        } else {
            ProgressView("Loading notifications").frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private var contentInset: CGFloat { compact ? 10 : WorkspaceLayout.inset }

    private var lastSync: Date? {
        guard !archive, state.connectedDeviceIds.isEmpty, state.lastSyncAtEpochMillis > 0 else { return nil }
        return Date(timeIntervalSince1970: Double(state.lastSyncAtEpochMillis) / 1000)
    }

    private var filter: some View {
        HStack(spacing: 8) {
            filterButton("Active (\(count(archive: false)))", archive: false)
            filterButton("Archive (\(count(archive: true)))", archive: true)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Notification filter")
    }

    private func filterButton(_ title: String, archive value: Bool) -> some View {
        let selected = archive == value
        let palette = WorkspacePalette(scheme, contrast)
        return Button {
            navigationState.archive.wrappedValue = value
        } label: {
            Text(title)
                .font(.system(size: 12, weight: .semibold))
                .frame(maxWidth: .infinity, minHeight: 28)
                .foregroundStyle(selected ? palette.background : palette.secondary)
                .background(selected ? palette.text : palette.control, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
        .animation(reduceMotion ? nil : WorkspaceLayout.motion, value: selected)
    }

    private var searchField: some View {
        let palette = WorkspacePalette(scheme, contrast)
        return HStack(spacing: 8) {
            Button {
                searchFocused = true
            } label: {
                ReiconGlyph(.search, size: 18).foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .keyboardShortcut("f", modifiers: .command)
            .accessibilityLabel("Focus notification search")
            TextField("Search notifications", text: navigationState.search)
                .textFieldStyle(.plain)
                .focused($searchFocused)
                .task {
                    guard searching else { return }
                    await Task.yield()
                    if !Task.isCancelled { searchFocused = true }
                }
                .onChange(of: searchFocused) { _, focused in navigationState.searching.wrappedValue = focused }
                .onExitCommand { stopSearch() }
            if !query.isEmpty {
                Button(action: stopSearch) {
                    ReiconGlyph(.xmark, size: 16)
                        .frame(width: 26, height: 24)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(.secondary)
                .accessibilityLabel("Clear search")
            }
        }
        .padding(.horizontal, 12)
        .frame(height: compact ? 32 : 40)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 8))
        .overlay {
            RoundedRectangle(cornerRadius: 8)
                .strokeBorder(searchFocused ? Color(nsColor: .keyboardFocusIndicatorColor) : palette.rule)
                .allowsHitTesting(false)
        }
    }

    private func stopSearch() {
        searchFocused = false
        navigationState.searching.wrappedValue = false
        navigationState.search.wrappedValue = ""
    }

    private var clearButton: some View {
        WorkspaceIconButton(.trash, "Clear notification history", compact: true) {
            clearing = true
        }
        .disabled(state.notifications.isEmpty)
    }

    @ViewBuilder private var empty: some View {
        if !query.isEmpty {
            NativeEmptyState("No results", icon: .search, message: "Try another search.")
        } else if showsArchive {
            NativeEmptyState("No archived notifications", icon: .notification)
        } else if needsDevice, let onShowDevices {
            NativeEmptyState("No Android device paired", icon: .notification,
                             message: "Pair a device to see its notifications on this Mac.") {
                Button(action: onShowDevices) {
                    Text("Open Devices").workspaceActionLabel()
                }
                .workspaceGlassButton(prominent: true)
            }
        } else {
            NativeEmptyState("No active notifications", icon: .notification,
                             message: "Notifications appear when your Android device is connected.")
        }
    }

    private var cardList: some View {
        let groups = groups
        let scope = ListScope(archive: archive, query: query)
        let anchor = scrollAnchor
        return ScrollViewReader { reader in
            ZStack {
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(groups) { entry in
                            Group {
                                let group = entry.notifications
                                if group.count > 1 {
                                    DisclosureGroup("\(group[0].appName) · \(group.count)", isExpanded: groupExpansion(entry.id)) {
                                        ForEach(group.map(NotificationItem.init)) { item in
                                            card(item.notification).transition(.opacity)
                                        }
                                    }
                                    .padding(10)
                                    .background(WorkspacePalette(scheme, contrast).surface,
                                                in: RoundedRectangle(cornerRadius: WorkspaceLayout.radius))
                                } else if let notification = group.first {
                                    card(notification)
                                }
                            }
                            .id(entry.id)
                            .transition(.opacity)
                        }
                    }
                    .scrollTargetLayout()
                    .padding(.horizontal, contentInset).padding(.bottom, 12)
                }
                .scrollPosition(id: anchor, anchor: .top)
                .accessibilityHidden(groups.isEmpty)
                .onChange(of: scope) { _, _ in
                    if let id = anchor.wrappedValue ?? groups.first?.id {
                        reader.scrollTo(id, anchor: .top)
                    }
                }
                if groups.isEmpty { empty.transition(.opacity) }
            }
            .animation(reduceMotion ? nil : WorkspaceLayout.historyMotion,
                       value: groups.map { $0.notifications.map(notificationID) })
        }
        .opacity(reduceMotion || revealed ? 1 : 0)
        .task {
            guard !revealed else { return }
            withAnimation(reduceMotion ? nil : WorkspaceLayout.historyMotion) {
                revealed = true
            }
        }
    }

    private func groupExpansion(_ id: String) -> Binding<Bool> {
        Binding(
            get: { navigationState.openGroups.wrappedValue.contains(id) },
            set: { expanded in
                if expanded {
                    navigationState.openGroups.wrappedValue.insert(id)
                } else {
                    navigationState.openGroups.wrappedValue.remove(id)
                }
            },
        )
    }

    private func card(_ notification: SyncedNotification) -> some View {
        NotificationCard(notification: notification, state: state, onEvent: onEvent, drafts: drafts, compact: compact)
    }

}

struct NotificationCard: View {
    let notification: SyncedNotification
    let state: NotificationState
    let onEvent: (NotificationsEvent) -> Void
    var popupDismiss: (() -> Void)? = nil
    var drafts: Binding<[String: NotificationDraft]>? = nil
    var compact = false
    @State private var localDraft = NotificationDraft()
    @FocusState private var replyFocused: Bool

    private var draft: Binding<NotificationDraft> {
        guard let drafts else { return $localDraft }
        let id = notificationID(notification)
        return Binding(
            get: { drafts.wrappedValue[id] ?? NotificationDraft() },
            set: { value in
                drafts.wrappedValue[id] = value.actionIndex == nil ? nil : value
            }
        )
    }

    private var reply: String { draft.text.wrappedValue }
    private var replyIndex: Int32? {
        get { draft.actionIndex.wrappedValue }
        nonmutating set { draft.actionIndex.wrappedValue = newValue }
    }
    private var replyAttemptID: String? {
        get { draft.attemptID.wrappedValue }
        nonmutating set { draft.attemptID.wrappedValue = newValue }
    }
    private var pending: Bool { state.pendingActions.contains(notificationID(notification)) }
    private var deviceConnected: Bool { state.connectedDeviceIds.contains(notification.deviceId) }
    private var replyOutcome: NotificationReplyOutcome? { state.replyOutcomes[notificationID(notification)] }
    var body: some View {
        NativeListRow(cornerRadius: compact ? 10 : 12) {
            content.padding(.horizontal, 10)
        }
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                if let appIcon = notification.media?.appIcon { NotificationImage(base64: appIcon, size: 16) }
                Text(notification.appName).fontWeight(.semibold).lineLimit(1)
                if !notification.isRead {
                    Circle().fill(Color.accentColor).frame(width: 5, height: 5)
                        .accessibilityLabel("Unread")
                }
                Spacer(minLength: 4)
                Text(Date(timeIntervalSince1970: Double(notification.postedAt) / 1000), style: .time)
                    .monospacedDigit()
                Button {
                    if let popupDismiss { popupDismiss() } else { onEvent(.dismiss(notification)) }
                } label: {
                    Image(systemName: "xmark")
                        .frame(width: 26, height: 22)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .help(popupDismiss == nil ? "Dismiss notification" : "Dismiss banner")
                .accessibilityLabel(popupDismiss == nil ? "Dismiss notification" : "Dismiss banner")
            }
            .font(.system(size: 10))
            .foregroundStyle(.secondary)
            HStack(alignment: .top) {
                if notification.hasPreview && notification.media?.avatar != nil { NotificationImage(base64: notification.media?.avatar, size: 36) }
                VStack(alignment: .leading, spacing: 4) {
                    Text(notification.hasPreview ? notification.title : "Content hidden")
                        .font(.system(size: 14, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                    if notification.hasPreview && !notification.body.isEmpty {
                        Text(notification.body).font(.system(size: 12))
                    }
                }
                .textSelection(.enabled)
            }
            if notification.hasPreview, let base64 = notification.media?.image, let data = Data(base64Encoded: base64), let image = NSImage(data: data) {
                Image(nsImage: image).resizable().scaledToFit().frame(maxHeight: 180).clipShape(RoundedRectangle(cornerRadius: 8))
                    .accessibilityLabel("Notification image")
            }
            if notification.isActive {
                if deviceConnected || !notification.actions.isEmpty || pending {
                    HStack(spacing: 8) {
                        if deviceConnected {
                            Button("Open on Android") { onEvent(.open(notification)) }
                                .disabled(pending)
                        }
                        if !notification.actions.isEmpty {
                            Menu("Actions") {
                                ForEach(notification.actions, id: \.index) { action in
                                    Button(action.title) {
                                        if action.supportsReply {
                                            replyIndex = action.index
                                            replyFocused = true
                                        } else {
                                            onEvent(.invoke(notification, action.index))
                                        }
                                    }
                                    .disabled(notificationActionIsDisabled(
                                        pending: pending,
                                        deviceConnected: deviceConnected,
                                        supportsReply: action.supportsReply
                                    ))
                                }
                            }
                        }
                        if pending { ProgressView("Sending action").controlSize(.small) }
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .padding(.top, 4)
                }
                if !deviceConnected {
                    Text("Android device offline")
                        .font(.caption).foregroundStyle(.secondary)
                }
                if let index = replyIndex, notification.actions.contains(where: { $0.index == index && $0.supportsReply }) {
                    HStack {
                        TextField("Reply", text: draft.text)
                            .textFieldStyle(.roundedBorder)
                            .focused($replyFocused)
                            .onSubmit { sendReply(index) }
                        Button("Send") { sendReply(index) }.disabled(reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || pending || !deviceConnected)
                    }
                    if let outcome = replyOutcome, outcome.attemptId == replyAttemptID,
                       outcome.submittedText == reply.trimmingCharacters(in: .whitespacesAndNewlines),
                       outcome.status != .sending, outcome.status != .socketWriteSucceeded,
                       let message = outcome.message {
                        Text(message).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .padding(.vertical, 8)
        .accessibilityElement(children: .contain)
        .onChange(of: replyOutcome?.status, initial: true) { _, _ in clearLocalReplyAfterSuccessfulWrite() }
        .onChange(of: replyOutcome?.attemptId) { _, _ in clearLocalReplyAfterSuccessfulWrite() }
    }
    private func sendReply(_ index: Int32) {
        guard !reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !pending, deviceConnected,
              notification.actions.contains(where: { $0.index == index && $0.supportsReply }) else { return }
        let attemptId = UUID().uuidString
        replyAttemptID = attemptId
        onEvent(.reply(notification, index, reply, attemptId))
    }
    private func clearLocalReplyAfterSuccessfulWrite() {
        guard drafts == nil, let attemptId = replyAttemptID,
              let outcome = replyOutcome,
              replyDraftShouldClear(text: reply, attemptId: attemptId, outcome: outcome) else { return }
        draft.wrappedValue = NotificationDraft()
    }
}

func replyDraftShouldClear(text: String, attemptId: String, outcome: NotificationReplyOutcome) -> Bool {
    outcome.matchesSuccessfulDraft(attemptId: attemptId, text: text.trimmingCharacters(in: .whitespacesAndNewlines))
}

func notificationActionIsDisabled(pending: Bool, deviceConnected: Bool, supportsReply: Bool) -> Bool {
    pending || (!supportsReply && !deviceConnected)
}

struct NotificationImage: View {
    let base64: String?
    let size: CGFloat
    var body: some View {
        Group {
            if let base64, let data = Data(base64Encoded: base64), let image = NSImage(data: data) {
                Image(nsImage: image).resizable().scaledToFit()
            } else { ReiconGlyph(.notification).foregroundStyle(.secondary) }
        }.frame(width: size, height: size).clipShape(RoundedRectangle(cornerRadius: size / 4)).accessibilityHidden(true)
    }
}

func notificationID(_ notification: SyncedNotification) -> String {
    NativePresentation.shared.notificationId(notification: notification)
}

struct NotificationItem: Identifiable {
    let notification: SyncedNotification
    var id: String { notificationID(notification) }
}

private struct NotificationGroup: Identifiable {
    let notifications: [SyncedNotification]
    var id: String {
        guard let first = notifications.first else { return "empty" }
        return first.groupKey.isEmpty ? notificationID(first) : "\(first.deviceId):\(first.packageName):\(first.groupKey)"
    }
}
