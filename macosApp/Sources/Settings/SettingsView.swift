import SwiftUI
import CoreImage.CIFilterBuiltins
@preconcurrency import CrossSyncShared

struct SettingsView: View {
    let state: SettingState
    let onEvent: (SettingsEvent) -> Void
    var isCategorySynced: (Int64) -> Bool = { _ in true }
    let onOpenDevices: () -> Void
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var name = ""
    @State private var categorySyncChoices: [Int64: Bool] = [:]
    @State private var editedCategory: Int64?
    @State private var editingCategory = false
    @State private var choosingApplications = false
    @State private var notificationPackage = ""
    @State private var permissionMessage: String?
    @State private var notificationPermission = false
    @State private var deletedCategoryID: Int64?

    var body: some View {
        Form {
            general
            categories
            applications
            connections
            clipboard
            quickAccess
            notifications
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .frame(maxWidth: 720, maxHeight: .infinity, alignment: .topLeading)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .sheet(isPresented: $choosingApplications) {
            ExcludedApplicationsView(state: state, onEvent: onEvent, close: { choosingApplications = false })
                .frame(width: 520, height: 500)
        }
        .alert(editedCategory == nil ? "New Category" : "Rename Category", isPresented: $editingCategory) {
            TextField("Category name", text: $name)
            Button(editedCategory == nil ? "Add" : "Save", action: saveCategory)
                .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Cancel", role: .cancel) { }
        }
        .confirmationDialog("Delete category?", isPresented: Binding(get: { deletedCategoryID != nil }, set: { if !$0 { deletedCategoryID = nil } })) {
            Button("Delete Category", role: .destructive) {
                if let deletedCategoryID { onEvent(.deleteCategory(deletedCategoryID)) }
                deletedCategoryID = nil
            }
        }
        .alert("System Permissions", isPresented: Binding(get: { permissionMessage != nil }, set: { if !$0 { permissionMessage = nil } })) {
            Button("Open System Settings") {
                onEvent(.openPermissions(notificationPermission))
            }
            Button("OK", role: .cancel) { }
        } message: { Text(permissionMessage ?? "") }
    }

    private var general: some View {
        Section("General") {
            if let error = state.platformError {
                Label(error, systemImage: "exclamationmark.triangle").foregroundStyle(.red)
                Button("Open Login Items") { onEvent(.openLoginItems) }
            }
            Toggle("Pause automatic synchronization", isOn: Binding(get: { state.automaticSyncPaused }, set: { onEvent(.syncPaused($0)) }))
            Toggle("Launch at login", isOn: Binding(get: { state.launchAtSystemStartup }, set: { onEvent(.autoStart($0)) }))
            VStack(alignment: .leading, spacing: 8) {
                Text("Appearance")
                    .font(.system(size: 14, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                HStack(spacing: 6) {
                    appearanceButton("System", value: "SYSTEM")
                    appearanceButton("Light", value: "LIGHT")
                    appearanceButton("Dark", value: "DARK")
                }
            }
            .padding(.vertical, 4)
        }
    }

    private func appearanceButton(_ title: LocalizedStringKey, value: String) -> some View {
        let selected = state.themeMode.name == value
        let palette = WorkspacePalette(scheme, contrast)
        let shape = RoundedRectangle(cornerRadius: WorkspaceLayout.radius)
        return Button {
            onEvent(.theme(value))
        } label: {
            Text(title)
                .font(.system(size: 13, weight: .semibold))
                .frame(maxWidth: .infinity, minHeight: 34)
                .background(selected ? palette.control : .clear, in: shape)
                .overlay {
                    shape.strokeBorder(selected ? palette.text : palette.rule).allowsHitTesting(false)
                }
                .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
        .animation(reduceMotion ? nil : WorkspaceLayout.motion, value: selected)
    }

    private var clipboard: some View {
        Section("Clipboard") {
            Toggle("Synchronize clipboard images", isOn: Binding(get: { state.clipboardImagesEnabled }, set: { onEvent(.clipboardImages($0)) }))
            Picker("Keep clipboard history", selection: Binding(get: { Int(state.clipboardAutoClearTimeoutDays) }, set: { onEvent(.retention(Int32($0))) })) {
                ForEach([1, 3, 7, 15, 30], id: \.self) { Text("\($0) days").tag($0) }
            }
        }
    }

    @ViewBuilder private var notifications: some View {
        Section("Notifications") {
            Picker("Keep notification history", selection: Binding(get: { Int(state.notificationHistoryRetentionDays) }, set: { onEvent(.notificationRetention(Int32($0))) })) {
                ForEach([1, 3, 7, 15, 30], id: \.self) { Text("\($0) days").tag($0) }
            }
            Picker("Delivery", selection: Binding(get: { state.desktopNotificationDelivery.name }, set: { onEvent(.delivery($0)) })) {
                Text("Off").tag("OFF")
                Text("System").tag("SYSTEM")
                Text("CrossSync popup").tag("POPUP")
                Text("Both").tag("BOTH")
            }
        }
        Section("Application rules") {
            ForEach(state.notificationRules.keys.sorted(), id: \.self) { id in
                Picker(id, selection: Binding(
                    get: { state.notificationRules[id]?.name ?? "BANNER_AND_HISTORY" },
                    set: { onEvent(.notificationRule(id, $0)) }
                )) {
                    Text("Banner and history").tag("BANNER_AND_HISTORY")
                    Text("History only").tag("HISTORY_ONLY")
                    Text("Off").tag("OFF")
                }
            }
            TextField("Android application package", text: $notificationPackage)
            Button("Add application rule") {
                let id = notificationPackage.trimmingCharacters(in: .whitespacesAndNewlines)
                if !id.isEmpty { onEvent(.notificationRule(id, "HISTORY_ONLY")); notificationPackage = "" }
            }.disabled(notificationPackage.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        Section("System notifications") {
            Button("Enable system notifications") {
                onEvent(.requestNotifications { notificationPermission = true; permissionMessage = $0 })
            }
            Text("Allow notifications in macOS System Settings to receive system banners.")
                .foregroundStyle(.secondary)
        }
    }

    private var quickAccess: some View {
        Section("Quick Access") {
            HStack(spacing: 12) {
                Image(systemName: "keyboard").font(.title).foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 4) {
                    Text("Open Quick Access").font(.headline)
                    Text("Find an item and press Return to paste.").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Text("⌘ ⇧ V").font(.title3.monospaced()).padding(10)
                    .background(.quaternary, in: RoundedRectangle(cornerRadius: 8))
            }.padding(.vertical, 8)
            Picker("History size", selection: Binding(get: { Int(state.quickAccessHistorySize) }, set: { onEvent(.quickSize(Int32($0))) })) {
                ForEach([10, 20, 50, 100, 200], id: \.self) { Text("\($0) items").tag($0) }
            }
            Button("Enable automatic paste") {
                notificationPermission = false
                onEvent(.enablePaste)
                permissionMessage = "Allow CrossSync in Privacy & Security → Accessibility to paste into the previous application."
            }
        }
    }

    private var categories: some View {
        Section {
            if state.categories.isEmpty {
                Text("No categories yet. Add one to organize your clipboard history.").foregroundStyle(.secondary)
            }
            ForEach(state.categories, id: \.id) { category in
                VStack(alignment: .leading) {
                    HStack {
                        Text(category.name)
                        Spacer()
                        Button("Rename") { editedCategory = category.id; name = category.name; editingCategory = true }
                        Button(role: .destructive) { deletedCategoryID = category.id } label: { ReiconGlyph(.trash) }
                            .help("Delete category").accessibilityLabel("Delete category \(category.name)")
                    }
                    Toggle("Synchronize with Android", isOn: Binding(
                        get: { categorySyncChoices[category.id] ?? isCategorySynced(category.id) },
                        set: {
                            categorySyncChoices[category.id] = $0
                            onEvent(.categorySync(category.id, $0))
                        }
                    ))
                    .accessibilityLabel("Synchronize \(category.name) with Android")
                }
            }
            Button { editedCategory = nil; name = ""; editingCategory = true } label: {
                Label { Text("Add Category") } icon: { ReiconGlyph(.add) }
            }
        } header: { Text("Categories") } footer: {
            Text("Move items to a category from clipboard history using drag and drop or the context menu.")
        }
    }

    private var applications: some View {
        Section {
            LabeledContent("Excluded applications", value: "\(state.excludedApplicationIds.count)")
            Button("Choose Applications…") { choosingApplications = true }
        } header: { Text("Excluded Applications") } footer: {
            Text("Content copied from excluded applications is not saved to clipboard history.")
        }
    }

    private var connections: some View {
        Section("Connections") {
            Button(action: onOpenDevices) {
                HStack(spacing: 10) {
                    ReiconGlyph(.mobile, size: 20)
                    Text("Devices")
                    Spacer()
                    Text(state.devices.isEmpty ? "No devices paired" : "\(state.devices.count) paired")
                        .foregroundStyle(.secondary)
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    private func saveCategory() {
        let value = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        if let id = editedCategory { onEvent(.renameCategory(id, value)) } else { onEvent(.addCategory(value)) }
        name = ""; editedCategory = nil
    }
}

struct DevicesPage: View {
    let state: SettingState
    let connectedDeviceIDs: Set<String>
    let onEvent: (SettingsEvent) -> Void
    let onOpenScreen: (String) -> Void
    let onPair: () -> Void
    @State private var unpairedDevice: DeviceData?

    var body: some View {
        Group {
            if state.devices.isEmpty {
                NativeEmptyState("Pair your Android device", icon: .mobile,
                    message: "Connect both devices to the same network and scan the pairing code in CrossSync on Android."
                ) {
                    pairButton
                }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 8) {
                        ForEach(state.devices, id: \.id) { device in
                            deviceRow(device)
                        }
                    }
                    .padding(.horizontal, WorkspaceLayout.inset)
                    .padding(.bottom, WorkspaceLayout.inset)
                }
            }
        }
        .confirmationDialog("Unpair device?", isPresented: Binding(
            get: { unpairedDevice != nil }, set: { if !$0 { unpairedDevice = nil } }
        )) {
            Button("Unpair", role: .destructive) {
                if let unpairedDevice { onEvent(.unpair(unpairedDevice.id)) }
                unpairedDevice = nil
            }
        } message: {
            Text("Pair the device again to resume synchronization.")
        }
    }

    private func deviceRow(_ device: DeviceData) -> some View {
        let connected = connectedDeviceIDs.contains(device.id)
        return NativeListRow {
            HStack(spacing: 10) {
                ReiconGlyph(.mobile, size: 24)
                VStack(alignment: .leading, spacing: 4) {
                    Text(device.name).font(.system(size: 14, weight: .semibold)).lineLimit(1).help(device.name)
                    HStack(spacing: 5) {
                        Circle()
                            .fill(connected ? Color.green : Color.secondary)
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                        Text(connected ? "Connected" : "Offline")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 4)
                Button { onOpenScreen(device.id) } label: {
                    Text("View Screen").workspaceActionLabel(compact: true)
                }
                .workspaceGlassButton(compact: true)
                .disabled(!connected)
                .accessibilityLabel("View \(device.name) screen")
                Button {
                    FileTransferService.shared.preferredDeviceID = device.id
                    NotificationCenter.default.post(name: .openFileTransfer, object: nil)
                } label: {
                    Text("Send Files").workspaceActionLabel(compact: true)
                }
                .workspaceGlassButton(compact: true)
                .disabled(!connected)
                .accessibilityLabel("Send files to \(device.name)")
                Menu {
                    Button("Unpair", role: .destructive) { unpairedDevice = device }
                } label: {
                    WorkspaceIconLabel(icon: .more, label: "Device actions", compact: true)
                }
                .menuStyle(.button)
                .menuIndicator(.hidden)
                .workspaceGlassButton(compact: true)
                .fixedSize()
                .accessibilityLabel("Actions for \(device.name)")
                .help("Device actions")
            }
            .padding(12)
        }
    }

    private var pairButton: some View {
        Button(action: onPair) {
            Label { Text("Pair Android Device") } icon: { ReiconGlyph(.add) }
                .workspaceActionLabel()
        }
        .workspaceGlassButton(prominent: true)
    }

}

private struct ExcludedApplicationsView: View {
    let state: SettingState
    let onEvent: (SettingsEvent) -> Void
    let close: () -> Void
    @State private var search = ""
    private var applications: [Application] {
        state.applications.filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 12) {
                Text("Excluded Applications").font(.title2.weight(.semibold))
                Text("Turn on an application to exclude its copied content from history.")
                    .font(.callout).foregroundStyle(.secondary)
                TextField("Search applications", text: $search).textFieldStyle(.roundedBorder)
            }.padding(20)
            Divider()
            if applications.isEmpty {
                ContentUnavailableView("No applications found", systemImage: "app.dashed", description: Text("Try another application name."))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List(applications, id: \.id) { app in
                    Toggle(app.name, isOn: Binding(get: { state.excludedApplicationIds.contains(app.id) }, set: { excluded in
                        if excluded { onEvent(.exclude(app.id)) } else { onEvent(.include(app.id)) }
                    }))
                }
            }
            Divider()
            HStack {
                Text("\(state.excludedApplicationIds.count) excluded").font(.caption).foregroundStyle(.secondary)
                Spacer()
                Button("Done", action: close).keyboardShortcut(.defaultAction)
            }.padding()
        }
    }
}

struct PairingView: View {
    let state: SettingState
    let retry: () -> Void
    let close: () -> Void
    var body: some View {
        VStack(spacing: 20) {
            Text("Pair Android Device").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
            if let error = (state.pairingState as? PairingStateError)?.message {
                ContentUnavailableView("Unable to pair", systemImage: "exclamationmark.triangle", description: Text(error))
                Text("Connect both devices to the same Wi-Fi network. If macOS blocked discovery, allow CrossSync in System Settings → Privacy & Security → Local Network.")
                    .font(.callout).foregroundStyle(.secondary)
                Button("Try Again", action: retry)
            } else if (state.pairingState is PairingStateConnected) {
                ContentUnavailableView(
                    "Device connected",
                    systemImage: "checkmark.circle",
                    description: Text("Copy a short message on Android, then open Clipboard on this Mac to see it arrive."),
                )
            } else if let code = (state.pairingState as? PairingStateQrCodeGenerated)?.qrCode, let image = qrImage(code) {
                // QR codes must retain a white quiet zone in both system appearances.
                Image(nsImage: image).interpolation(.none).resizable().scaledToFit()
                    .frame(width: 220, height: 220).padding(12).background(.white)
                    .accessibilityLabel("Pairing QR code")
                    .accessibilityHint("Scan this code in CrossSync on Android")
                VStack(alignment: .leading, spacing: 8) {
                    Label("Connect both devices to the same network.", systemImage: "wifi")
                    Label("Open CrossSync on Android and scan this code.", systemImage: "qrcode.viewfinder")
                    Text("If scanning is blocked, allow Camera for CrossSync in Android settings. Allow local network access if Android asks for it.")
                }.font(.callout).foregroundStyle(.secondary)
            } else {
                ProgressView("Preparing pairing…").frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            Spacer(minLength: 0)
            HStack {
                Spacer()
                if state.pairingState is PairingStateConnected {
                    Button("Done", action: close).keyboardShortcut(.defaultAction)
                } else {
                    Button("Cancel", role: .cancel, action: close).keyboardShortcut(.cancelAction)
                }
            }
        }
        .padding(24)
        .onExitCommand(perform: close)
    }
    private func qrImage(_ string: String) -> NSImage? {
        let filter = CIFilter.qrCodeGenerator(); filter.message = Data(string.utf8)
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return NSImage(cgImage: image, size: NSSize(width: output.extent.width, height: output.extent.height))
    }
}
