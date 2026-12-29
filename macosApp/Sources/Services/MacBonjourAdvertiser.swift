import AppKit
import Foundation
import Network
import os

@MainActor
final class MacBonjourAdvertiser: NSObject, @preconcurrency NetServiceDelegate {
    private let logger = Logger(subsystem: Bundle.main.bundleIdentifier ?? "CrossSync", category: "Bonjour")
    private let pathMonitor = NWPathMonitor()
    private let pathMonitorQueue = DispatchQueue(label: "com.crosssync.bonjour.path")
    private var service: NetService?
    private var desiredPort: Int?
    private var retryWorkItem: DispatchWorkItem?
    private var publishFailureCount = 0
    private var wakeObserver: NSObjectProtocol?

    override init() {
        super.init()

        pathMonitor.pathUpdateHandler = { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.networkPathChanged()
            }
        }
        pathMonitor.start(queue: pathMonitorQueue)

        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.republishForCurrentNetwork()
            }
        }
    }

    func update(port: Int?) {
        guard let port, port > 0 else {
            stop()
            return
        }
        if desiredPort == port && (service != nil || retryWorkItem != nil || publishFailureCount >= MAX_RETRIES) {
            return
        }

        desiredPort = port
        publishFailureCount = 0
        retryWorkItem?.cancel()
        retryWorkItem = nil
        publish(port: port)
    }

    func stop() {
        desiredPort = nil
        retryWorkItem?.cancel()
        retryWorkItem = nil
        service?.stop()
        service = nil
    }

    func netServiceDidPublish(_ sender: NetService) {
        guard service === sender else { return }
        publishFailureCount = 0
        retryWorkItem?.cancel()
        retryWorkItem = nil
        logger.info("Bonjour publish succeeded on port \(sender.port, privacy: .public)")
    }

    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        guard service === sender else { return }
        service = nil
        sender.stop()
        let errorCode = errorDict[NetService.errorCode]?.intValue ?? 0
        logger.error("Bonjour publish failed; code=\(errorCode, privacy: .public)")
        scheduleRetry()
    }

    private func publish(port: Int) {
        service?.stop()
        let nextService = NetService(
            domain: "local.",
            type: "_crosssync._tcp.",
            name: Host.current().localizedName ?? "CrossSync",
            port: Int32(port)
        )
        nextService.delegate = self
        nextService.setTXTRecord(NetService.data(fromTXTRecord: ["v": Data("1".utf8)]))
        nextService.schedule(in: .main, forMode: .common)
        service = nextService
        nextService.publish()
    }

    private func scheduleRetry() {
        guard desiredPort != nil, publishFailureCount < MAX_RETRIES else { return }
        publishFailureCount += 1
        let attempt = publishFailureCount
        let delay = 1 << (attempt - 1)
        logger.error("Bonjour retry scheduled; attempt=\(attempt, privacy: .public), delay=\(delay, privacy: .public)s")
        let retry = DispatchWorkItem { [weak self] in
            guard let self, let port = self.desiredPort else { return }
            self.retryWorkItem = nil
            self.publish(port: port)
        }
        retryWorkItem = retry
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(delay), execute: retry)
    }

    private func networkPathChanged() {
        republishForCurrentNetwork()
    }

    private func republishForCurrentNetwork() {
        guard let port = desiredPort else { return }
        retryWorkItem?.cancel()
        retryWorkItem = nil
        publishFailureCount = 0
        logger.info("Bonjour network changed; republishing")
        publish(port: port)
    }

    private let MAX_RETRIES = 3
}
