import Foundation
import CryptoKit

@main struct IncomingFileStoreTests {
    static func main() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let staging = root.appendingPathComponent("staging")
        let destination = root.appendingPathComponent("received")
        let store = IncomingFileStore(destination: destination, staging: staging)
        let bytes = Data("sample file".utf8)
        let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        let offer = IncomingFileStore.Offer(id: UUID(), name: "sample.txt", size: Int64(bytes.count), sha256: digest)
        let initial = try await store.begin(offer)
        precondition(initial == 0)
        _ = try await store.append(id: offer.id, offset: 0, chunk: bytes.prefix(3))
        let resumed = IncomingFileStore(destination: destination, staging: staging)
        let offset = try await resumed.begin(offer)
        precondition(offset == 3)
        _ = try await resumed.append(id: offer.id, offset: offset, chunk: bytes.dropFirst(3))
        let first = try await resumed.finish(id: offer.id)
        let contents = try Data(contentsOf: first)
        precondition(contents == bytes)
        _ = try await resumed.begin(offer)
        _ = try await resumed.append(id: offer.id, offset: 0, chunk: bytes)
        let second = try await resumed.finish(id: offer.id)
        precondition(first != second)
        let bad = IncomingFileStore.Offer(id: UUID(), name: "bad.txt", size: 1, sha256: digest)
        _ = try await resumed.begin(bad)
        _ = try await resumed.append(id: bad.id, offset: 0, chunk: Data([0]))
        do {
            _ = try await resumed.finish(id: bad.id)
            fatalError("Corruption accepted")
        } catch IncomingFileStore.Failure.integrityMismatch {}
        let traversal = IncomingFileStore.Offer(id: UUID(), name: "../escape", size: 0, sha256: digest)
        do {
            _ = try await resumed.begin(traversal)
            fatalError("Unsafe name accepted")
        } catch IncomingFileStore.Failure.invalidOffer {}
        let expired = IncomingFileStore.Offer(id: UUID(), name: "expired.txt", size: Int64(bytes.count), sha256: digest)
        _ = try await resumed.begin(expired)
        _ = try await resumed.append(id: expired.id, offset: 0, chunk: bytes.prefix(1))
        let oldDate = Date().addingTimeInterval(-8 * 24 * 60 * 60)
        for ext in ["part", "json"] {
            let path = staging.appendingPathComponent(expired.id.uuidString + "." + ext).path
            try FileManager.default.setAttributes([.modificationDate: oldDate], ofItemAtPath: path)
        }
        let restarted = try await resumed.begin(expired)
        precondition(restarted == 0)
    }
}
