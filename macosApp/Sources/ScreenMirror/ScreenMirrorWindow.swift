import SwiftUI
import AppKit

@MainActor
final class ScreenRequestState: ObservableObject {
    static let shared = ScreenRequestState()
    @Published private(set) var pending = false
    @Published private(set) var error: String?
    private(set) var deviceID: String?
    private(set) var acceptsFrames = true
    private var generation = UUID()
    private var timeout: Task<Void, Never>?

    func request(deviceID: String) {
        guard !pending, !ScreenMirrorController.shared.active else { return }
        let requestID = UUID()
        generation = requestID
        self.deviceID = deviceID
        acceptsFrames = true
        pending = true
        error = nil
        AppEnvironment.shared.runtime.startScreen(deviceId: deviceID) { [weak self] sent in
            MainActor.assumeIsolated {
                guard let self, self.generation == requestID else { return }
                if !sent.boolValue {
                    self.pending = false
                    self.error = "Could not request screen sharing. Check that CrossSync is connected and up to date on Android."
                    return
                }
                self.timeout?.cancel()
                self.timeout = Task { [weak self] in
                    try? await Task.sleep(for: .seconds(120))
                    guard !Task.isCancelled, let self, self.generation == requestID, self.pending else { return }
                    self.stop()
                    self.error = "Screen sharing request expired. Try again."
                }
            }
        }
    }

    func started() {
        timeout?.cancel()
        pending = false
        error = nil
    }

    func ended() {
        deviceID = nil
        guard pending else { return }
        generation = UUID()
        timeout?.cancel()
        timeout = nil
        pending = false
        error = "Screen sharing ended before the first frame arrived. Try again."
    }

    func stop() {
        deviceID = nil
        generation = UUID()
        acceptsFrames = false
        timeout?.cancel()
        timeout = nil
        pending = false
        AppEnvironment.shared.runtime.stopScreen()
    }
}

struct ScreenMirrorWindow: View {
    @ObservedObject private var mirror = ScreenMirrorController.shared
    @ObservedObject private var request = ScreenRequestState.shared
    @State private var settings: SettingsStore?
    @State private var hasDisplayedScreen = false
    @State private var dropTargeted = false
    @ObservedObject private var transfers = FileTransferService.shared
    @Environment(\.dismissWindow) private var dismissWindow

    var body: some View {
        ZStack {
            if mirror.active {
                phoneFrame.ignoresSafeArea()
            } else {
                VStack(spacing: 0) {
                    inactiveContent
                    Button("Close") {
                        stop()
                        dismissWindow(id: "android-screen")
                    }
                    .buttonStyle(.glass)
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(WorkspaceLayout.inset)
                }
                .modifier(WorkspacePage())
                .padding(.top, 16)
            }
        }
        .background(MirrorWindowConfiguration(videoSize: mirror.active ? mirror.videoSize : nil))
        .preferredColorScheme(AppEnvironment.shared.appearance)
        .onAppear {
            if settings == nil { settings = SettingsStore(runtime: AppEnvironment.shared.runtime) }
        }
        .onChange(of: mirror.active) { _, active in
            if active { hasDisplayedScreen = true }
        }
        .onDisappear {
            stop()
            settings?.close()
            settings = nil
        }
    }

    private var phoneFrame: some View {
        GeometryReader { geometry in
            let screen = MirrorWindowConfiguration.fittedScreen(
                mirror.videoSize, within: geometry.size
            )
            let bezel = RoundedRectangle(cornerRadius: 28, style: .continuous)
            ScreenMirrorView()
                .frame(width: screen.width, height: screen.height)
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .strokeBorder(.black.opacity(0.65), lineWidth: 1)
                        .allowsHitTesting(false)
                }
                .padding(MirrorWindowConfiguration.bezelWidth)
                .background {
                    bezel
                        .fill(
                            LinearGradient(
                                colors: [Color(white: 0.28), Color(white: 0.09), Color(white: 0.18)],
                                startPoint: .topLeading, endPoint: .bottomTrailing
                            )
                        )
                        .gesture(WindowDragGesture())
                }
                .overlay {
                    bezel.strokeBorder(.white.opacity(0.22), lineWidth: 1)
                        .allowsHitTesting(false)
                }
                .overlay {
                    if dropTargeted, canDropFiles {
                        ZStack {
                            bezel.fill(.black.opacity(0.62))
                            bezel.strokeBorder(Color.accentColor, lineWidth: 3)
                            Text("Drop files to send")
                                .font(.headline)
                                .foregroundStyle(.white)
                                .multilineTextAlignment(.center)
                                .padding()
                        }
                        .allowsHitTesting(false)
                    }
                }
                .dropDestination(for: URL.self) { urls, _ in
                    guard canDropFiles, let deviceID = request.deviceID, transfers.addFiles(urls) else {
                        return false
                    }
                    transfers.preferredDeviceID = deviceID
                    NotificationCenter.default.post(name: .openFileTransfer, object: nil)
                    return true
                } isTargeted: { dropTargeted = $0 }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private var canDropFiles: Bool {
        guard mirror.active, !transfers.sending, let deviceID = request.deviceID else { return false }
        return AppEnvironment.shared.state.connectedDeviceIds.contains(deviceID)
    }

    @ViewBuilder private var inactiveContent: some View {
        if request.pending {
            NativeEmptyState("Waiting for screen sharing", icon: .mobile,
                             message: "Open CrossSync on Android and confirm screen sharing. To use the mouse from your Mac, allow control for this session.") {
                Button("Cancel Request") { request.stop() }
            }
        } else {
            let connectedIDs = AppEnvironment.shared.state.connectedDeviceIds
            let devices = settings?.state.devices.filter { connectedIDs.contains($0.id) } ?? []
            let title: LocalizedStringKey = hasDisplayedScreen ? "Screen sharing ended" : "Share your Android screen"
            let message: LocalizedStringKey? = request.error.map { "\($0)" }
                ?? (devices.isEmpty ? "Connect a paired Android device to start sharing." : nil)
            NativeEmptyState(title, icon: .mobile, message: message) {
                VStack {
                    if devices.isEmpty {
                        OpenDevicesButton()
                    }
                    ForEach(devices, id: \.id) { device in
                        Button("View \(device.name) Screen") { request.request(deviceID: device.id) }
                            .buttonStyle(.glass)
                    }
                }
            }
        }
    }

    private func stop() {
        request.stop()
        mirror.end()
    }
}


private struct MirrorWindowConfiguration: NSViewRepresentable {
    static let bezelWidth: CGFloat = 7
    private static let waitingSize = CGSize(width: 440, height: 420)
    let videoSize: CGSize?

    static func fittedScreen(_ video: CGSize, within available: CGSize) -> CGSize {
        guard video.width > 0, video.height > 0 else { return .zero }
        let inset = bezelWidth * 2
        let scale = max(0, min((available.width - inset) / video.width, (available.height - inset) / video.height))
        return CGSize(width: video.width * scale, height: video.height * scale)
    }

    func makeNSView(context: Context) -> WindowObserver { WindowObserver() }

    func updateNSView(_ view: WindowObserver, context: Context) {
        view.videoSize = videoSize
        view.configure()
    }

    final class WindowObserver: NSView {
        var videoSize: CGSize?
        private var appliedSize: CGSize?
        private weak var configuredWindow: NSWindow?
        private var update: Task<Void, Never>?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            configure()
        }

        func configure() {
            update?.cancel()
            update = Task { @MainActor [weak self] in
                guard !Task.isCancelled, let self, let window = self.window else { return }
                self.apply(to: window)
            }
        }

        private func apply(to window: NSWindow) {
            guard configuredWindow !== window || appliedSize != videoSize else { return }
            configuredWindow = window
            appliedSize = videoSize
            let active = videoSize != nil
            window.isOpaque = !active
            window.backgroundColor = active ? .clear : .windowBackgroundColor
            for button in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] {
                window.standardWindowButton(button)?.isHidden = active
            }
            window.contentMinSize = active ? CGSize(width: 170, height: 210) : MirrorWindowConfiguration.waitingSize

            let visible = (window.screen ?? NSScreen.main)?.visibleFrame ?? CGRect(x: 0, y: 0, width: 900, height: 760)
            let content: CGSize
            if let videoSize {
                let maxSize = CGSize(width: visible.width * 0.68, height: visible.height * 0.88)
                let screen = MirrorWindowConfiguration.fittedScreen(videoSize, within: maxSize)
                let inset = MirrorWindowConfiguration.bezelWidth * 2
                content = CGSize(width: screen.width + inset, height: screen.height + inset)
                window.contentAspectRatio = content
            } else {
                window.contentAspectRatio = .zero
                content = MirrorWindowConfiguration.waitingSize
            }

            guard !window.styleMask.contains(.fullScreen) else { return }
            let size = window.frameRect(forContentRect: CGRect(origin: .zero, size: content)).size
            let origin = CGPoint(
                x: max(visible.minX, min(visible.maxX - size.width, window.frame.midX - size.width / 2)),
                y: max(visible.minY, min(visible.maxY - size.height, window.frame.midY - size.height / 2))
            )
            window.setFrame(CGRect(origin: origin, size: size), display: true)
            window.invalidateShadow()
        }
    }
}
