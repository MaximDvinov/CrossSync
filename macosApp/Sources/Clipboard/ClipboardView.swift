import SwiftUI
import AppKit
import Accessibility
@preconcurrency import CrossSyncShared

struct ClipboardListPosition {
    var selected: Int64?
    var scrollAnchor: Int64?
    var scrollOffset: CGFloat?

    mutating func moveSelection(_ direction: Int, among ids: [Int64]) {
        guard !ids.isEmpty else { return }
        let index = ids.firstIndex { $0 == selected }
        let next = index.map { min(max($0 + direction, 0), ids.count - 1) } ?? 0
        selected = ids[next]
        scrollAnchor = selected
        scrollOffset = nil
    }
}

struct ClipboardNavigationState {
    var historyPositions: [Int64: ClipboardListPosition] = [:]
    var searchPositions: [Int64: ClipboardListPosition] = [:]
    var search = "" {
        didSet {
            if oldValue.trimmingCharacters(in: .whitespacesAndNewlines) != query {
                searchPositions.removeAll()
            }
        }
    }
    var searching = false
    var restoreListFocus = false
    var restoreSearchFocus = false

    var query: String { search.trimmingCharacters(in: .whitespacesAndNewlines) }

    mutating func closeSearch() {
        search = ""
        searching = false
        restoreSearchFocus = false
    }

    func position(in state: ClipboardState) -> ClipboardListPosition {
        let category = state.selectedCategory?.id ?? -1
        let positions = query.isEmpty ? historyPositions : searchPositions
        return positions[category] ?? ClipboardListPosition()
    }

    mutating func setPosition(_ position: ClipboardListPosition, in state: ClipboardState) {
        let category = state.selectedCategory?.id ?? -1
        if query.isEmpty {
            historyPositions[category] = position
        } else {
            searchPositions[category] = position
        }
    }
}

struct ClipboardView: View {
    private struct ListScope: Hashable {
        let categoryID: Int64
        let query: String
    }

    private struct ListSnapshot: Equatable {
        let scope: ListScope
        let items: [CopiedDataStable]
        let hasMore: Bool
    }

    private enum HistoryScrollTarget {
        case item(Int64, UnitPoint)
        case offset(CGFloat)
    }

    private struct RowGeometry: Equatable {
        let frame: CGRect
        let viewportHeight: CGFloat

        var alignment: UnitPoint {
            let travel = viewportHeight - frame.height
            return abs(travel) > 1 ? UnitPoint(x: 0.5, y: frame.minY / travel) : .top
        }
    }

    private final class HistoryGeometry {
        var rows: [Int64: RowGeometry] = [:]
    }

    let state: ClipboardState
    let onEvent: (ClipboardEvent) -> Void
    var limit: Int? = nil
    var paste: ((String?) -> Void)? = nil
    var compact = false
    var navigation: Binding<ClipboardNavigationState>? = nil
    var onShowDetails: (() -> Void)? = nil
    var workspaceSearchFocused = false
    var privateSendDevices: [DeviceData] = []
    var onSendPrivately: ((CopiedDataStable, DeviceData) -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var localNavigation = ClipboardNavigationState()
    @State private var displayedHistory: ListSnapshot?
    @State private var historyScrollPosition = ScrollPosition(idType: Int64.self)
    @State private var historyGeometry = HistoryGeometry()
    @State private var historyOffset: CGFloat = 0
    @State private var visibleHistoryIDs: [Int64] = []
    @State private var historyScrollTarget: HistoryScrollTarget?
    @State private var historyRestoreScope: ListScope?
    @FocusState private var listFocused: Bool
    @State private var clearing = false
    @State private var copyError: String?
    @State private var copied = false
    @State private var previewing = false

    private var navigationState: Binding<ClipboardNavigationState> { navigation ?? $localNavigation }
    private var isQuickAccess: Bool { onShowDetails == nil }
    private var contentInset: CGFloat { isQuickAccess ? 10 : 20 }
    private var listScope: ListScope {
        ListScope(categoryID: state.selectedCategory?.id ?? -1, query: query)
    }
    private var listPosition: Binding<ClipboardListPosition> { position(in: listScope) }

    private func position(in scope: ListScope) -> Binding<ClipboardListPosition> {
        let positions = scope.query.isEmpty ? navigationState.historyPositions : navigationState.searchPositions
        return Binding(
            get: { positions.wrappedValue[scope.categoryID] ?? ClipboardListPosition() },
            set: { positions.wrappedValue[scope.categoryID] = $0 },
        )
    }
    private var selected: Int64? {
        get { listPosition.selected.wrappedValue }
        nonmutating set { listPosition.selected.wrappedValue = newValue }
    }
    private var searching: Bool { navigationState.searching.wrappedValue }
    private var query: String { navigationState.wrappedValue.query }
    private var historySnapshot: ListSnapshot? {
        guard !state.isHistoryLoading, state.historyQuery == query else { return nil }
        let history = state.copiedDataList
        return ListSnapshot(
            scope: listScope,
            items: limit.map { Array(history.prefix(max(0, $0))) } ?? history,
            hasMore: state.hasMoreCopiedData
        )
    }
    private var items: [CopiedDataStable] { historySnapshot?.items ?? [] }
    private var selectedItem: CopiedDataStable? { items.first { $0.id == selected } }

    var body: some View {
        VStack(spacing: 0) {
            if isQuickAccess {
                WorkspaceSearchReveal(isPresented: searching, height: WorkspaceLayout.compactControl) {
                    searchField.padding(.horizontal, contentInset)
                }
            }
            focusedHistory
                .modifier(WorkspaceScrollHeader { categoryRow })
            if isQuickAccess && compact { quickAccessFooter }
        }
        .overlay(alignment: .bottomTrailing) {
            if copied && !isQuickAccess {
                Label("Copied", systemImage: "checkmark")
                    .font(.callout.weight(.medium))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .modifier(WorkspaceGlass())
                    .padding(WorkspaceLayout.inset)
                    .accessibilityHidden(true)
                    .allowsHitTesting(false)
                    .transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : WorkspaceLayout.motion, value: copied)
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(for: .seconds(1.5))
            if !Task.isCancelled { copied = false }
        }
        .task(id: quickAccessResults) {
            if let limit, items.count < limit, state.hasMoreCopiedData, !state.isHistoryLoading {
                onEvent(.loadMoreHistory)
            }
        }
        .onChange(of: query, initial: true) { _, value in
            onEvent(.searchHistory(value))
        }
        .onChange(of: historySnapshot, initial: true) { _, snapshot in updateHistory(snapshot) }
        .onDisappear {
            if let scope = displayedHistory?.scope { saveHistoryOffset(in: scope) }
        }
        .onChange(of: state.currentCopiedData?.id) { _, id in
            if isQuickAccess, let id, items.contains(where: { $0.id == id }) { selected = id }
        }
        .onChange(of: selected) { _, _ in
            copied = false
        }
        .sheet(isPresented: $previewing) {
            VStack(spacing: 0) {
                HStack {
                    Text("Clipboard Item").font(.headline)
                    Spacer()
                    Button { previewing = false } label: { Text("Done").workspaceActionLabel() }
                        .workspaceGlassButton()
                }
                .padding(14)
                Divider()
                preview
            }.frame(width: 560, height: 560)
        }
        .confirmationDialog("Clear history in this category?", isPresented: $clearing) {
            Button("Clear History", role: .destructive) { onEvent(.clear) }
        } message: { Text("This removes all items in the selected category, including items hidden by search.") }
        .alert("Unable to copy", isPresented: Binding(get: { copyError != nil }, set: { if !$0 { copyError = nil } })) {
            Button("OK", role: .cancel) { }
        } message: { Text(copyError ?? "") }
    }

    private var focusedHistory: some View {
        history
            .focusable()
            .focusEffectDisabled()
            .focused($listFocused)
            .task(id: searching) {
                guard !searching else { return }
                await Task.yield()
                if !Task.isCancelled { listFocused = true }
            }
            .onChange(of: navigationState.restoreListFocus.wrappedValue, initial: true) { _, restore in
                guard restore else { return }
                listFocused = true
                navigationState.restoreListFocus.wrappedValue = false
            }
            .onKeyPress(.upArrow) { navigateHistory(-1) }
            .onKeyPress(.downArrow) { navigateHistory(1) }
            .onKeyPress(.return) {
                guard listFocused else { return .ignored }
                return activateSelectedItem()
            }
            .onKeyPress("f", phases: .down) { press in
                guard listFocused,
                      press.modifiers.intersection([.command, .control, .option, .shift]) == .command
                else { return .ignored }
                beginSearch()
                return .handled
            }
            .onKeyPress("c", phases: .down) { press in
                guard listFocused,
                      press.modifiers.intersection([.command, .control, .option, .shift]) == .command,
                      let item = selectedItem ?? items.first else { return .ignored }
                copy(item, pasteAfterCopy: false)
                return .handled
            }
            .onKeyPress(characters: .alphanumerics.union(.punctuationCharacters).union(.symbols)) { press in
                guard listFocused, isQuickAccess,
                      press.modifiers.intersection([.command, .control]).isEmpty
                else { return .ignored }
                beginSearch()
                navigationState.search.wrappedValue.append(contentsOf: press.characters)
                return .handled
            }
            .onDeleteCommand { if listFocused, let selectedItem { onEvent(.delete(selectedItem.id)) } }
    }

    private var quickAccessResults: [Int64] {
        isQuickAccess ? items.map(\.id) : []
    }

    private var quickAccessFooter: some View {
        HStack {
            Text(copied ? "Copied to clipboard" : "\(items.count) items")
            Spacer()
            Text(paste == nil ? "↑↓ Select · ↵ Copy" : "↑↓ Select · ↵ Paste")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .padding(.horizontal, contentInset)
        .padding(.vertical, 7)
    }

    private var searchField: some View {
        WorkspaceSearchField(
            text: navigationState.search,
            prompt: "Search clipboard history",
            isPresented: searching,
            onSubmit: { activateSelectedItem() == .handled },
            onMove: moveSelection,
            onCancel: stopSearch
        )
    }

    private func beginSearch() {
        navigationState.searching.wrappedValue = true
    }

    private func stopSearch() {
        navigationState.wrappedValue.closeSearch()
    }

    private var clearButton: some View {
        Button(role: .destructive) { clearing = true } label: {
            Text("Clear All…").workspaceActionLabel(compact: true)
        }
        .workspaceGlassButton(compact: true)
        .disabled(state.isHistoryLoading || (query.isEmpty && state.copiedDataList.isEmpty))
        .help("Clear clipboard history")
    }

    private var categoryRow: some View {
        HStack(spacing: isQuickAccess ? 6 : 12) {
            ClipboardCategoryPicker(
                categories: state.categories,
                selection: state.selectedCategory?.id ?? -1,
                compact: isQuickAccess,
                onEvent: onEvent
            )
            if !isQuickAccess {
                clearButton
            } else {
                WorkspaceIconButton(searching ? .xmark : .search,
                                    searching ? "Close search" : "Search clipboard history", compact: true) {
                    if searching { stopSearch() } else { beginSearch() }
                }
                .keyboardShortcut("f", modifiers: .command)
                WorkspaceIconButton(.trash, "Clear clipboard history", compact: true) {
                    clearing = true
                }
                .disabled(state.isHistoryLoading || (query.isEmpty && state.copiedDataList.isEmpty))
            }
        }
        .padding(.horizontal, contentInset)
        .padding(.top, isQuickAccess ? 6 : 12)
        .padding(.bottom, isQuickAccess ? 7 : 12)
    }

    private func updateHistory(_ snapshot: ListSnapshot?) {
        // Keep the existing rows in the scroll view while the new query is loading.
        guard let snapshot else { return }
        let previous = displayedHistory
        let ids = snapshot.items.map(\.id)
        let previousIDs = previous?.items.map(\.id) ?? []
        let appendingPage = previous?.scope == snapshot.scope && previous?.hasMore == true &&
            ids.count > previousIDs.count && ids.starts(with: previousIDs)
        let animate = !reduceMotion && (previous == nil || ids != previousIDs) && !appendingPage

        if !ids.isEmpty, !ids.contains(where: { $0 == selected }) {
            selected = isQuickAccess ? (ids.first { $0 == state.currentCopiedData?.id } ?? ids.first) : nil
        }
        if previous?.scope != snapshot.scope {
            if let scope = previous?.scope { saveHistoryOffset(in: scope) }
            historyRestoreScope = snapshot.scope
            let saved = position(in: snapshot.scope).wrappedValue
            historyScrollTarget = .offset(saved.scrollOffset ?? 0)
        } else if historyRestoreScope == nil, historyOffset > 1,
                  let anchor = historyScrollPosition.viewID(type: Int64.self) ?? previousIDs.first(where: visibleHistoryIDs.contains),
                  let oldIndex = previousIDs.firstIndex(of: anchor) {
            if let newIndex = ids.firstIndex(of: anchor) {
                if previousIDs.prefix(oldIndex) != ids.prefix(newIndex) {
                    historyScrollTarget = .item(anchor, historyGeometry.rows[anchor]?.alignment ?? .top)
                }
            } else if !ids.isEmpty {
                historyScrollTarget = .item(ids[min(oldIndex, ids.count - 1)], .top)
            }
        }
        withAnimation(animate ? WorkspaceLayout.historyMotion : nil) {
            displayedHistory = snapshot
        } completion: {
            guard historyRestoreScope == snapshot.scope else { return }
            // Wait for the new scroll extent before restoring a position from a larger category.
            Task { @MainActor in
                guard historyRestoreScope == snapshot.scope else { return }
                restoreHistoryScroll()
                historyRestoreScope = nil
            }
        }
    }

    private func saveHistoryOffset(in scope: ListScope) {
        guard scope.query.isEmpty || scope.query == query else { return }
        position(in: scope).wrappedValue.scrollOffset = historyOffset
    }

    private func restoreHistoryScroll() {
        guard let target = historyScrollTarget else { return }
        historyScrollTarget = nil
        withAnimation(nil) {
            switch target {
            case .item(let id, let alignment): historyScrollPosition.scrollTo(id: id, anchor: alignment)
            case .offset(let offset): historyScrollPosition.scrollTo(y: offset)
            }
        }
    }

    private var history: some View {
        let displayedScope = displayedHistory?.scope
        let displayedItems = displayedHistory?.items ?? []
        let isEmpty = displayedItems.isEmpty
        return ZStack {
            ScrollView {
                LazyVStack(spacing: isQuickAccess ? 4 : 10) {
                    ForEach(displayedItems, id: \.id) { item in
                        historyRow(item)
                            .transition(.opacity)
                            .onGeometryChange(for: RowGeometry.self) { proxy in
                                let space = NamedCoordinateSpace.scrollView(axis: .vertical)
                                return RowGeometry(
                                    frame: proxy.frame(in: space),
                                    viewportHeight: proxy.bounds(of: space)?.height ?? 0
                                )
                            } action: { geometry in
                                historyGeometry.rows[item.id] = geometry
                            }
                            .onDisappear { historyGeometry.rows[item.id] = nil }
                    }
                    if !isQuickAccess && displayedHistory?.hasMore == true {
                        Button("Load More", action: { onEvent(.loadMoreHistory) })
                            .padding(.vertical, 8)
                    }
                }
                .scrollTargetLayout()
                .padding(.horizontal, contentInset).padding(.top, 2).padding(.bottom, isQuickAccess ? 8 : WorkspaceLayout.inset)
            }
            .scrollPosition($historyScrollPosition, anchor: .top)
            .onScrollGeometryChange(for: CGFloat.self) { geometry in
                max(0, geometry.contentOffset.y + geometry.contentInsets.top)
            } action: { _, offset in
                historyOffset = offset
            }
            .onScrollTargetVisibilityChange(idType: Int64.self, threshold: 0.1) { ids in
                visibleHistoryIDs = ids
            }
            .allowsHitTesting(!isEmpty && historySnapshot != nil)
            .accessibilityHidden(isEmpty || historySnapshot == nil)
            .onChange(of: listPosition.wrappedValue.scrollAnchor) { _, anchor in
                if let anchor, listPosition.wrappedValue.scrollOffset == nil, displayedHistory?.scope == listScope {
                    historyScrollPosition.scrollTo(id: anchor, anchor: .top)
                }
            }
            .onChange(of: displayedHistory) { _, _ in
                if historyRestoreScope == nil { restoreHistoryScroll() }
            }
            if displayedHistory == nil {
                ProgressView(query.isEmpty ? "Loading clipboard history" : "Searching clipboard history")
                    .transition(.opacity)
            } else if isEmpty {
                let isSearching = displayedScope?.query.isEmpty == false
                NativeEmptyState(isSearching ? "No results" : "Clipboard history is empty",
                    icon: isSearching ? .search : .copy,
                    message: isSearching ? "Try a different search or category." : "Copy text, images or files to get started.")
                    .transition(.opacity)
            }
        }
    }

    @ViewBuilder
    private func historyRow(_ item: CopiedDataStable) -> some View {
        let showDetails: (() -> Void)? = onShowDetails.map { show in
            {
                selected = item.id
                listFocused = true
                show()
            }
        }
        let row = ClipboardRow(
            item: item, compact: isQuickAccess, selected: selected == item.id,
            focused: selected == item.id && (listFocused || (isQuickAccess && searching) || workspaceSearchFocused),
            onCopy: { copy(item, pasteAfterCopy: false) },
            onOpen: showDetails
        ) {
            itemActions(item)
        }
        .id(item.id)
        .contentShape(Rectangle())
        .contextMenu {
            if !isQuickAccess { Button("Copy") { copy(item) } }
            itemActions(item)
        }
        .draggable(String(item.id))
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(selected == item.id ? [.isSelected] : [])
        .accessibilityAction(named: Text(paste == nil ? "Copy" : "Paste")) { copy(item) }

        if let showDetails {
            row.accessibilityAction(.default, showDetails)
                .accessibilityHint("Shows the clipboard item details")
        } else {
            row.gesture(TapGesture(count: 2).exclusively(before: TapGesture()).onEnded { gesture in
                selected = item.id
                switch gesture {
                case .first: copy(item)
                case .second: copy(item, pasteAfterCopy: false)
                }
            })
        }
    }

    private func navigateHistory(_ direction: Int) -> KeyPress.Result {
        guard listFocused, !items.isEmpty else { return .ignored }
        moveSelection(direction)
        return .handled
    }

    private func activateSelectedItem() -> KeyPress.Result {
        guard let item = selectedItem ?? items.first else { return .ignored }
        selected = item.id
        if let onShowDetails { onShowDetails() } else { copy(item) }
        return .handled
    }

    private func moveSelection(_ direction: Int) {
        listPosition.wrappedValue.moveSelection(direction, among: items.map(\.id))
    }

    @ViewBuilder private func itemActions(_ item: CopiedDataStable) -> some View {
        if let onShowDetails {
            Button("Show Details") { selected = item.id; onShowDetails() }
        } else {
            Button(paste == nil ? "Copy" : "Paste") { copy(item) }
            Button("Preview…") { selected = item.id; previewing = true }
        }
        Button("Pin") { onEvent(.setPinned(item.id, true)) }
        Button("Unpin") { onEvent(.setPinned(item.id, false)) }
        if item is CopiedDataStable.FormattedText {
            Button(paste == nil ? "Copy Without Formatting" : "Paste Without Formatting") { copyPlainText(item) }
        }
        if let url = linkURL(item) {
            Button("Open Link") { NSWorkspace.shared.open(url) }
        }
        moveMenu(item)
        if let onSendPrivately, item is CopiedDataStable.Text || item is CopiedDataStable.FormattedText {
            Menu("Send Privately") {
                ForEach(privateSendDevices, id: \.id) { device in
                    Button(device.name) { onSendPrivately(item, device) }
                }
            }
            .disabled(privateSendDevices.isEmpty)
        }
        Divider()
        Button("Delete", role: .destructive) { onEvent(.delete(item.id)) }
    }

    @ViewBuilder private var preview: some View {
        if let item = selectedItem {
            ClipboardItemInspector(item: item) {
                Menu {
                    moveMenu(item)
                    Button("Delete", role: .destructive) { onEvent(.delete(item.id)) }
                } label: { WorkspaceIconLabel(icon: .more, label: "Item actions") }
                .menuStyle(.button)
                .menuIndicator(.hidden)
                .workspaceGlassButton()
                .help("Item actions")
                .accessibilityLabel("Item actions")
                copyButton
            }
        } else {
            ContentUnavailableView("Select an item", systemImage: "doc.text.magnifyingglass",
                description: Text("Preview its content, then copy it when you need it."))
        }
    }

    private var copyButton: some View {
        Button { if let selectedItem { copy(selectedItem) } } label: {
            Label { Text(paste == nil ? "Copy" : "Paste") } icon: { ReiconGlyph() }
                .workspaceActionLabel()
        }
        .workspaceGlassButton(prominent: true)
        .disabled(selectedItem == nil)
        .help("\(paste == nil ? "Copy" : "Paste") selected item (Return)")
    }

    private func moveMenu(_ item: CopiedDataStable) -> some View {
        Menu("Move to Category") {
            ForEach(state.categories, id: \.id) { category in
                Button(category.name) { onEvent(.move(item.id, category.id)) }
            }
        }.disabled(state.categories.isEmpty)
    }

    private func copyPlainText(_ item: CopiedDataStable) {
        let board = NSPasteboard.general
        board.clearContents()
        if board.setString(NativePresentation.shared.text(item: item), forType: .string) {
            copied = true
            if let paste { paste(String(board.changeCount)) }
            else { AccessibilityNotification.Announcement("Copied without formatting").post() }
        } else {
            copyError = "Unable to copy text"
        }
    }

    private func copy(_ item: CopiedDataStable, pasteAfterCopy: Bool = true) {
        onEvent(.copy(item.id, { error, revision in
            copyError = error
            copied = error == nil
            if error == nil {
                if let paste, pasteAfterCopy {
                    paste(revision)
                } else {
                    AccessibilityNotification.Announcement("Copied to clipboard").post()
                }
            }
        }))
    }
}

private struct ClipboardCategoryPicker: View {
    let categories: [CategoryStable]
    let selection: Int64
    let compact: Bool
    let onEvent: (ClipboardEvent) -> Void

    var body: some View {
        ScrollView(.horizontal) {
            SegmentedCategories(
                segments: [.init(id: -1, title: String(localized: "All"))]
                    + categories.map { .init(id: $0.id, title: $0.name) }
                    + [.init(id: -2, title: String(localized: "Uncategorized"))],
                selection: selection,
                compact: compact,
                onEvent: onEvent
            )
            .padding(.horizontal, 2)
            .padding(.top, 4)
            .padding(.bottom, 8)
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    private struct SegmentedCategories: NSViewRepresentable {
        let segments: [CategoryControl.Segment]
        let selection: Int64
        let compact: Bool
        let onEvent: (ClipboardEvent) -> Void

        func makeNSView(context: Context) -> CategoryControl {
            let control = CategoryControl()
            control.controlSize = compact ? .regular : .large
            control.segmentDistribution = .fit
            control.trackingMode = .selectOne
            #if compiler(>=6.4)
            if #available(macOS 27, *) { control.role = .valueSelection }
            #endif
            control.setAccessibilityLabel(String(localized: "Clipboard category"))
            control.target = control
            control.action = #selector(CategoryControl.selectionChanged)
            control.registerForDraggedTypes([.string])
            return control
        }

        func updateNSView(_ control: CategoryControl, context: Context) {
            control.onEvent = onEvent
            control.updateSegments(segments)
            if control.selectedSegment < 0 || control.tag(forSegment: control.selectedSegment) != Int(selection) {
                control.selectSegment(withTag: Int(selection))
                control.revealSelection()
            }
        }

        func sizeThatFits(_ proposal: ProposedViewSize, nsView: CategoryControl, context: Context) -> CGSize? {
            nsView.intrinsicContentSize
        }
    }

    private final class CategoryControl: NSSegmentedControl {
        struct Segment: Equatable {
            let id: Int64
            let title: String
        }

        private var segments: [Segment] = []
        var onEvent: ((ClipboardEvent) -> Void)?

        func updateSegments(_ segments: [Segment]) {
            guard self.segments != segments else { return }
            self.segments = segments
            segmentCount = segments.count
            for (index, segment) in segments.enumerated() {
                setLabel(segment.title, forSegment: index)
                setTag(Int(segment.id), forSegment: index)
            }
            invalidateIntrinsicContentSize()
        }

        @objc func selectionChanged() {
            guard segments.indices.contains(selectedSegment) else { return }
            revealSelection()
            onEvent?(.selectCategory(segments[selectedSegment].id))
        }

        func revealSelection() {
            guard let window, let children = cell?.accessibilityChildren(),
                  children.indices.contains(selectedSegment),
                  let segment = children[selectedSegment] as? NSAccessibilityElement
            else { return }
            let frame = window.convertFromScreen(segment.accessibilityFrame())
            scrollToVisible(convert(frame, from: nil))
        }

        override func draggingEntered(_ sender: any NSDraggingInfo) -> NSDragOperation {
            draggingUpdated(sender)
        }

        override func draggingUpdated(_ sender: any NSDraggingInfo) -> NSDragOperation {
            dropCategory(from: sender) != nil && !droppedItemIDs(from: sender).isEmpty ? .move : []
        }

        override func performDragOperation(_ sender: any NSDraggingInfo) -> Bool {
            guard let category = dropCategory(from: sender) else { return false }
            let items = droppedItemIDs(from: sender)
            items.forEach { onEvent?(.move($0, category)) }
            return !items.isEmpty
        }

        private func droppedItemIDs(from sender: any NSDraggingInfo) -> [Int64] {
            let values = sender.draggingPasteboard.readObjects(forClasses: [NSString.self]) as? [String] ?? []
            return values.compactMap(Int64.init)
        }

        private func dropCategory(from sender: any NSDraggingInfo) -> Int64? {
            guard let window, let cell else { return nil }
            let point = window.convertPoint(toScreen: sender.draggingLocation)
            guard let segment = accessibilityHitTest(point) as? NSAccessibilityElement,
                  segment.accessibilityFrame().contains(point)
            else { return nil }
            let index = cell.accessibilityIndex(ofChild: segment)
            guard segments.indices.contains(index), segments[index].id >= 0 else { return nil }
            return segments[index].id
        }
    }
}

struct ClipboardRow<Actions: View>: View {
    let item: CopiedDataStable
    var compact = false
    var selected = false
    var focused = false
    let onCopy: () -> Void
    let onOpen: (() -> Void)?
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @ViewBuilder let actions: () -> Actions

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let onOpen {
                card.contentShape(Rectangle()).onTapGesture(perform: onOpen)
            } else {
                card
            }
            HStack(spacing: 6) {
                if let application = item.application {
                    ClipboardApplicationIcon(application: application, size: 14)
                    Text(application.name).lineLimit(1)
                } else if let id = item.applicationId, !id.isEmpty {
                    Text(id).lineLimit(1)
                }
                Spacer(minLength: 4)
                Text(clipboardKind(item))
                Text(clipboardDate(item))
                    .monospacedDigit()
                    .fixedSize()
                    .help(NativePresentation.shared.date(item: item))
                if !compact {
                    Button(action: onCopy) {
                        ReiconGlyph(size: 13)
                            .frame(width: 28, height: 23)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .help("Copy clipboard item")
                    .accessibilityLabel("Copy clipboard item")
                }
                Menu(content: actions) {
                    ReiconGlyph(.more, size: 12)
                        .frame(width: 28, height: 23)
                        .contentShape(Rectangle())
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help("Item actions")
                .accessibilityLabel("Item actions")
            }
            .font(.system(size: 10))
            .foregroundStyle(WorkspacePalette(scheme, contrast).secondary)
            .padding(.horizontal, 8)
        }
    }

    private var card: some View {
        NativeListRow(selected: selected, focused: focused, interactive: true) {
            content
                .padding(.horizontal, item is CopiedDataStable.Image ? 0 : compact ? 10 : 22)
                .padding(.vertical, item is CopiedDataStable.Image ? 0 : compact ? 6 : 10)
        }
    }

    @ViewBuilder private var content: some View {
        if let imageItem = item as? CopiedDataStable.Image {
            if let image = ClipboardPresentation.image(path: imageItem.imagePath) {
                imageThumbnail(image)
            } else {
                Label("Image unavailable", systemImage: "photo")
                    .foregroundStyle(.secondary)
                    .padding(12)
            }
        } else if let files = item as? CopiedDataStable.File {
            VStack(alignment: .leading, spacing: 4) {
                ForEach(Array(files.filePaths.prefix(compact ? 1 : 3).enumerated()), id: \.offset) { _, path in
                    Label(URL(fileURLWithPath: path).lastPathComponent, systemImage: "doc")
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .help(path)
                }
                if files.filePaths.count > (compact ? 1 : 3) {
                    Text("+\(files.filePaths.count - (compact ? 1 : 3)) files").foregroundStyle(.secondary)
                }
            }
            .font(.system(size: compact ? 12 : 14))
        } else {
            ClipboardText(item: item, preview: true, compact: compact)
                .lineLimit(compact ? 2 : 4)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private func imageThumbnail(_ image: NSImage) -> some View {
        let smallOrPortrait = image.size.width < 220 || image.size.width < image.size.height
        if smallOrPortrait || compact {
            let scale = min(1, 96 / image.size.width, (compact ? 54 : 86) / image.size.height)
            HStack(spacing: 10) {
                Image(nsImage: image)
                    .resizable()
                    .frame(width: image.size.width * scale, height: image.size.height * scale)
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                    .accessibilityLabel("Copied image")
                if let representation = image.representations.first {
                    Text("\(representation.pixelsWide) × \(representation.pixelsHigh) px")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(WorkspacePalette(scheme, contrast).secondary)
                }
            }
            .padding(10)
        } else {
            Image(nsImage: image)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: image.size.width, maxHeight: image.size.height)
                .frame(height: min(150, image.size.height))
                .frame(maxWidth: .infinity)
                .clipShape(RoundedRectangle(cornerRadius: WorkspaceLayout.radius))
                .accessibilityLabel("Copied image")
        }
    }
}

struct ClipboardItemInspector<Actions: View>: View {
    let item: CopiedDataStable
    @ViewBuilder let actions: () -> Actions
    @State private var actualSize = false
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    private var image: NSImage? {
        guard let item = item as? CopiedDataStable.Image else { return nil }
        return ClipboardPresentation.image(path: item.imagePath)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Label(clipboardKind(item), systemImage: clipboardSymbol(item))
                    .font(.title3.weight(.semibold))
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 4)
                actions()
            }
            HStack(spacing: 6) {
                ClipboardApplicationIcon(application: item.application)
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.application?.name ?? item.applicationId ?? "Clipboard")
                        .font(.subheadline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Text(NativePresentation.shared.date(item: item))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                Spacer(minLength: 2)
                if image != nil {
                    Toggle("Actual Size", isOn: $actualSize)
                        .toggleStyle(.button)
                        .controlSize(.small)
                        .help("Show the image at its original size")
                }
            }
            preview
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(WorkspacePalette(scheme, contrast).surface, in: RoundedRectangle(cornerRadius: WorkspaceLayout.radius))
                .clipShape(RoundedRectangle(cornerRadius: WorkspaceLayout.radius))
        }
        .padding(WorkspaceLayout.inset)
        .onChange(of: item.id) { _, _ in actualSize = false }
    }

    @ViewBuilder private var preview: some View {
        if let image {
            GeometryReader { geometry in
                let fit = min(1,
                    max(1, geometry.size.width - 32) / max(1, image.size.width),
                    max(1, geometry.size.height - 32) / max(1, image.size.height))
                if actualSize {
                    ScrollView([.horizontal, .vertical]) {
                        Image(nsImage: image)
                            .resizable()
                            .frame(width: image.size.width, height: image.size.height)
                            .accessibilityLabel("Copied image")
                            .padding(16)
                    }
                } else {
                    Image(nsImage: image)
                        .resizable()
                        .frame(width: image.size.width * fit, height: image.size.height * fit)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .accessibilityLabel("Copied image")
                }
            }
        } else if item is CopiedDataStable.Image {
            ContentUnavailableView("Image unavailable", systemImage: "photo")
        } else {
            ScrollView {
                ClipboardText(item: item)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(16)
            }
        }
    }
}

struct ClipboardText: View {
    let item: CopiedDataStable
    var preview = false
    var compact = false
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var rendered: (key: String, text: AttributedString)?
    private var contentKey: String {
        if let formatted = item as? CopiedDataStable.FormattedText {
            return "\(contrast == .increased):\(preview):\(formatted.mimeType):\(formatted.text)"
        }
        return "\(preview):\(NativePresentation.shared.text(item: item))"
    }
    var body: some View {
        let key = contentKey
        let text = rendered.flatMap { $0.key == key ? $0.text : nil }
        let url = linkURL(item)
        let display = text ?? AttributedString(NativePresentation.shared.text(item: item))
        Group {
            if let url, !preview {
                Link(url.absoluteString, destination: url)
                    .foregroundStyle(Color(nsColor: .linkColor))
                    .underline()
            } else {
                Text(item is CopiedDataStable.FormattedText ? display : AttributedString(NativePresentation.shared.text(item: item)))
                    .foregroundStyle(url == nil ? Color.primary : Color(nsColor: .linkColor))
                    .underline(url != nil)
            }
        }
            .font(.system(size: compact ? 12 : 14))
            .allowsHitTesting(!preview)
            .task(id: key) {
                guard item is CopiedDataStable.FormattedText else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                let result = ClipboardPresentation.text(item: item, preview: preview, increasedContrast: contrast == .increased,
                                                        previewSize: compact ? 12 : 14)
                guard !Task.isCancelled else { return }
                rendered = (key, result)
            }
    }
}

struct ClipboardApplicationIcon: View {
    let application: Application?
    var size: CGFloat = 14
    var body: some View {
        Group {
            if let image = ClipboardPresentation.applicationIcon(application) {
                Image(nsImage: image).resizable().scaledToFit()
            } else { Image(systemName: "app").foregroundStyle(.secondary) }
        }.frame(width: size, height: size).clipShape(RoundedRectangle(cornerRadius: 4)).accessibilityHidden(true)
    }
}

private func clipboardDate(_ item: CopiedDataStable) -> String {
    // The ViewModel already exposes the copy time in the system's local timezone.
    let local = item.date
    return String(format: "%02d.%02d · %02d:%02d", local.day, local.month.ordinal + 1, local.hour, local.minute)
}

private func clipboardSymbol(_ item: CopiedDataStable) -> String {
    switch NativePresentation.shared.kind(item: item) {
    case "image": "photo"
    case "files": "doc"
    case "html", "rtf": "textformat"
    default: "text.alignleft"
    }
}

private func clipboardKind(_ item: CopiedDataStable) -> String {
    if linkURL(item) != nil { return "Link" }
    return switch NativePresentation.shared.kind(item: item) {
    case "image": "Image"
    case "files": "Files"
    case "html", "rtf": "Formatted text"
    default: "Text"
    }
}


private func linkURL(_ item: CopiedDataStable) -> URL? {
    guard item is CopiedDataStable.Text || item is CopiedDataStable.FormattedText else { return nil }
    let text = NativePresentation.shared.text(item: item).trimmingCharacters(in: .whitespacesAndNewlines)
    guard text.rangeOfCharacter(from: .whitespacesAndNewlines) == nil,
          let url = URL(string: text), let scheme = url.scheme?.lowercased(),
          ["https", "http"].contains(scheme), url.host != nil else { return nil }
    return url
}
