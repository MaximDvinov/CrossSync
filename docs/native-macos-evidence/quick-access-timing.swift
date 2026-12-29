import AppKit
import CoreGraphics

guard CommandLine.arguments.count == 4,
      let clientPID = Int32(CommandLine.arguments[1]),
      let receiverPID = Int32(CommandLine.arguments[2]),
      let panelWidth = Int(CommandLine.arguments[3]),
      CGPreflightPostEventAccess(),
      let receiver = NSRunningApplication(processIdentifier: receiverPID) else {
    print("Blocked: event access or isolated receiver unavailable")
    exit(2)
}

func activePID() -> pid_t? {
    NSWorkspace.shared.frontmostApplication?.processIdentifier
}

func panelIsVisible() -> Bool {
    let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements],
                                              kCGNullWindowID) as? [[String: Any]] ?? []
    return windows.contains { window in
        guard window[kCGWindowOwnerPID as String] as? Int32 == clientPID,
              let bounds = window[kCGWindowBounds as String] as? [String: Int] else {
            return false
        }
        return bounds["Width"] == panelWidth && (bounds["Height"] ?? 0) >= 300
    }
}

func postHotkey() {
    for pressed in [true, false] {
        let event = CGEvent(keyboardEventSource: nil, virtualKey: 9, keyDown: pressed)!
        event.flags = [.maskCommand, .maskShift]
        event.post(tap: .cghidEventTap)
    }
}

func waitFor(_ predicate: () -> Bool) -> Bool {
    let deadline = ProcessInfo.processInfo.systemUptime + 3
    repeat {
        if predicate() { return true }
        Thread.sleep(forTimeInterval: 0.01)
    } while ProcessInfo.processInfo.systemUptime < deadline
    return false
}

for trial in 1...5 {
    _ = receiver.activate(options: [.activateIgnoringOtherApps, .activateAllWindows])
    guard waitFor({ activePID() == receiverPID }), !panelIsVisible() else {
        print("Trial \(trial): blocked by receiver focus or an already-visible panel")
        exit(3)
    }
    let started = ProcessInfo.processInfo.systemUptime
    postHotkey()
    guard waitFor(panelIsVisible) else {
        print("Trial \(trial): panel not visible within 3000 ms")
        exit(4)
    }
    let elapsed = (ProcessInfo.processInfo.systemUptime - started) * 1000
    print("Trial \(trial): \(Int(elapsed.rounded())) ms")
    Thread.sleep(forTimeInterval: 0.3)
    guard [receiverPID, clientPID].contains(activePID() ?? -1) else { exit(5) }
    postHotkey()
    guard waitFor({ !panelIsVisible() }) else { exit(6) }
    Thread.sleep(forTimeInterval: 0.4)
}
