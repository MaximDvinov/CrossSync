import AppKit
import SwiftUI

struct FileTransferWindow: View {
    @ObservedObject private var transfers = FileTransferService.shared
    @State private var settings: SettingsStore?
    @State private var deviceID = ""
    @State private var showingHistory = false

    private var connectedDeviceIDs: Set<String> { AppEnvironment.shared.state.connectedDeviceIds }

    @State private var dropTargeted = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    deviceSelector
                    outgoingFiles
                    receivedFiles
                }
                .padding(.horizontal, WorkspaceLayout.inset)
                .padding(.bottom, WorkspaceLayout.inset)
            }
            .modifier(WorkspaceScrollHeader { header })
            footer
        }
        .modifier(WorkspacePage())
        .toolbarBackgroundVisibility(.hidden, for: .windowToolbar)
        .toolbar(removing: .title)
        .frame(minWidth: 450, minHeight: 360)
        .animation(reduceMotion ? nil : .smooth(duration: 0.25), value: transfers.selectedFiles)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: transfers.incoming.count)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: transfers.receivedFiles)
        .preferredColorScheme(AppEnvironment.shared.appearance)
        .sheet(isPresented: $showingHistory) {
            FileHistorySheet(transfers: transfers)
        }
        .onChange(of: transfers.preferredDeviceID, initial: true) { _, preferred in
            guard let preferred, !transfers.sending else { return }
            deviceID = preferred
            transfers.preferredDeviceID = nil
        }
        .onChange(of: connectedDeviceIDs, initial: true) { _, connected in
            if deviceID.isEmpty, connected.count == 1 { deviceID = connected.first ?? "" }
        }
        .onAppear {
            if settings == nil { settings = SettingsStore(runtime: AppEnvironment.shared.runtime) }
            transfers.refreshReceivedFiles()
        }
        .onDisappear {
            settings?.close()
            settings = nil
        }
    }

    private var header: some View {
        WorkspaceHeader {
            ReiconGlyph(AppEnvironment.shared.state.connected ? .brand : .brandOffline, size: WorkspaceLayout.control)
                .frame(width: WorkspaceLayout.control, height: WorkspaceLayout.control)
            Text("File Transfer")
                .font(.system(size: 20, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            Spacer()
            Button("History") { showingHistory = true }
                .workspaceGlassButton(compact: true)
        }
    }

    private var deviceSelector: some View {
        NativeListRow {
            HStack(spacing: 10) {
                ReiconGlyph(.mobile, size: 22)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Send to").font(.caption).foregroundStyle(.secondary)
                    Picker("Send to", selection: $deviceID) {
                        Text("Choose a device").tag("")
                        if let settings {
                            ForEach(settings.state.devices, id: \.id) { device in
                                Text(connectedDeviceIDs.contains(device.id) ? device.name : "\(device.name) (Offline)")
                                    .tag(device.id)
                            }
                        }
                    }
                    .labelsHidden()
                    .pickerStyle(.menu)
                    .disabled(transfers.sending)
                }
                Spacer(minLength: 4)
                if settings?.state.devices.isEmpty == true {
                    OpenDevicesButton()
                } else if !deviceID.isEmpty {
                    HStack(spacing: 5) {
                        Circle()
                            .fill(connectedDeviceIDs.contains(deviceID) ? Color.green : Color.secondary)
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                        Text(connectedDeviceIDs.contains(deviceID) ? "Connected" : "Offline")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding(12)
        }
    }

    private var outgoingFiles: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Send").font(.headline)
                Spacer()
                if !transfers.selectedFiles.isEmpty {
                    Button("Add Files…") { transfers.chooseFiles() }
                        .workspaceGlassButton(compact: true)
                        .disabled(transfers.sending)
                }
            }
            VStack(spacing: 8) {
                if transfers.selectedFiles.isEmpty {
                    Button { transfers.chooseFiles() } label: {
                        VStack(spacing: 8) {
                            ReiconGlyph(.add, size: 24)
                            Text("Choose files").font(.system(size: 14, weight: .semibold))
                            Text("or drop them here").font(.caption).foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity, minHeight: 118)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(transfers.sending)
                    .accessibilityHint("Choose files to send")
                } else {
                    ForEach(transfers.selectedFiles, id: \.self) { url in
                        NativeListRow {
                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 10) {
                                    ReiconGlyph(.copy, size: 20).foregroundStyle(.secondary)
                                    fileName(url.lastPathComponent)
                                    Spacer(minLength: 4)
                                    if transfers.sendingFile == url, transfers.progress == nil {
                                        ProgressView().controlSize(.small).accessibilityLabel("Preparing file")
                                    } else if !transfers.sending {
                                        WorkspaceIconButton(.xmark, "Remove \(url.lastPathComponent)", compact: true) {
                                            transfers.selectedFiles.removeAll { $0 == url }
                                        }
                                    }
                                }
                                if transfers.sendingFile == url, let progress = transfers.progress {
                                    transferProgress("Sending", progress)
                                }
                            }
                            .padding(12)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity)
            .background {
                if transfers.selectedFiles.isEmpty || dropTargeted {
                    RoundedRectangle(cornerRadius: WorkspaceLayout.radius)
                        .fill(Color.accentColor.opacity(dropTargeted && !transfers.sending ? 0.10 : 0.035))
                }
            }
            .overlay {
                if transfers.selectedFiles.isEmpty || dropTargeted {
                    RoundedRectangle(cornerRadius: WorkspaceLayout.radius)
                        .strokeBorder(dropTargeted ? Color.accentColor : Color(nsColor: .separatorColor),
                                      style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
                        .allowsHitTesting(false)
                }
            }
            .dropDestination(for: URL.self) { urls, _ in transfers.addFiles(urls) }
                isTargeted: { dropTargeted = $0 }
        }
    }

    @ViewBuilder private var receivedFiles: some View {
        if !transfers.incoming.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("Received").font(.headline)
                ForEach(transfers.incoming) { file in
                    NativeListRow {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack(spacing: 10) {
                                ReiconGlyph(.copy, size: 20).foregroundStyle(.secondary)
                                fileName(file.name)
                                Spacer(minLength: 4)
                                Button("Cancel", role: .cancel) { transfers.cancelIncoming(file.id) }
                                    .workspaceGlassButton(compact: true)
                            }
                            transferProgress("Receiving", file.progress)
                        }
                        .padding(12)
                    }
                }
            }
        }
    }

    private var footer: some View {
        HStack(spacing: 12) {
            if !transfers.message.isEmpty {
                Text(transfers.message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
            Spacer(minLength: 4)
            if transfers.sending {
                Button("Cancel", role: .cancel) { transfers.cancel() }
                    .workspaceGlassButton()
            } else {
                Button("Send") { transfers.send(to: deviceID) }
                    .workspaceGlassButton(prominent: true)
                    .disabled(!connectedDeviceIDs.contains(deviceID) || transfers.selectedFiles.isEmpty)
            }
        }
        .padding(.horizontal, WorkspaceLayout.inset)
        .padding(.vertical, 12)
    }

    private func fileName(_ name: String) -> some View {
        Text(name).font(.system(size: 14, weight: .medium))
            .lineLimit(1).truncationMode(.middle).help(name)
    }

    private func transferProgress(_ label: String, _ progress: Double) -> some View {
        VStack(spacing: 4) {
            HStack {
                Text(label)
                Spacer()
                Text(progress, format: .percent.precision(.fractionLength(0)))
                    .monospacedDigit()
            }
            .font(.caption)
            .foregroundStyle(.secondary)
            ProgressView(value: progress)
                .accessibilityLabel(label)
                .animation(reduceMotion ? nil : .linear(duration: 0.16), value: progress)
        }
    }
}

private struct FileHistorySheet: View {
    @ObservedObject var transfers: FileTransferService
    @Environment(\.dismiss) private var dismiss
    @State private var showSent = true

    var body: some View {
        VStack(spacing: 16) {
            HStack {
                Text("File History").font(.title2.weight(.semibold))
                Spacer()
                Button("Done") { dismiss() }.workspaceGlassButton(compact: true)
            }
            Picker("History", selection: $showSent) {
                Text("Sent").tag(true)
                Text("Received").tag(false)
            }
            .pickerStyle(.segmented)
            ScrollView {
                LazyVStack(spacing: 8) {
                    if showSent {
                        if transfers.sentFiles.isEmpty { emptyHistory }
                        ForEach(transfers.sentFiles) { file in
                            NativeListRow {
                                HStack {
                                    ReiconGlyph(.copy, size: 20)
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(file.name).lineLimit(1).truncationMode(.middle)
                                        Text("\(ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file)) · \(file.date.formatted(date: .abbreviated, time: .shortened))")
                                            .font(.caption).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                }.padding(12)
                            }
                        }
                    } else {
                        if transfers.receivedFiles.isEmpty { emptyHistory }
                        ForEach(transfers.receivedFiles, id: \.self) { url in
                            NativeListRow {
                                HStack {
                                    ReiconGlyph(.copy, size: 20)
                                    Text(url.lastPathComponent).lineLimit(1).truncationMode(.middle)
                                    Spacer()
                                    Button("Show in Finder") { NSWorkspace.shared.activateFileViewerSelecting([url]) }
                                        .workspaceGlassButton(compact: true)
                                }.padding(12)
                            }
                        }
                    }
                }
            }
        }
        .padding(WorkspaceLayout.inset)
        .modifier(WorkspacePage())
        .frame(minWidth: 450, minHeight: 350)
    }

    private var emptyHistory: some View {
        Text(showSent ? "No files sent yet." : "No files received yet.")
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, minHeight: 100)
    }
}

struct OpenDevicesButton: View {
    var body: some View {
        Button("Open Devices") {
            AppEnvironment.shared.show(.devices)
            NotificationCenter.default.post(name: .openCrossSync, object: nil)
        }
    }
}

@MainActor
final class FinderFileService: NSObject {
    @objc func sendFiles(_ pasteboard: NSPasteboard, userData: String?, error: AutoreleasingUnsafeMutablePointer<NSString?>) {
        guard let urls = pasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
              !urls.isEmpty else {
            error.pointee = "No files selected." as NSString
            return
        }
        guard !FileTransferService.shared.sending else {
            error.pointee = "A transfer is already in progress." as NSString
            return
        }
        guard FileTransferService.shared.addFiles(urls) else {
            error.pointee = "Select regular files to send." as NSString
            return
        }
        NotificationCenter.default.post(name: .openFileTransfer, object: nil)
    }
}
