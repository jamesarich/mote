import AppKit
import CoreImage
import Network
import ScreenCaptureKit

// Wire format, both directions: [type u8][length u32 BE][payload], floats BE.
//   client -> host  1 hello   pin (utf8)
//                   2 pointer action u8 (0 move, 1 down, 2 up), button u8 (0 left, 1 right, 2 middle), x f32, y f32 (0..1)
//                   3 scroll  dx f32, dy f32 (Android axis signs, in wheel notches)
//                   4 key     down u8, Android keycode i32
//                   5 text    utf8, typed as is (on-screen keyboard)
//                   6 clipSet utf8, becomes the Mac clipboard
//                   7 clipEnable u8, 1 to receive the Mac clipboard
//                  19 clip    utf8, the Mac clipboard after it changes
//   host -> client 16 frame   JPEG
//                  17 ok
//                  18 denied
let port: UInt16 = 7878
let maxWidth = 1920
let fps: Int32 = 30
let jpegQuality = 0.6
let maxAuthFailures = 10
let maxClipBytes = 1 << 16

enum Msg {
    static let hello: UInt8 = 1
    static let pointer: UInt8 = 2
    static let scroll: UInt8 = 3
    static let key: UInt8 = 4
    static let text: UInt8 = 5
    static let clipSet: UInt8 = 6
    static let clipEnable: UInt8 = 7
    static let frame: UInt8 = 16
    static let ok: UInt8 = 17
    static let denied: UInt8 = 18
    static let clip: UInt8 = 19
}

let logURL = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0]
    .appendingPathComponent("Logs/mote.log")

func log(_ s: String) {
    let line = Data("\(ISO8601DateFormatter().string(from: Date())) \(s)\n".utf8)
    FileHandle.standardError.write(line)
    if let h = try? FileHandle(forWritingTo: logURL) {
        h.seekToEndOfFile()
        h.write(line)
        try? h.close()
    } else {
        try? line.write(to: logURL)
    }
}

func packet(_ type: UInt8, _ payload: Data = Data()) -> Data {
    var d = Data(capacity: payload.count + 5)
    d.append(type)
    withUnsafeBytes(of: UInt32(payload.count).bigEndian) { d.append(contentsOf: $0) }
    d.append(payload)
    return d
}

func u32(_ b: [UInt8], _ at: Int) -> UInt32 {
    UInt32(b[at]) << 24 | UInt32(b[at + 1]) << 16 | UInt32(b[at + 2]) << 8 | UInt32(b[at + 3])
}

func f32(_ b: [UInt8], _ at: Int) -> CGFloat {
    let v = Float(bitPattern: u32(b, at))
    return v.isFinite ? CGFloat(v) : 0
}

// Android KeyEvent keycode -> macOS ANSI virtual keycode (HIToolbox Events.h).
let keymap: [Int32: CGKeyCode] = {
    var m: [Int32: CGKeyCode] = [
        66: 36, 67: 51, 112: 117, 61: 48, 62: 49, 111: 53,
        19: 126, 20: 125, 21: 123, 22: 124,
        59: 56, 60: 60, 57: 58, 58: 61, 113: 59, 114: 62, 117: 55, 118: 54, 115: 57,
        55: 43, 56: 47, 69: 27, 70: 24, 71: 33, 72: 30, 73: 42, 74: 41, 75: 39, 76: 44, 68: 50,
        92: 116, 93: 121, 122: 115, 123: 119,
    ]
    let letters: [CGKeyCode] = [0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35, 12, 15, 1, 17, 32, 9, 13, 7, 16, 6]
    for (i, vk) in letters.enumerated() { m[Int32(29 + i)] = vk }
    let digits: [CGKeyCode] = [29, 18, 19, 20, 21, 23, 22, 26, 28, 25]
    for (i, vk) in digits.enumerated() { m[Int32(7 + i)] = vk }
    let fkeys: [CGKeyCode] = [122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111]
    for (i, vk) in fkeys.enumerated() { m[Int32(131 + i)] = vk }
    return m
}()

let modifierFlags: [CGKeyCode: CGEventFlags] = [
    56: .maskShift, 60: .maskShift, 59: .maskControl, 62: .maskControl,
    58: .maskAlternate, 61: .maskAlternate, 55: .maskCommand, 54: .maskCommand,
]

/// Injects input on the main display. Used only on the server queue.
final class Input {
    private let src = CGEventSource(stateID: .hidSystemState)
    private var buttons: Set<UInt8> = []
    private var keys: Set<CGKeyCode> = []
    private var flags: CGEventFlags = []
    private var clicks: Int64 = 1
    private var lastDown = 0.0
    private var lastPoint = CGPoint.zero

    private func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
        let b = CGDisplayBounds(CGMainDisplayID())
        return CGPoint(x: b.minX + min(max(x, 0), 1) * (b.width - 1), y: b.minY + min(max(y, 0), 1) * (b.height - 1))
    }

    func pointer(action: UInt8, button: UInt8, x: CGFloat, y: CGFloat) {
        let p = point(x, y)
        let cg: CGMouseButton = button == 1 ? .right : button == 2 ? .center : .left
        var type: CGEventType
        var cgButton = cg
        switch action {
        case 1:
            guard button <= 2, !buttons.contains(button) else { return }
            buttons.insert(button)
            let now = ProcessInfo.processInfo.systemUptime
            let near = abs(p.x - lastPoint.x) < 5 && abs(p.y - lastPoint.y) < 5
            clicks = (button == 0 && near && now - lastDown < NSEvent.doubleClickInterval) ? clicks + 1 : 1
            lastDown = now
            lastPoint = p
            type = button == 1 ? .rightMouseDown : button == 2 ? .otherMouseDown : .leftMouseDown
        case 2:
            guard buttons.remove(button) != nil else { return }
            type = button == 1 ? .rightMouseUp : button == 2 ? .otherMouseUp : .leftMouseUp
        default:
            if buttons.contains(0) { type = .leftMouseDragged; cgButton = .left }
            else if buttons.contains(1) { type = .rightMouseDragged; cgButton = .right }
            else if buttons.contains(2) { type = .otherMouseDragged; cgButton = .center }
            else { type = .mouseMoved }
        }
        guard let e = CGEvent(mouseEventSource: src, mouseType: type, mouseCursorPosition: p, mouseButton: cgButton) else { return }
        if type != .mouseMoved { e.setIntegerValueField(.mouseEventClickState, value: clicks) }
        e.flags = flags
        e.post(tap: .cghidEventTap)
    }

    func scroll(dx: CGFloat, dy: CGFloat) {
        let step: CGFloat = 40
        let e = CGEvent(scrollWheelEvent2Source: src, units: .pixel, wheelCount: 2,
                        wheel1: Int32(max(-2000, min(2000, dy * step))),
                        wheel2: Int32(max(-2000, min(2000, -dx * step))), wheel3: 0)
        e?.flags = flags
        e?.post(tap: .cghidEventTap)
    }

    func key(down: Bool, android: Int32) {
        guard let vk = keymap[android] else { return }
        if down { keys.insert(vk) } else if keys.remove(vk) == nil { return }
        if let f = modifierFlags[vk] {
            if down { flags.insert(f) } else { flags.remove(f) }
        }
        let e = CGEvent(keyboardEventSource: src, virtualKey: vk, keyDown: down)
        e?.flags = flags
        e?.post(tap: .cghidEventTap)
    }

    func text(_ s: String) {
        for (i, line) in s.split(separator: "\n", omittingEmptySubsequences: false).enumerated() {
            if i > 0 {
                key(down: true, android: 66)
                key(down: false, android: 66)
            }
            let units = Array(line.utf16)
            var at = 0
            while at < units.count {
                var n = min(20, units.count - at)
                if at + n < units.count, UTF16.isLeadSurrogate(units[at + n - 1]) { n -= 1 }
                let chunk = Array(units[at..<at + n])
                for down in [true, false] {
                    let e = CGEvent(keyboardEventSource: src, virtualKey: 0, keyDown: down)
                    e?.flags = []
                    e?.keyboardSetUnicodeString(stringLength: n, unicodeString: chunk)
                    e?.post(tap: .cghidEventTap)
                }
                at += n
            }
        }
    }

    /// A client that drops mid-drag or mid-chord must not leave a button or modifier held.
    func releaseAll() {
        let loc = CGEvent(source: nil)?.location ?? .zero
        let b = CGDisplayBounds(CGMainDisplayID())
        for button in buttons {
            pointer(action: 2, button: button, x: (loc.x - b.minX) / b.width, y: (loc.y - b.minY) / b.height)
        }
        flags = []
        for vk in keys {
            let e = CGEvent(keyboardEventSource: src, virtualKey: vk, keyDown: false)
            e?.flags = []
            e?.post(tap: .cghidEventTap)
        }
        keys = []
    }
}

// The callbacks are set once, before the first stream starts.
final class FrameSink: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    private let ci = CIContext()
    private let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!
    var onFrame: ((Data) -> Void)?
    var onStop: (() -> Void)?

    func stream(_ stream: SCStream, didOutputSampleBuffer sb: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, let pb = sb.imageBuffer else { return }
        let quality = [CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String): jpegQuality]
        if let jpeg = ci.jpegRepresentation(of: CIImage(cvPixelBuffer: pb), colorSpace: colorSpace, options: quality) {
            onFrame?(jpeg)
        }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        log("capture stopped: \(error.localizedDescription)")
        onStop?()
    }
}

/// Runs the capture stream only while a client is connected.
actor Capture {
    let sink = FrameSink()
    private let queue = DispatchQueue(label: "mote.capture")
    private var stream: SCStream?
    private var want = false
    private var busy = false

    func set(_ on: Bool) async {
        want = on
        if busy { return }
        busy = true
        while want != (stream != nil) {
            if want {
                do { stream = try await start() } catch {
                    log("capture failed: \(error.localizedDescription)")
                    want = false
                    sink.onStop?()
                }
            } else {
                try? await stream?.stopCapture()
                stream = nil
                log("capture stopped")
            }
        }
        busy = false
    }

    func stopped() async {
        stream = nil
        want = false
    }

    private func start() async throws -> SCStream {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        guard let display = content.displays.first(where: { $0.displayID == CGMainDisplayID() }) ?? content.displays.first else {
            throw NSError(domain: "mote", code: 1, userInfo: [NSLocalizedDescriptionKey: "no display"])
        }
        let filter = SCContentFilter(display: display, excludingWindows: [])
        let pixels = Int(Float(display.width) * filter.pointPixelScale)
        let width = min(maxWidth, pixels) & ~1
        let cfg = SCStreamConfiguration()
        cfg.width = width
        cfg.height = (width * display.height / display.width) & ~1
        cfg.minimumFrameInterval = CMTime(value: 1, timescale: fps)
        cfg.pixelFormat = kCVPixelFormatType_32BGRA
        cfg.showsCursor = true
        cfg.queueDepth = 3
        let s = SCStream(filter: filter, configuration: cfg, delegate: sink)
        try s.addStreamOutput(sink, type: .screen, sampleHandlerQueue: queue)
        try await s.startCapture()
        log("capture started \(cfg.width)x\(cfg.height)")
        return s
    }
}

final class Client {
    let conn: NWConnection
    var authed = false
    var sending = false
    var pending: Data?
    var clipboard = false
    init(_ conn: NWConnection) { self.conn = conn }
}

final class Server {
    private let q = DispatchQueue(label: "mote.server")
    private let pin: String
    private var listener: NWListener?
    private var clients: [ObjectIdentifier: Client] = [:]
    private var failures = 0
    private var lastFrame: Data?
    private let input = Input()
    private let capture = Capture()
    private var clipChange = -1 // main thread only
    private let captureWanted = AsyncStream<Bool>.makeStream()
    var onCount: ((Int) -> Void)?

    /// Called on the main thread. Sends the Mac clipboard to subscribed clients when it changes,
    /// skipping entries a password manager marked as concealed.
    func pollClipboard() {
        let pb = NSPasteboard.general
        guard pb.changeCount != clipChange else { return }
        clipChange = pb.changeCount
        let concealed = NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType")
        guard pb.types?.contains(concealed) != true, let s = pb.string(forType: .string),
              !s.isEmpty, s.utf8.count <= maxClipBytes else { return }
        let message = packet(Msg.clip, Data(s.utf8))
        q.async {
            for c in self.clients.values where c.authed && c.clipboard {
                c.conn.send(content: message, completion: .contentProcessed { _ in })
            }
        }
    }

    private func setClipboard(_ s: String) {
        DispatchQueue.main.async {
            let pb = NSPasteboard.general
            pb.clearContents()
            pb.setString(s, forType: .string)
            self.clipChange = pb.changeCount
        }
    }

    init(pin: String) { self.pin = pin }

    func start() throws {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 10
        tcp.keepaliveInterval = 5
        tcp.keepaliveCount = 3
        let params = NWParameters(tls: nil, tcp: tcp)
        params.allowLocalEndpointReuse = true
        let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: port)!)
        l.newConnectionHandler = { [unowned self] c in self.accept(c) }
        l.stateUpdateHandler = { log("listener \($0)") }
        l.start(queue: q)
        listener = l
        capture.sink.onFrame = { [unowned self] jpeg in self.q.async { self.broadcast(jpeg) } }
        // Capture that stops or cannot start drops the clients, so they reconnect into a fresh stream.
        capture.sink.onStop = { [unowned self] in
            Task { await self.capture.stopped() }
            self.q.async { for c in Array(self.clients.values) where c.authed { self.close(c) } }
        }
        Task { [capture, captureWanted] in
            for await on in captureWanted.stream { await capture.set(on) }
        }
    }

    private func accept(_ conn: NWConnection) {
        let c = Client(conn)
        clients[ObjectIdentifier(c)] = c
        conn.stateUpdateHandler = { [unowned self] state in
            switch state {
            case .failed, .cancelled: self.drop(c)
            default: break
            }
        }
        conn.start(queue: q)
        q.asyncAfter(deadline: .now() + 5) { [unowned self] in
            if !c.authed { self.close(c) }
        }
        read(c)
    }

    private func read(_ c: Client) {
        c.conn.receive(minimumIncompleteLength: 5, maximumLength: 5) { [unowned self] data, _, _, _ in
            guard let data, data.count == 5 else { return self.close(c) }
            let head = [UInt8](data)
            let length = Int(u32(head, 1))
            guard length <= maxClipBytes else { return self.close(c) }
            if length == 0 {
                self.handle(c, head[0], [])
                return
            }
            c.conn.receive(minimumIncompleteLength: length, maximumLength: length) { [unowned self] body, _, _, _ in
                guard let body, body.count == length else { return self.close(c) }
                self.handle(c, head[0], [UInt8](body))
            }
        }
    }

    private func handle(_ c: Client, _ type: UInt8, _ b: [UInt8]) {
        guard clients[ObjectIdentifier(c)] != nil else { return }
        if !c.authed {
            guard type == Msg.hello else { return close(c) }
            let good = failures < maxAuthFailures && String(decoding: b, as: UTF8.self) == pin
            if good {
                c.authed = true
                log("client connected \(c.conn.endpoint)")
                c.conn.send(content: packet(Msg.ok), completion: .contentProcessed { _ in })
                if let lastFrame { send(c, lastFrame) }
                countChanged()
                read(c)
            } else {
                failures += 1
                log("auth failed from \(c.conn.endpoint) (\(failures)/\(maxAuthFailures), locked at the limit until restart)")
                q.asyncAfter(deadline: .now() + 1) { [unowned self] in
                    c.conn.send(content: packet(Msg.denied), completion: .contentProcessed { _ in self.close(c) })
                }
            }
            return
        }
        switch type {
        case Msg.pointer where b.count == 10:
            input.pointer(action: b[0], button: b[1], x: f32(b, 2), y: f32(b, 6))
        case Msg.scroll where b.count == 8:
            input.scroll(dx: f32(b, 0), dy: f32(b, 4))
        case Msg.key where b.count == 5:
            input.key(down: b[0] != 0, android: Int32(bitPattern: u32(b, 1)))
        case Msg.text where b.count <= 4096:
            input.text(String(decoding: b, as: UTF8.self))
        case Msg.clipSet:
            if c.clipboard { setClipboard(String(decoding: b, as: UTF8.self)) }
        case Msg.clipEnable where b.count == 1:
            c.clipboard = b[0] != 0
            // A new subscriber gets the current clipboard on the next poll.
            if c.clipboard { DispatchQueue.main.async { self.clipChange = -1 } }
        default:
            break
        }
        read(c)
    }

    private func broadcast(_ jpeg: Data) {
        lastFrame = jpeg
        for c in clients.values where c.authed { send(c, jpeg) }
    }

    /// One frame in flight per client; a newer frame replaces the one waiting.
    private func send(_ c: Client, _ jpeg: Data) {
        if c.sending {
            c.pending = jpeg
            return
        }
        c.sending = true
        c.conn.send(content: packet(Msg.frame, jpeg), completion: .contentProcessed { [unowned self] error in
            c.sending = false
            if error != nil { return self.close(c) }
            if let next = c.pending {
                c.pending = nil
                self.send(c, next)
            }
        })
    }

    private func close(_ c: Client) {
        c.conn.cancel()
        drop(c)
    }

    private func drop(_ c: Client) {
        guard clients.removeValue(forKey: ObjectIdentifier(c)) != nil else { return }
        c.conn.stateUpdateHandler = nil
        if c.authed {
            log("client disconnected \(c.conn.endpoint)")
            input.releaseAll()
            countChanged()
        }
    }

    private func countChanged() {
        let n = clients.values.filter(\.authed).count
        if n == 0 { lastFrame = nil }
        captureWanted.continuation.yield(n > 0)
        DispatchQueue.main.async { self.onCount?(n) }
    }
}

func lanAddress() -> String {
    var best = "?"
    var list: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&list) == 0 else { return best }
    defer { freeifaddrs(list) }
    var p = list
    while let i = p {
        defer { p = i.pointee.ifa_next }
        guard let sa = i.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET),
              i.pointee.ifa_flags & UInt32(IFF_LOOPBACK) == 0, i.pointee.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
            let name = String(cString: i.pointee.ifa_name)
            best = String(cString: host)
            if name == "en0" { break }
        }
    }
    return best
}

/// The app icon's screen and mote, as a menu bar template.
func menuIcon() -> NSImage {
    let image = NSImage(size: NSSize(width: 18, height: 18), flipped: false) { _ in
        let screen = NSBezierPath(roundedRect: NSRect(x: 2, y: 4, width: 14, height: 10), xRadius: 2, yRadius: 2)
        screen.lineWidth = 1.5
        NSColor.black.setStroke()
        screen.stroke()
        NSColor.black.setFill()
        NSBezierPath(ovalIn: NSRect(x: 7.25, y: 7.25, width: 3.5, height: 3.5)).fill()
        return true
    }
    image.isTemplate = true
    image.accessibilityDescription = "Mote"
    return image
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var item: NSStatusItem!
    private var server: Server!
    private let clientsItem = NSMenuItem(title: "No clients", action: nil, keyEquivalent: "")

    func applicationDidFinishLaunching(_ note: Notification) {
        let defaults = UserDefaults.standard
        let pin = defaults.string(forKey: "pin") ?? String(format: "%06d", Int.random(in: 0..<1_000_000))
        defaults.set(pin, forKey: "pin")

        let screen = CGPreflightScreenCaptureAccess() || CGRequestScreenCaptureAccess()
        let prompt = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        let control = AXIsProcessTrustedWithOptions(prompt)
        log("started on \(lanAddress()):\(port), screen recording \(screen ? "granted" : "missing"), accessibility \(control ? "granted" : "missing")")

        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.image = menuIcon()
        let menu = NSMenu()
        menu.addItem(withTitle: "\(lanAddress()):\(port)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "PIN \(pin)", action: nil, keyEquivalent: "")
        menu.addItem(clientsItem)
        if !screen { menu.addItem(withTitle: "Screen Recording not granted", action: nil, keyEquivalent: "") }
        if !control { menu.addItem(withTitle: "Accessibility not granted", action: nil, keyEquivalent: "") }
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit Mote", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        item.menu = menu

        server = Server(pin: pin)
        server.onCount = { [weak self] n in
            self?.clientsItem.title = n == 0 ? "No clients" : n == 1 ? "1 client" : "\(n) clients"
        }
        Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in self?.server.pollClipboard() }
        do { try server.start() } catch {
            log("listen failed: \(error.localizedDescription)")
            NSApp.terminate(nil)
        }
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
