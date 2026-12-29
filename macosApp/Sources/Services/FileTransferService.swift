import AppKit
import SwiftUI
import CryptoKit

struct NativeFileFrame: Codable {
    var kind: String
    var id: UUID
    var name: String?
    var size: Int64?
    var sha256: String?
    var offset: Int64?
    var chunk: String?
    var error: String?

    init(_ kind: String, id: UUID, name: String? = nil, size: Int64? = nil,
         sha256: String? = nil, offset: Int64? = nil, chunk: String? = nil, error: String? = nil) {
        self.kind = kind
        self.id = id
        self.name = name
        self.size = size
        self.sha256 = sha256
        self.offset = offset
        self.chunk = chunk
        self.error = error
    }

    func json() throws -> String {
        String(decoding: try JSONEncoder().encode(self), as: UTF8.self)
    }
}

@MainActor
final class FileTransferService: ObservableObject {
    struct SentFile: Codable, Identifiable {
        let id: UUID
        let name: String
        let size: Int64
        let date: Date
    }

    struct Incoming: Identifiable {
        let id: UUID
        let name: String
        let size: Int64
        var received: Int64

        var progress: Double { size == 0 ? 1 : Double(received) / Double(size) }
    }

    static let shared = FileTransferService()
    private static let receivedDirectory = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("CrossSync", isDirectory: true)
    private let store = IncomingFileStore(
        destination: receivedDirectory,
        staging: MacDesktopServices.dataDirectory.appendingPathComponent("Incoming", isDirectory: true)
    )
    @Published var preferredDeviceID: String?
    @Published var selectedFiles: [URL] = []
    @Published var message = ""
    @Published var progress: Double?
    @Published private(set) var sendingFile: URL?
    @Published private(set) var receivedFiles: [URL] = []
    @Published private(set) var sentFiles: [SentFile] = {
        guard let data = UserDefaults.standard.data(forKey: "fileTransfer.sentFiles"),
              let files = try? JSONDecoder().decode([SentFile].self, from: data) else { return [] }
        return files
    }()
    @Published var sending = false
    @Published private(set) var incoming: [Incoming] = []
    private var incomingOwners: [UUID: String] = [:]
    private var sendTask: Task<Void, Never>?
    private var transferIDs: [URL: UUID] = [:]
    private var transferDeviceID: String?
    private var currentID: UUID?

    func send(to deviceID: String) {
        guard !sending, !selectedFiles.isEmpty else { return }
        let urls = selectedFiles
        if transferDeviceID != deviceID { transferIDs.removeAll() }
        transferDeviceID = deviceID
        sending = true
        message = ""
        sendTask = Task {
            defer {
                sending = false
                progress = nil
                sendingFile = nil
                currentID = nil
                sendTask = nil
            }
            do {
                for url in urls {
                    try Task.checkCancellation()
                    sendingFile = url
                    progress = nil
                    let id = transferIDs[url] ?? UUID()
                    transferIDs[url] = id
                    currentID = id
                    let info = try await Self.fileInfo(url)
                    let offer = NativeFileFrame("offer", id: id, name: url.lastPathComponent,
                                                size: info.size, sha256: info.digest)
                    let reply = try await exchange(offer, deviceID: deviceID)
                    guard var offset = reply.offset, offset >= 0, offset <= info.size else {
                        throw CocoaError(.fileReadCorruptFile)
                    }
                    progress = info.size == 0 ? 1 : Double(offset) / Double(info.size)
                    let handle = try FileHandle(forReadingFrom: url)
                    defer { try? handle.close() }
                    try handle.seek(toOffset: UInt64(offset))
                    while offset < info.size {
                        try Task.checkCancellation()
                        guard let chunk = try handle.read(upToCount: IncomingFileStore.maxChunkSize), !chunk.isEmpty else {
                            throw CocoaError(.fileReadCorruptFile)
                        }
                        let response = try await exchange(NativeFileFrame("chunk", id: id, offset: offset,
                                                                          chunk: chunk.base64EncodedString()), deviceID: deviceID)
                        guard response.offset == offset + Int64(chunk.count) else { throw CocoaError(.fileReadCorruptFile) }
                        offset += Int64(chunk.count)
                        progress = Double(offset) / Double(info.size)
                    }
                    _ = try await exchange(NativeFileFrame("finish", id: id), deviceID: deviceID)
                    sentFiles.insert(SentFile(id: id, name: url.lastPathComponent, size: info.size, date: Date()), at: 0)
                    if let data = try? JSONEncoder().encode(sentFiles) {
                        UserDefaults.standard.set(data, forKey: "fileTransfer.sentFiles")
                    }
                    transferIDs.removeValue(forKey: url)
                    selectedFiles.removeAll { $0 == url }
                }
                message = "Files sent"
            } catch {
                if Task.isCancelled {
                    if let id = currentID {
                        _ = try? await exchange(NativeFileFrame("cancel", id: id), deviceID: deviceID)
                    }
                    transferIDs.removeAll()
                    message = "Transfer cancelled"
                } else {
                    message = "Transfer interrupted. Reconnect and retry to resume. \(error.localizedDescription)"
                }
            }
        }
    }

    func cancel() { sendTask?.cancel() }

    private func exchange(_ frame: NativeFileFrame, deviceID: String) async throws -> NativeFileFrame {
        let json = try frame.json()
        let response: String = try await withCheckedThrowingContinuation { continuation in
            AppEnvironment.shared.runtime.sendFileFrame(deviceId: deviceID, frame: json) { response, error in
                if let response { continuation.resume(returning: response) }
                else { continuation.resume(throwing: NSError(domain: "CrossSync.FileTransfer", code: 1,
                    userInfo: [NSLocalizedDescriptionKey: error ?? "Device disconnected"])) }
            }
        }
        let reply = try JSONDecoder().decode(NativeFileFrame.self, from: Data(response.utf8))
        guard reply.id == frame.id, reply.kind == "ack" else {
            throw NSError(domain: "CrossSync.FileTransfer", code: 2,
                          userInfo: [NSLocalizedDescriptionKey: reply.error ?? "Invalid transfer response"])
        }
        return reply
    }

    private nonisolated static func fileInfo(_ url: URL) async throws -> (size: Int64, digest: String) {
        let worker = Task.detached {
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            var hash = SHA256()
            var size: Int64 = 0
            while let data = try handle.read(upToCount: IncomingFileStore.maxChunkSize), !data.isEmpty {
                try Task.checkCancellation()
                hash.update(data: data)
                size += Int64(data.count)
            }
            return (size, hash.finalize().map { String(format: "%02x", $0) }.joined())
        }
        return try await withTaskCancellationHandler {
            try await worker.value
        } onCancel: {
            worker.cancel()
        }
    }

    func receive(deviceID: String, frame: String) {
        Task {
            guard let request = try? JSONDecoder().decode(NativeFileFrame.self, from: Data(frame.utf8)) else { return }
            let response: NativeFileFrame
            do {
                switch request.kind {
                case "offer":
                    guard let name = request.name, let size = request.size, let digest = request.sha256 else {
                        throw IncomingFileStore.Failure.invalidOffer
                    }
                    let offset = try await store.begin(.init(id: request.id, name: name, size: size, sha256: digest))
                    incomingOwners[request.id] = deviceID
                    incoming.removeAll { $0.id == request.id }
                    incoming.append(Incoming(id: request.id, name: name, size: size, received: offset))
                    response = NativeFileFrame("ack", id: request.id, offset: offset)
                case "chunk":
                    guard incomingOwners[request.id] == deviceID else { throw IncomingFileStore.Failure.unknownTransfer }
                    guard let offset = request.offset, let encoded = request.chunk,
                          encoded.count <= 350_000, let chunk = Data(base64Encoded: encoded) else {
                        throw IncomingFileStore.Failure.invalidOffer
                    }
                    let next = try await store.append(id: request.id, offset: offset, chunk: chunk)
                    if let index = incoming.firstIndex(where: { $0.id == request.id }) {
                        incoming[index].received = next
                    }
                    response = NativeFileFrame("ack", id: request.id, offset: next)
                case "finish":
                    guard incomingOwners[request.id] == deviceID else { throw IncomingFileStore.Failure.unknownTransfer }
                    let url = try await store.finish(id: request.id)
                    clearIncoming(request.id)
                    if !receivedFiles.contains(url) { receivedFiles.insert(url, at: 0) }
                    NotificationCenter.default.post(name: .fileReceived, object: url, userInfo: ["id": request.id])
                    response = NativeFileFrame("ack", id: request.id)
                case "cancel":
                    guard incomingOwners[request.id] == deviceID else { throw IncomingFileStore.Failure.unknownTransfer }
                    try await store.cancel(id: request.id)
                    clearIncoming(request.id)
                    response = NativeFileFrame("ack", id: request.id)
                default:
                    throw IncomingFileStore.Failure.invalidOffer
                }
            } catch {
                if incomingOwners[request.id] == deviceID { clearIncoming(request.id) }
                response = NativeFileFrame("error", id: request.id, error: String(describing: error))
                message = "File transfer failed: \(error)"
            }
            if let json = try? response.json() {
                AppEnvironment.shared.runtime.replyFileFrame(deviceId: deviceID, frame: json)
            }
        }
    }

    private func clearIncoming(_ id: UUID) {
        incomingOwners.removeValue(forKey: id)
        incoming.removeAll { $0.id == id }
    }

    func clearDisconnectedTransfers(connectedDevices: Set<String>) {
        let disconnected = incomingOwners.filter { !connectedDevices.contains($0.value) }
        for id in disconnected.keys { clearIncoming(id) }
    }

    func cancelIncoming(_ id: UUID) {
        Task {
            do {
                try await store.cancel(id: id)
                clearIncoming(id)
                message = "Incoming transfer cancelled"
            } catch {
                message = "Could not cancel incoming transfer: \(error.localizedDescription)"
            }
        }
    }

    func refreshReceivedFiles() {
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .contentModificationDateKey]
        let files = (try? FileManager.default.contentsOfDirectory(
            at: Self.receivedDirectory, includingPropertiesForKeys: Array(keys), options: [.skipsHiddenFiles]
        )) ?? []
        receivedFiles = files.compactMap { url -> (URL, Date)? in
            guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true else { return nil }
            return (url, values.contentModificationDate ?? .distantPast)
        }.sorted { $0.1 > $1.1 }.map { $0.0 }
    }

    @discardableResult
    func addFiles(_ urls: [URL]) -> Bool {
        guard !sending else { return false }
        let files = urls.filter {
            $0.isFileURL && (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true
        }
        for file in files where !selectedFiles.contains(file) { selectedFiles.append(file) }
        return !files.isEmpty
    }

    func chooseFiles() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = true
        if panel.runModal() == .OK { addFiles(panel.urls) }
    }
}
