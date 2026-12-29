import AppKit

enum BannerPlacement {
    static func frame(
        below anchor: NSRect,
        size: NSSize,
        visibleFrame: NSRect,
        gap: CGFloat = 8,
    ) -> NSRect? {
        guard size.width > 0, size.height > 0, gap >= 0,
              size.width + gap * 2 <= visibleFrame.width,
              size.height + gap * 2 <= visibleFrame.height
        else { return nil }

        let minX = visibleFrame.minX + gap
        let maxX = visibleFrame.maxX - size.width - gap
        let x = min(max(anchor.midX - size.width / 2, minX), maxX)
        let y = min(anchor.minY - gap - size.height, visibleFrame.maxY - gap - size.height)
        guard y >= visibleFrame.minY + gap else { return nil }
        return NSRect(x: x, y: y, width: size.width, height: size.height)
    }
}

enum NativeWindowPlacement {
    static func accessibleFrame(for frame: NSRect, on screens: [NSRect]) -> NSRect? {
        guard !screens.isEmpty else { return nil }
        let screen = screens.max { first, second in
            intersectionArea(frame, first) < intersectionArea(frame, second)
        }!
        let width = min(frame.width, screen.width)
        let height = min(frame.height, screen.height)
        let origin = NSPoint(
            x: min(max(frame.minX, screen.minX), screen.maxX - width),
            y: min(max(frame.minY, screen.minY), screen.maxY - height),
        )
        return NSRect(origin: origin, size: NSSize(width: width, height: height))
    }

    private static func intersectionArea(_ first: NSRect, _ second: NSRect) -> CGFloat {
        let intersection = first.intersection(second)
        return intersection.isNull ? 0 : intersection.width * intersection.height
    }
}
