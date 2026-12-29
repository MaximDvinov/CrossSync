import Foundation
import CryptoKit

/// Receives bounded chunks into a private staging directory. A transfer is published
/// only after its declared size and SHA-256 digest have been verified.
actor IncomingFileStore {
    struct Offer: Codable, Sendable, Equatable {
        let id: UUID
        let name: String
        let size: Int64
        let sha256: String
    }

    enum Failure: Error, Equatable {
        case invalidOffer, conflictingOffer, invalidOffset, oversizedChunk
        case insufficientSpace, incomplete, integrityMismatch, unknownTransfer
    }

    static let maxChunkSize = 256 * 1024
    private let destination: URL
    private let staging: URL
    private let files: FileManager
    private var offers: [UUID: Offer] = [:]

    init(destination: URL, staging: URL, files: FileManager = .default) {
        self.destination = destination
        self.staging = staging
        self.files = files
    }

    func begin(_ offer: Offer) throws -> Int64 {
        guard offer.size >= 0, !offer.name.isEmpty, offer.name != ".", offer.name != "..",
              !offer.name.contains("/"), !offer.name.contains("\\"), !offer.name.contains("\0"),
              offer.sha256.count == 64, offer.sha256.allSatisfy({ $0.isHexDigit }) else {
            throw Failure.invalidOffer
        }
        try files.createDirectory(at: staging, withIntermediateDirectories: true,
                                  attributes: [.posixPermissions: 0o700])
        try files.createDirectory(at: destination, withIntermediateDirectories: true)
        pruneExpiredPartials()
        let metadata = metadataURL(offer.id)
        let partial = partialURL(offer.id)
        let isExisting = files.fileExists(atPath: metadata.path)
        if isExisting {
            let previous = try JSONDecoder().decode(Offer.self, from: Data(contentsOf: metadata))
            guard previous == offer else { throw Failure.conflictingOffer }
        } else {
            guard !files.fileExists(atPath: partial.path) else { throw Failure.conflictingOffer }
        }
        let offset = fileSize(partial)
        guard offset <= offer.size else { throw Failure.conflictingOffer }
        let attributes = try files.attributesOfFileSystem(forPath: staging.path)
        if let free = attributes[.systemFreeSize] as? NSNumber, free.int64Value < offer.size - offset {
            throw Failure.insufficientSpace
        }
        if !files.fileExists(atPath: partial.path) {
            guard files.createFile(atPath: partial.path, contents: nil, attributes: [.posixPermissions: 0o600]) else {
                throw CocoaError(.fileWriteUnknown)
            }
        }
        if !isExisting {
            do {
                try JSONEncoder().encode(offer).write(to: metadata, options: .atomic)
            } catch {
                try? files.removeItem(at: partial)
                throw error
            }
        }
        offers[offer.id] = offer
        return offset
    }

    func append(id: UUID, offset: Int64, chunk: Data) throws -> Int64 {
        guard let offer = offers[id] else { throw Failure.unknownTransfer }
        guard chunk.count <= Self.maxChunkSize else { throw Failure.oversizedChunk }
        let partial = partialURL(id)
        guard offset == fileSize(partial), offset <= offer.size,
              Int64(chunk.count) <= offer.size - offset else { throw Failure.invalidOffset }
        let handle = try FileHandle(forWritingTo: partial)
        defer { try? handle.close() }
        try handle.seekToEnd()
        try handle.write(contentsOf: chunk)
        return offset + Int64(chunk.count)
    }

    func finish(id: UUID) throws -> URL {
        guard let offer = offers[id] else { throw Failure.unknownTransfer }
        let partial = partialURL(id)
        guard fileSize(partial) == offer.size else { throw Failure.incomplete }
        let handle = try FileHandle(forReadingFrom: partial)
        defer { try? handle.close() }
        var hash = SHA256()
        while let chunk = try handle.read(upToCount: Self.maxChunkSize), !chunk.isEmpty {
            hash.update(data: chunk)
        }
        let digest = hash.finalize().map { String(format: "%02x", $0) }.joined()
        guard digest == offer.sha256.lowercased() else {
            try cancel(id: id)
            throw Failure.integrityMismatch
        }
        let original = URL(fileURLWithPath: offer.name)
        let ext = original.pathExtension
        let stem = ext.isEmpty ? offer.name : original.deletingPathExtension().lastPathComponent
        var target = destination.appendingPathComponent(offer.name)
        var suffix = 2
        while files.fileExists(atPath: target.path) {
            let name = "\(stem) (\(suffix))" + (ext.isEmpty ? "" : ".\(ext)")
            target = destination.appendingPathComponent(name)
            suffix += 1
        }
        try files.moveItem(at: partial, to: target)
        try? files.removeItem(at: metadataURL(id))
        offers.removeValue(forKey: id)
        return target
    }

    func cancel(id: UUID) throws {
        for url in [partialURL(id), metadataURL(id)] where files.fileExists(atPath: url.path) {
            try files.removeItem(at: url)
        }
        offers.removeValue(forKey: id)
    }

    private func partialURL(_ id: UUID) -> URL { staging.appendingPathComponent(id.uuidString + ".part") }
    private func metadataURL(_ id: UUID) -> URL { staging.appendingPathComponent(id.uuidString + ".json") }
    private func pruneExpiredPartials() {
        let cutoff = Date().addingTimeInterval(-7 * 24 * 60 * 60)
        let entries = (try? files.contentsOfDirectory(at: staging, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        for metadata in entries where metadata.pathExtension == "json" {
            guard let id = UUID(uuidString: metadata.deletingPathExtension().lastPathComponent) else { continue }
            let partial = partialURL(id)
            let dates = [metadata, partial].compactMap {
                try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
            }
            guard let latest = dates.max(), latest < cutoff else { continue }
            try? cancel(id: id)
        }
    }
    private func fileSize(_ url: URL) -> Int64 {
        (try? files.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
    }
}
