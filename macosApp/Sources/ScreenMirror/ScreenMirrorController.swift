import AppKit
import AVFoundation
import CoreMedia
import SwiftUI

@MainActor
final class ScreenMirrorController: ObservableObject {
    static let shared = ScreenMirrorController()
    @Published private(set) var active = false
    @Published private(set) var controlTarget: String?
    @Published private(set) var videoSize = CGSize.zero
    let layer = AVSampleBufferDisplayLayer()
    private var sps = Data()
    private var pps = Data()
    private var format: CMVideoFormatDescription?
    private var needsKeyFrame = true

    private init() {
        layer.videoGravity = .resizeAspect
        layer.backgroundColor = NSColor.black.cgColor
    }

    func receive(frame: String) {
        let followsGap = frame.first == "~"
        let frame = followsGap ? frame.dropFirst() : frame[...]
        guard frame.utf8.count <= 2_700_100 else { return }
        let target: String?
        let encoded: String
        if frame.first == "!", let separator = frame.firstIndex(of: ".") {
            target = String(frame[frame.index(after: frame.startIndex)..<separator])
            encoded = String(frame[frame.index(after: separator)...])
        } else {
            target = nil
            encoded = String(frame)
        }
        guard let data = Data(base64Encoded: encoded) else { return }
        if controlTarget != nil && (controlTarget != target || followsGap) { controlTarget = nil }
        let renderer = layer.sampleBufferRenderer
        let rendererFailed = renderer.status == .failed
        if followsGap || rendererFailed { needsKeyFrame = true }
        let units = data.withUnsafeBytes { Self.nalUnits($0) }
        var picture = Data()
        var key = false
        for unit in units {
            switch data[unit.lowerBound] & 0x1f {
            case 7:
                let parameters = data.subdata(in: unit)
                if sps != parameters { sps = parameters; format = nil; needsKeyFrame = true }
            case 8:
                let parameters = data.subdata(in: unit)
                if pps != parameters { pps = parameters; format = nil; needsKeyFrame = true }
            case 5:
                key = true
                fallthrough
            case 1:
                var length = UInt32(unit.count).bigEndian
                withUnsafeBytes(of: &length) { picture.append(contentsOf: $0) }
                picture.append(data[unit])
            default: break
            }
        }
        guard !picture.isEmpty else { return }
        if needsKeyFrame && !key {
            if rendererFailed { requestRecovery() }
            return
        }
        if format == nil, !sps.isEmpty, !pps.isEmpty {
            let status = sps.withUnsafeBytes { spsBytes in
                pps.withUnsafeBytes { ppsBytes in
                    let s = spsBytes.bindMemory(to: UInt8.self)
                    let p = ppsBytes.bindMemory(to: UInt8.self)
                    var pointers = [s.baseAddress!, p.baseAddress!]
                    var sizes = [s.count, p.count]
                    return CMVideoFormatDescriptionCreateFromH264ParameterSets(
                        allocator: kCFAllocatorDefault, parameterSetCount: 2,
                        parameterSetPointers: &pointers, parameterSetSizes: &sizes,
                        nalUnitHeaderLength: 4, formatDescriptionOut: &format)
                }
            }
            if status != noErr {
                requestRecovery()
                return
            }
        }
        guard let format else {
            requestRecovery()
            return
        }
        if needsKeyFrame {
            renderer.flush()
        } else if !renderer.isReadyForMoreMediaData {
            requestRecovery()
            return
        }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: picture.count,
            blockAllocator: kCFAllocatorDefault, customBlockSource: nil, offsetToData: 0,
            dataLength: picture.count, flags: 0, blockBufferOut: &block) == noErr,
              let block else { return }
        let copied = picture.withUnsafeBytes { bytes in
            CMBlockBufferReplaceDataBytes(with: bytes.baseAddress!, blockBuffer: block,
                                          offsetIntoDestination: 0, dataLength: bytes.count)
        }
        guard copied == noErr else { return }
        var sample: CMSampleBuffer?
        var sampleSize = picture.count
        let time = CMTime(seconds: ProcessInfo.processInfo.systemUptime, preferredTimescale: 60_000)
        var timing = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: time, decodeTimeStamp: .invalid)
        guard CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block,
                                         formatDescription: format, sampleCount: 1,
                                         sampleTimingEntryCount: 1, sampleTimingArray: &timing,
                                         sampleSizeEntryCount: 1, sampleSizeArray: &sampleSize,
                                         sampleBufferOut: &sample) == noErr, let sample else { return }
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true),
           CFArrayGetCount(attachments) > 0 {
            let dictionary = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dictionary, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                                 Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        renderer.enqueue(sample)
        let size = CMVideoFormatDescriptionGetPresentationDimensions(
            format, usePixelAspectRatio: true, useCleanAperture: true
        )
        if videoSize != size { videoSize = size }
        if controlTarget != target { controlTarget = target }
        needsKeyFrame = false
        if !active { active = true }
    }

    private func requestRecovery() {
        needsKeyFrame = true
        controlTarget = nil
        AppEnvironment.shared.runtime.requestScreenKeyFrame()
    }

    func end() {
        layer.sampleBufferRenderer.flush(removingDisplayedImage: true, completionHandler: nil)
        format = nil
        sps.removeAll()
        pps.removeAll()
        needsKeyFrame = true
        videoSize = .zero
        controlTarget = nil
        active = false
    }

    private static func nalUnits(_ bytes: UnsafeRawBufferPointer) -> [Range<Int>] {
        var result: [Range<Int>] = []
        var start: Int?
        var i = 0
        while i + 2 < bytes.count {
            var length = 0
            if bytes[i] == 0 && bytes[i + 1] == 0 {
                if bytes[i + 2] == 1 { length = 3 }
                else if i + 3 < bytes.count && bytes[i + 2] == 0 && bytes[i + 3] == 1 { length = 4 }
            }
            if length > 0 {
                if let start, i > start { result.append(start..<i) }
                start = i + length
                i += length
            } else { i += 1 }
        }
        if let start, start < bytes.count { result.append(start..<bytes.count) }
        return result
    }
}

private final class ScreenLayerView: NSView {
    private struct Press {
        let target: String
        let position: CGPoint
        let location: CGPoint
        let timestamp: TimeInterval
    }

    private var press: Press?

    override func layout() {
        super.layout()
        ScreenMirrorController.shared.layer.frame = bounds
    }
    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        let video = ScreenMirrorController.shared.layer
        guard window != nil else {
            if video.superlayer === layer { video.removeFromSuperlayer() }
            return
        }
        wantsLayer = true
        layer?.addSublayer(video)
        video.frame = bounds
    }

    override func menu(for event: NSEvent) -> NSMenu? {
        let menu = NSMenu()
        if ScreenMirrorController.shared.controlTarget != nil {
            addMenuItem("Back", action: #selector(androidBack), to: menu)
            addMenuItem("Home", action: #selector(androidHome), to: menu)
            menu.addItem(.separator())
        }
        let fullScreen = window?.styleMask.contains(.fullScreen) == true
        addMenuItem(fullScreen ? "Exit Full Screen" : "Enter Full Screen", action: #selector(toggleFullScreen), to: menu)
        addMenuItem("Stop Sharing", action: #selector(stopSharing), to: menu)
        return menu
    }

    private func addMenuItem(_ title: String, action: Selector, to menu: NSMenu) {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: "")
        item.target = self
        menu.addItem(item)
    }

    @objc private func androidBack() { navigate(home: false) }

    @objc private func androidHome() { navigate(home: true) }

    private func navigate(home: Bool) {
        guard let target = ScreenMirrorController.shared.controlTarget else { return }
        AppEnvironment.shared.runtime.sendScreenNavigation(target: target, home: home)
    }

    @objc private func toggleFullScreen() { window?.toggleFullScreen(nil) }

    @objc private func stopSharing() {
        ScreenRequestState.shared.stop()
        ScreenMirrorController.shared.end()
        window?.close()
    }

    override func mouseDown(with event: NSEvent) {
        press = nil
        let mirror = ScreenMirrorController.shared
        let location = convert(event.locationInWindow, from: nil)
        guard let target = mirror.controlTarget,
              let position = normalized(location, clamp: false) else { return }
        press = Press(target: target, position: position, location: location, timestamp: event.timestamp)
    }

    override func mouseUp(with event: NSEvent) {
        defer { press = nil }
        let location = convert(event.locationInWindow, from: nil)
        guard let press, press.target == ScreenMirrorController.shared.controlTarget,
              let destination = normalized(location, clamp: true) else { return }
        let isSwipe = hypot(location.x - press.location.x, location.y - press.location.y) > 6
        let end = isSwipe ? destination : press.position
        let duration = Int32(min(1000, max(40, (event.timestamp - press.timestamp) * 1000)))
        AppEnvironment.shared.runtime.sendScreenGesture(
            target: press.target, x: press.position.x, y: press.position.y,
            endX: end.x, endY: end.y, durationMillis: duration
        )
    }

    private func normalized(_ location: CGPoint, clamp: Bool) -> CGPoint? {
        let size = ScreenMirrorController.shared.videoSize
        guard size.width > 0, size.height > 0, bounds.width > 0, bounds.height > 0 else { return nil }
        let scale = min(bounds.width / size.width, bounds.height / size.height)
        let video = CGRect(
            x: bounds.midX - size.width * scale / 2, y: bounds.midY - size.height * scale / 2,
            width: size.width * scale, height: size.height * scale
        )
        guard clamp || video.contains(location) else { return nil }
        return CGPoint(
            x: min(1, max(0, (location.x - video.minX) / video.width)),
            y: min(1, max(0, (video.maxY - location.y) / video.height))
        )
    }
}

struct ScreenMirrorView: NSViewRepresentable {
    func makeNSView(context: Context) -> NSView { ScreenLayerView() }
    func updateNSView(_ nsView: NSView, context: Context) {}
}
