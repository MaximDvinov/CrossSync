import AppKit
import CrossSyncShared

private struct TestFailure: Error { let message: String }

@MainActor private func expect(_ value: @autoclosure () -> Bool, _ message: String) throws {
    guard value() else { throw TestFailure(message: message) }
}

@main private struct ClipboardRevisionTests {
    @MainActor static func main() throws {
        let suite = "com.cross.sync.clipboard-revision-tests." + UUID().uuidString
        let board = NSPasteboard(name: NSPasteboard.Name(suite))
        defer { board.releaseGlobally() }
        let service = MacDesktopServices(
            pasteboard: board,
            imageDirectory: FileManager.default.temporaryDirectory.appendingPathComponent(suite),
            sourceApplication: { "fixture.application" },
        )
        let item = NativeClipboardContent(kind: "text", text: "OTP fixture", plainText: "OTP fixture", paths: [], applicationId: nil)
        let manual = NativeClipboardContent(kind: "text", text: "manual fixture", plainText: "manual fixture", paths: [], applicationId: nil)

        let first = service.writeClipboard(content: item)
        let identical = service.writeClipboard(content: item)
        try expect(first.revision != identical.revision && identical.revision == service.clipboardRevision(), "Identical copies advance the revision")

        let committed = service.writeClipboardIfRevision(content: item, expectedRevision: identical.revision)
        try expect(committed.error == nil && committed.revision == service.clipboardRevision(), "Conditional write reports its committed revision")

        let newerManual = service.writeClipboard(content: manual)
        let stale = service.writeClipboardIfRevision(content: item, expectedRevision: committed.revision)
        try expect(
            newerManual.error == nil && stale.error == nil && stale.revision == -1 &&
                stale.currentRevision?.int32Value == newerManual.revision &&
                board.string(forType: .string) == "manual fixture",
            "Stale conditional write preserves newer manual text",
        )

        let missing = NativeClipboardContent(kind: "files", text: "", plainText: "", paths: ["/path/that/does/not/exist"], applicationId: nil)
        let beforeFailure = service.clipboardRevision()
        let failedPreparation = service.writeClipboardIfRevision(content: missing, expectedRevision: beforeFailure)
        try expect(
            failedPreparation.error != nil && service.clipboardRevision() == beforeFailure &&
                board.string(forType: .string) == "manual fixture",
            "Failed preparation preserves existing text and revision",
        )
        let privateWrite = service.writeTransientClipboard(content: item)
        try expect(
            privateWrite.error == nil && board.string(forType: .string) == "OTP fixture" &&
                board.types?.contains(NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType")) == true &&
                service.readClipboard() == nil,
            "Private clipboard writes are concealed from history",
        )
        print("PASS: clipboard revisions advance, stale writes preserve newer text, failed preparation preserves the pasteboard")
    }
}
