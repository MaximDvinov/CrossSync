import AppKit
@preconcurrency import ApplicationServices

@MainActor
enum NativePaste {
    static var isTrusted: Bool { AXIsProcessTrusted() }
    static func requestAccessibility() {
        let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(options)
    }
    static func openAccessibilitySettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") { NSWorkspace.shared.open(url) }
    }
    static func paste(into application: NSRunningApplication?, clipboardRevision: String?, completion: @escaping (String?) -> Void) {
        guard let application, !application.isTerminated else {
            completion("No previous app is available. Select the destination app, then press ⌘V.")
            return
        }
        guard let clipboardRevision, let expectedRevision = Int64(clipboardRevision) else {
            completion("The clipboard revision could not be confirmed. Select the destination app, then press ⌘V.")
            return
        }
        application.activate(options: [])
        guard isTrusted else {
            completion("Copied. Return to your app and press ⌘V. Enable Automatic Paste in the menu to use Return.")
            return
        }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(180))
            guard NSWorkspace.shared.frontmostApplication?.processIdentifier == application.processIdentifier else {
                completion("The previous app did not regain focus. Nothing was pasted; select it and press ⌘V.")
                return
            }
            guard Int64(NSPasteboard.general.changeCount) == expectedRevision else {
                completion("The clipboard changed before paste. Nothing was pasted.")
                return
            }
            guard let source = CGEventSource(stateID: .hidSystemState),
                  let down = CGEvent(keyboardEventSource: source, virtualKey: 9, keyDown: true),
                  let up = CGEvent(keyboardEventSource: source, virtualKey: 9, keyDown: false) else {
                completion("Paste could not be sent. Select the destination app, then press ⌘V.")
                return
            }
            down.flags = .maskCommand; up.flags = .maskCommand
            down.post(tap: .cghidEventTap); up.post(tap: .cghidEventTap)
            completion(nil)
        }
    }
}
