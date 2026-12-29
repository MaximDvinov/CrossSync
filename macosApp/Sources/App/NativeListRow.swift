import SwiftUI
import AppKit

enum WorkspaceLayout {
    static let inset: CGFloat = 20
    static let radius: CGFloat = 10
    static let control: CGFloat = 40
    static let compactControl: CGFloat = 32
    static let motion = Animation.easeInOut(duration: 0.20)
    static let historyMotion = Animation.smooth(duration: 0.23)
    static var navigationMotion: Animation? {
        NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? nil : .smooth(duration: 0.32)
    }
}

struct WorkspacePalette {
    let background: Color
    let surface: Color
    let control: Color
    let text: Color
    let secondary: Color
    let rule: Color

    init(_ scheme: ColorScheme, _ contrast: ColorSchemeContrast) {
        let dark = scheme == .dark
        let stronger = contrast == .increased
        background = Self.gray(dark ? 24 : 245)
        surface = Self.gray(dark ? 34 : 255)
        control = Self.gray(dark ? 48 : 234)
        text = Self.gray(dark ? 240 : 32)
        secondary = Self.gray(dark ? (stronger ? 232 : 197) : (stronger ? 38 : 80))
        rule = Self.gray(dark ? (stronger ? 140 : 62) : (stronger ? 112 : 218))
    }

    private static func gray(_ value: Double) -> Color {
        Color(white: value / 255)
    }
}

struct WorkspacePage: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast

    func body(content: Content) -> some View {
        let palette = WorkspacePalette(scheme, contrast)
        content
            .foregroundStyle(palette.text)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
                palette.background.ignoresSafeArea()
            }
    }
}

struct WorkspaceScrollHeader<Header: View>: ViewModifier {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @ViewBuilder let header: () -> Header

    func body(content: Content) -> some View {
        let background = WorkspacePalette(scheme, contrast).background
        content
            .safeAreaBar(edge: .top, spacing: 0) {
                header()
                    .background {
                        if reduceTransparency {
                            background.ignoresSafeArea(edges: .top)
                        } else {
                            Rectangle()
                                .fill(.ultraThinMaterial)
                                .overlay(background.opacity(0.25))
                                .mask {
                                    VStack(spacing: 0) {
                                        Rectangle()
                                        LinearGradient(colors: [.black, .clear],
                                                       startPoint: .top, endPoint: .bottom)
                                            .frame(height: 18)
                                    }
                                }
                                .ignoresSafeArea(edges: .top)
                        }
                    }
            }
            .scrollEdgeEffectHidden(true, for: .top)
    }
}

struct WorkspaceHeader<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        GlassEffectContainer(spacing: 8) {
            HStack(spacing: 10, content: content)
                .frame(height: WorkspaceLayout.control)
        }
        .padding(.horizontal, WorkspaceLayout.inset)
        .padding(.top, 12)
        .padding(.bottom, 10)
    }
}

struct WorkspaceGlass: ViewModifier {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    var radius: CGFloat = 12

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        if reduceTransparency || contrast == .increased {
            let palette = WorkspacePalette(scheme, contrast)
            content
                .background(palette.control, in: shape)
                .overlay {
                    shape.strokeBorder(palette.rule).allowsHitTesting(false)
                }
        } else {
            content.glassEffect(.regular.interactive(), in: shape)
        }
    }
}

extension View {
    func workspaceGlassButton(compact: Bool = false, prominent: Bool = false) -> some View {
        modifier(WorkspaceGlassButton(compact: compact, prominent: prominent))
    }

    func workspaceActionLabel(compact: Bool = false) -> some View {
        frame(minHeight: compact ? 16 : 20)
    }
}

private struct WorkspaceGlassButton: ViewModifier {
    let compact: Bool
    let prominent: Bool

    func body(content: Content) -> some View {
        Group {
            if prominent {
                content.buttonStyle(.glassProminent)
            } else {
                content.buttonStyle(.glass)
            }
        }
        .buttonBorderShape(.capsule)
        .controlSize(compact ? .large : .extraLarge)
    }
}

struct WorkspaceIconLabel: View {
    let icon: ReiconGlyph.Icon
    let label: LocalizedStringKey
    var compact = false

    var body: some View {
        Label { Text(label) } icon: { ReiconGlyph(icon, size: compact ? 18 : 22) }
            .labelStyle(.iconOnly)
            .frame(width: compact ? 16 : 20, height: compact ? 16 : 20)
    }
}

struct WorkspaceIconButton: View {
    let icon: ReiconGlyph.Icon
    let label: LocalizedStringKey
    let compact: Bool
    let action: () -> Void

    init(_ icon: ReiconGlyph.Icon, _ label: LocalizedStringKey, compact: Bool = false, action: @escaping () -> Void) {
        self.icon = icon
        self.label = label
        self.compact = compact
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            WorkspaceIconLabel(icon: icon, label: label, compact: compact)
        }
        .buttonStyle(.plain)
        .frame(width: compact ? WorkspaceLayout.compactControl : WorkspaceLayout.control,
               height: compact ? WorkspaceLayout.compactControl : WorkspaceLayout.control)
        .modifier(WorkspaceGlass(radius: (compact ? WorkspaceLayout.compactControl : WorkspaceLayout.control) / 2))
        .accessibilityLabel(label)
        .help(Text(label))
    }
}

struct WorkspaceSearchReveal<Content: View>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false
    let isPresented: Bool
    let height: CGFloat
    @ViewBuilder let content: () -> Content

    var body: some View {
        content()
            .frame(height: height)
            .fixedSize(horizontal: false, vertical: true)
            .transaction { $0.animation = nil }
            .frame(height: expanded ? height : 0, alignment: .top)
            .clipped()
            .allowsHitTesting(isPresented)
            .accessibilityHidden(!isPresented)
            .onChange(of: isPresented, initial: true) { _, visible in
                withAnimation(reduceMotion ? nil : WorkspaceLayout.historyMotion) {
                    expanded = visible
                }
            }
    }
}

struct WorkspaceSearchField: NSViewRepresentable {
    @Binding var text: String
    let prompt: String
    let isPresented: Bool
    var restoreFocus: Binding<Bool>? = nil
    var onSubmit: (() -> Bool)? = nil
    var onMove: ((Int) -> Void)? = nil
    var onCancel: (() -> Void)? = nil

    func makeNSView(context: Context) -> SearchField {
        let field = SearchField()
        field.placeholderString = prompt
        field.controlSize = context.environment.controlSize == .large ? .large : .regular
        field.setAccessibilityLabel(prompt)
        field.focusRingType = .none
        field.cell?.focusRingType = .none
        field.isEnabled = isPresented
        field.sendsSearchStringImmediately = true
        field.delegate = context.coordinator
        field.target = context.coordinator
        field.action = #selector(Coordinator.updateText(_:))
        field.didAttach = { [weak coordinator = context.coordinator] field in
            coordinator?.scheduleFocus(field)
        }
        context.coordinator.monitorEscape(in: field)
        return field
    }

    static func dismantleNSView(_ field: SearchField, coordinator: Coordinator) {
        coordinator.stopMonitoringEscape()
    }

    func updateNSView(_ field: SearchField, context: Context) {
        let coordinator = context.coordinator
        let presentationChanged = coordinator.parent.isPresented != isPresented
        coordinator.parent = self
        if field.stringValue != text { field.stringValue = text }
        if presentationChanged || restoreFocus?.wrappedValue == true {
            coordinator.scheduleFocus(field)
        }
    }

    final class SearchField: NSSearchField {
        var didAttach: ((SearchField) -> Void)?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if window != nil { didAttach?(self) }
        }

        override func becomeFirstResponder() -> Bool {
            let accepted = super.becomeFirstResponder()
            needsDisplay = true
            return accepted
        }

        override func textDidEndEditing(_ notification: Notification) {
            super.textDidEndEditing(notification)
            needsDisplay = true
        }

        override func draw(_ dirtyRect: NSRect) {
            super.draw(dirtyRect)
            guard isEnabled, currentEditor() != nil || window?.firstResponder === self else { return }
            let outline = bounds.insetBy(dx: 1, dy: 1)
            let radius = outline.height / 2
            NSColor.labelColor.withAlphaComponent(0.65).setStroke()
            let ring = NSBezierPath(roundedRect: outline, xRadius: radius, yRadius: radius)
            ring.lineWidth = 2
            ring.stroke()
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    @MainActor final class Coordinator: NSObject, NSSearchFieldDelegate {
        var parent: WorkspaceSearchField
        private var escapeMonitor: Any?

        init(parent: WorkspaceSearchField) { self.parent = parent }

        func monitorEscape(in field: SearchField) {
            escapeMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self, weak field] event in
                // NSSearchField can consume Escape before its text delegate sees cancelOperation.
                guard event.keyCode == 53, let self, let field, let window = field.window,
                      event.window === window, parent.isPresented,
                      field.currentEditor() != nil || window.firstResponder === field,
                      let cancel = parent.onCancel else { return event }
                cancel()
                return nil
            }
        }

        func stopMonitoringEscape() {
            if let escapeMonitor { NSEvent.removeMonitor(escapeMonitor) }
            escapeMonitor = nil
        }

        func scheduleFocus(_ field: SearchField) {
            Task { @MainActor [weak self, weak field] in
                guard let self, let field, let window = field.window else { return }
                field.isEnabled = parent.isPresented
                guard parent.isPresented else { return }
                if field.currentEditor() != nil || window.makeFirstResponder(field) {
                    parent.restoreFocus?.wrappedValue = false
                }
            }
        }

        func controlTextDidChange(_ notification: Notification) {
            if let field = notification.object as? NSSearchField { updateText(field) }
        }

        @MainActor @objc func updateText(_ field: NSSearchField) {
            if parent.text != field.stringValue { parent.text = field.stringValue }
        }

        func control(_ control: NSControl, textView: NSTextView, doCommandBy command: Selector) -> Bool {
            switch command {
            case #selector(NSResponder.insertNewline):
                return parent.onSubmit?() ?? false
            case #selector(NSResponder.moveUp):
                guard let move = parent.onMove else { return false }
                move(-1)
            case #selector(NSResponder.moveDown):
                guard let move = parent.onMove else { return false }
                move(1)
            case #selector(NSResponder.cancelOperation):
                guard let cancel = parent.onCancel else { return false }
                cancel()
            default:
                return false
            }
            return true
        }
    }
}

struct NativeListRow<Content: View>: View {
    var selected = false
    var focused = false
    var interactive = false
    var cornerRadius: CGFloat = WorkspaceLayout.radius
    @ViewBuilder let content: () -> Content
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var hovering = false

    var body: some View {
        let palette = WorkspacePalette(scheme, contrast)
        let shape = RoundedRectangle(cornerRadius: cornerRadius)
        content()
            .frame(maxWidth: .infinity, alignment: .leading)
            .background((interactive && hovering) || selected ? palette.control : palette.surface, in: shape)
            .overlay {
                shape.strokeBorder(
                    focused ? Color(nsColor: .keyboardFocusIndicatorColor) :
                        (selected ? palette.secondary : contrast == .increased ? palette.rule : .clear),
                    lineWidth: focused ? 2 : 1
                )
                .allowsHitTesting(false)
            }
            .animation(reduceMotion ? nil : WorkspaceLayout.motion, value: selected)
            .onHover { hovering = $0 }
    }
}

struct ReiconGlyph: View {
    enum Icon: String, CaseIterable {
        case copy, notification, mobile, add, trash, xmark
        case search = "search-normal"
        case brand = "crosssync-mark"
        case brandOffline = "crosssync-mark-offline"
        case settings = "compose-settings"
        case back = "compose-back"
        case bell = "compose-bell"
        case more = "compose-more"

        var resource: String {
            switch self {
            case .brand, .brandOffline, .settings, .back, .bell, .more: rawValue
            default: "reicon-\(rawValue)"
            }
        }
    }

    let icon: Icon
    let size: CGFloat
    private static let images: [Icon: NSImage] = {
        var images: [Icon: NSImage] = [:]
        for icon in Icon.allCases {
            guard let url = Bundle.main.url(forResource: icon.resource, withExtension: "svg"),
                  let image = NSImage(contentsOf: url)
            else { continue }
            image.isTemplate = true
            images[icon] = image
        }
        return images
    }()

    init(_ icon: Icon = .copy, size: CGFloat = 16) {
        self.icon = icon
        self.size = size
    }

    var body: some View {
        if let image = Self.images[icon] {
            Image(nsImage: image)
                .resizable()
                .renderingMode(.template)
                .frame(width: size, height: size)
                .accessibilityHidden(true)
        }
    }
}

struct NativeEmptyState<Actions: View>: View {
    let title: LocalizedStringKey
    let icon: ReiconGlyph.Icon
    let message: LocalizedStringKey?
    @ViewBuilder let actions: () -> Actions

    init(_ title: LocalizedStringKey, icon: ReiconGlyph.Icon, message: LocalizedStringKey? = nil,
         @ViewBuilder actions: @escaping () -> Actions) {
        self.title = title
        self.icon = icon
        self.message = message
        self.actions = actions
    }

    var body: some View {
        VStack(spacing: 8) {
            ReiconGlyph(icon, size: 28)
                .foregroundStyle(.secondary)
                .padding(.bottom, 4)
            Text(title)
                .font(.system(size: 17, weight: .semibold))
                .accessibilityAddTraits(.isHeader)
            if let message {
                Text(message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 310)
            }
            actions()
                .padding(.top, 4)
        }
        .padding(WorkspaceLayout.inset)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

extension NativeEmptyState where Actions == EmptyView {
    init(_ title: LocalizedStringKey, icon: ReiconGlyph.Icon, message: LocalizedStringKey? = nil) {
        self.init(title, icon: icon, message: message) { EmptyView() }
    }
}
