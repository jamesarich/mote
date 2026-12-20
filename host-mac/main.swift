import AppKit
import CoreImage
import CryptoKit
import Network
import ScreenCaptureKit
import VideoToolbox

// Wire format: see ../PROTOCOL.md. Every message is [type u8][length u32 BE][payload], numbers big-endian.
let port: UInt16 = 7878
let hostMaxWidth = 1920
let fps: Int32 = 30
let jpegQuality = 0.6
let maxAuthFailures = 10
let maxClientPayload = 65536
let maxText = 4096
let maxPin = 64
let maxClipText = 1 << 20
let maxClipImage = 8 << 20
let maxClipPixels = 7680 * 4320
let maxQueuedFrames = 2
let keyRequestInterval = 0.5

enum Msg {
    static let hello: UInt8 = 1
    static let pointer: UInt8 = 2
    static let scroll: UInt8 = 3
    static let key: UInt8 = 4
    static let text: UInt8 = 5
    static let clipSet: UInt8 = 6
    static let clipEnable: UInt8 = 7
    static let requestKeyframe: UInt8 = 8
    static let selectDisplay: UInt8 = 9
    static let ping: UInt8 = 10
    static let frame: UInt8 = 16
    static let ok: UInt8 = 17
    static let denied: UInt8 = 18
    static let clip: UInt8 = 19
    static let displays: UInt8 = 20
    static let cursorPos: UInt8 = 21
    static let pong: UInt8 = 23
    static let cursorShape: UInt8 = 22
}

enum Codec {
    static let jpeg: UInt8 = 0
    static let h264: UInt8 = 1
    static let hevc: UInt8 = 2

    /// Codecs this host can encode, probed once with a throwaway session.
    static let encodable: Set<UInt8> = {
        var s: Set<UInt8> = [jpeg]
        for codec in [h264, hevc] {
            if let probe = makeEncoder(codec, width: 640, height: 360) {
                VTCompressionSessionInvalidate(probe)
                s.insert(codec)
            }
        }
        return s
    }()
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

extension Data {
    mutating func put8(_ v: Int) { append(UInt8(truncatingIfNeeded: v)) }
    mutating func put16(_ v: Int) { put8(v >> 8); put8(v) }
    mutating func put32(_ v: UInt32) { Swift.withUnsafeBytes(of: v.bigEndian) { append(contentsOf: $0) } }
    mutating func put64(_ v: UInt64) { Swift.withUnsafeBytes(of: v.bigEndian) { append(contentsOf: $0) } }
    mutating func putF32(_ v: Float) { put32(v.bitPattern) }
}

func packet(_ type: UInt8, _ payload: Data = Data()) -> Data {
    var d = Data(capacity: payload.count + 5)
    d.append(type)
    d.put32(UInt32(payload.count))
    d.append(payload)
    return d
}

func framePacket(key: Bool, pts: UInt64, _ data: Data) -> Data {
    var d = Data(capacity: data.count + 14)
    d.append(Msg.frame)
    d.put32(UInt32(data.count + 9))
    d.put8(key ? 1 : 0)
    d.put64(pts)
    d.append(data)
    return d
}

func nowMicros() -> UInt64 { clock_gettime_nsec_np(CLOCK_UPTIME_RAW) / 1000 }

func u32(_ b: [UInt8], _ at: Int) -> UInt32 {
    UInt32(b[at]) << 24 | UInt32(b[at + 1]) << 16 | UInt32(b[at + 2]) << 8 | UInt32(b[at + 3])
}

func f32(_ b: [UInt8], _ at: Int) -> CGFloat {
    let v = Float(bitPattern: u32(b, at))
    return v.isFinite ? CGFloat(v) : 0
}

struct Hello {
    var wantCursor: Bool
    var maxWidth: Int
    var maxHeight: Int
    var codecs: [UInt8]
    var pin: String
}

func parseHello(_ b: [UInt8]) -> Hello? {
    guard b.count >= 6, b[0] & ~1 == 0 else { return nil }
    let count = Int(b[5])
    guard count <= 3, b.count >= 6 + count else { return nil }
    let codecs = Array(b[6..<6 + count])
    guard codecs.allSatisfy({ $0 <= Codec.hevc }) else { return nil }
    let pinBytes = Array(b[(6 + count)...])
    guard pinBytes.count <= maxPin, let pin = String(bytes: pinBytes, encoding: .utf8) else { return nil }
    return Hello(wantCursor: b[0] & 1 != 0, maxWidth: Int(b[1]) << 8 | Int(b[2]),
                 maxHeight: Int(b[3]) << 8 | Int(b[4]), codecs: codecs, pin: pin)
}

struct DisplayInfo {
    var id: UInt32
    var width: Int
    var height: Int
    var primary: Bool
    var name: String
}

/// What the capture stream should be: the display, the size limits of its clients and whether the cursor is baked in.
struct Target: Equatable {
    var display: CGDirectDisplayID
    var maxWidth: Int
    var maxHeight: Int
    var hideCursor: Bool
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

/// Injects input on the selected display. Used only on the server queue.
final class Input {
    private let src = CGEventSource(stateID: .hidSystemState)
    private var buttons: Set<UInt8> = []
    private var keys: Set<CGKeyCode> = []
    private var flags: CGEventFlags = []
    private var clicks: Int64 = 1
    private var lastDown = 0.0
    private var lastPoint = CGPoint.zero
    var display = CGMainDisplayID()

    private func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
        let b = CGDisplayBounds(display)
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
        let b = CGDisplayBounds(display)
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

/// A VideoToolbox session set up for real-time, reorder-free, keyframe-on-demand output.
func makeEncoder(_ codec: UInt8, width: Int, height: Int) -> VTCompressionSession? {
    var session: VTCompressionSession?
    let type = codec == Codec.hevc ? kCMVideoCodecType_HEVC : kCMVideoCodecType_H264
    let status = VTCompressionSessionCreate(
        allocator: nil, width: Int32(width), height: Int32(height), codecType: type,
        encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
        outputCallback: nil, refcon: nil, compressionSessionOut: &session)
    guard status == noErr, let session else {
        log("encoder \(codec) unavailable: \(status)")
        return nil
    }
    func set(_ key: CFString, _ value: CFTypeRef) {
        let r = VTSessionSetProperty(session, key: key, value: value)
        if r != noErr { log("encoder property \(key) rejected: \(r)") }
    }
    set(kVTCompressionPropertyKey_RealTime, kCFBooleanTrue)
    set(kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse)
    set(kVTCompressionPropertyKey_ProfileLevel,
        codec == Codec.hevc ? kVTProfileLevel_HEVC_Main_AutoLevel : kVTProfileLevel_H264_High_AutoLevel)
    set(kVTCompressionPropertyKey_MaxKeyFrameInterval, NSNumber(value: Int32.max))
    set(kVTCompressionPropertyKey_ExpectedFrameRate, NSNumber(value: fps))
    set(kVTCompressionPropertyKey_AverageBitRate, NSNumber(value: min(40_000_000, max(2_000_000, width * height * Int(fps) / 8))))
    set(kVTCompressionPropertyKey_ColorPrimaries, kCMFormatDescriptionColorPrimaries_ITU_R_709_2)
    set(kVTCompressionPropertyKey_TransferFunction, kCMFormatDescriptionTransferFunction_ITU_R_709_2)
    set(kVTCompressionPropertyKey_YCbCrMatrix, kCMFormatDescriptionYCbCrMatrix_ITU_R_709_2)
    VTCompressionSessionPrepareToEncodeFrames(session)
    return session
}

/// Encodes captured frames. Every method and all state run on `queue`, which is also the stream's handler queue.
// The callbacks are set once, before the first stream starts.
final class FrameSink: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    let queue = DispatchQueue(label: "mote.capture")
    private let ci = CIContext()
    private let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!
    private var wanted: Set<UInt8> = []
    private var forceKey: Set<UInt8> = []
    private var sessions: [UInt8: (session: VTCompressionSession, width: Int, height: Int)] = [:]
    private var last: CVPixelBuffer?
    private var lastPts: UInt64 = 0
    /// Called with (codec, keyframe, pts in microseconds, data), from any thread.
    var onEncoded: ((UInt8, Bool, UInt64, Data) -> Void)?
    var onStop: (() -> Void)?

    /// Sets the codecs to encode; with none, the held picture is released.
    func configure(_ codecs: Set<UInt8>) {
        queue.async {
            self.wanted = codecs
            for (codec, e) in self.sessions where !codecs.contains(codec) {
                VTCompressionSessionInvalidate(e.session)
                self.sessions[codec] = nil
            }
            if codecs.isEmpty { self.last = nil }
        }
    }

    /// Forces a keyframe for the codec and re-encodes the latest picture, since the screen may not change.
    func refresh(_ codec: UInt8) {
        queue.async {
            if codec != Codec.jpeg { self.forceKey.insert(codec) }
            if let last = self.last { self.encode(last, nowMicros(), [codec]) }
        }
    }

    /// The next picture of every codec is a keyframe, and the held picture is stale.
    func newSource() {
        queue.async {
            self.forceKey.formUnion(self.wanted)
            self.last = nil
        }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sb: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, let pb = sb.imageBuffer else { return }
        let seconds = sb.presentationTimeStamp.seconds
        last = pb
        encode(pb, seconds.isFinite && seconds >= 0 ? UInt64(seconds * 1_000_000) : nowMicros(), wanted)
    }

    private func encode(_ pb: CVPixelBuffer, _ time: UInt64, _ codecs: Set<UInt8>) {
        let pts = max(time, lastPts + 1)
        lastPts = pts
        if codecs.contains(Codec.jpeg) {
            let quality = [CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String): jpegQuality]
            if let jpeg = ci.jpegRepresentation(of: CIImage(cvPixelBuffer: pb), colorSpace: colorSpace, options: quality) {
                onEncoded?(Codec.jpeg, true, pts, jpeg)
            }
        }
        for codec in codecs where codec != Codec.jpeg {
            guard let session = session(codec, pb) else { continue }
            let options: CFDictionary? = forceKey.remove(codec) != nil
                ? [kVTEncodeFrameOptionKey_ForceKeyFrame as String: true] as CFDictionary : nil
            let status = VTCompressionSessionEncodeFrame(
                session, imageBuffer: pb, presentationTimeStamp: CMTime(value: Int64(pts), timescale: 1_000_000),
                duration: .invalid, frameProperties: options, infoFlagsOut: nil
            ) { status, _, sb in self.emit(codec, status, sb) }
            if status != noErr { log("encode failed: \(status)") }
        }
    }

    /// A new session, made when the picture size changes, starts with a keyframe.
    private func session(_ codec: UInt8, _ pb: CVPixelBuffer) -> VTCompressionSession? {
        let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
        if let e = sessions[codec], e.width == w, e.height == h { return e.session }
        if let old = sessions[codec] {
            VTCompressionSessionInvalidate(old.session)
            sessions[codec] = nil
        }
        guard let s = makeEncoder(codec, width: w, height: h) else {
            onStop?()
            return nil
        }
        sessions[codec] = (s, w, h)
        forceKey.remove(codec)
        return s
    }

    /// AVCC to Annex-B, with the parameter sets in front of a keyframe. Runs on a VideoToolbox thread.
    private func emit(_ codec: UInt8, _ status: OSStatus, _ sb: CMSampleBuffer?) {
        guard status == noErr, let sb, CMSampleBufferDataIsReady(sb),
              let format = CMSampleBufferGetFormatDescription(sb), let block = CMSampleBufferGetDataBuffer(sb) else { return }
        let attachments = CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: false) as? [[CFString: Any]]
        let key = (attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool) != true
        let total = CMBlockBufferGetDataLength(block)
        var bytes = [UInt8](repeating: 0, count: total)
        guard CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: total, destination: &bytes) == kCMBlockBufferNoErr
        else { return }
        var out = Data(capacity: total + 64)
        let startCode: [UInt8] = [0, 0, 0, 1]
        var lengthSize: Int32 = 4
        if let sets = parameterSets(format, hevc: codec == Codec.hevc, lengthSize: &lengthSize) {
            if key { for set in sets { out.append(contentsOf: startCode); out.append(set) } }
        } else if key {
            return
        }
        var at = 0
        while at + Int(lengthSize) <= total {
            var n = 0
            for i in 0..<Int(lengthSize) { n = n << 8 | Int(bytes[at + i]) }
            at += Int(lengthSize)
            guard n > 0, at + n <= total else { return }
            out.append(contentsOf: startCode)
            out.append(Data(bytes[at..<at + n]))
            at += n
        }
        onEncoded?(codec, key, UInt64(max(0, CMSampleBufferGetPresentationTimeStamp(sb).value)), out)
    }

    private func parameterSets(_ format: CMFormatDescription, hevc: Bool, lengthSize: inout Int32) -> [Data]? {
        var count = 0
        var header: Int32 = 0
        func get(_ i: Int, _ p: UnsafeMutablePointer<UnsafePointer<UInt8>?>?, _ size: UnsafeMutablePointer<Int>?,
                 _ count: UnsafeMutablePointer<Int>?, _ header: UnsafeMutablePointer<Int32>?) -> OSStatus {
            hevc
                ? CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: p,
                                                                     parameterSetSizeOut: size, parameterSetCountOut: count,
                                                                     nalUnitHeaderLengthOut: header)
                : CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: p,
                                                                     parameterSetSizeOut: size, parameterSetCountOut: count,
                                                                     nalUnitHeaderLengthOut: header)
        }
        guard get(0, nil, nil, &count, &header) == noErr, (1...4).contains(header) else { return nil }
        lengthSize = header
        var sets: [Data] = []
        for i in 0..<count {
            var p: UnsafePointer<UInt8>?
            var size = 0
            guard get(i, &p, &size, nil, nil) == noErr, let p else { return nil }
            sets.append(Data(bytes: p, count: size))
        }
        return sets
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        log("capture stopped: \(error.localizedDescription)")
        onStop?()
    }
}

/// Runs the capture stream only while a client is connected.
actor Capture {
    let sink = FrameSink()
    private var stream: SCStream?
    private var want: Target?
    private var running: Target?
    private var busy = false

    func set(_ target: Target?) async {
        want = target
        if busy { return }
        busy = true
        while want != running {
            if running != nil {
                try? await stream?.stopCapture()
                stream = nil
                running = nil
                log("capture stopped")
            } else if let target = want {
                do {
                    stream = try await start(target)
                    running = target
                } catch {
                    log("capture failed: \(error.localizedDescription)")
                    want = nil
                    sink.onStop?()
                }
            }
        }
        busy = false
    }

    func stopped() async {
        stream = nil
        running = nil
        want = nil
    }

    func displays() async -> [DisplayInfo] {
        guard let content = try? await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true) else { return [] }
        let names = await MainActor.run { screenNames() }
        return content.displays.prefix(255).map { d in
            var name = names[d.displayID] ?? "Display \(d.displayID)"
            while name.utf8.count > 255 { name.removeLast() }
            let mode = CGDisplayCopyDisplayMode(d.displayID)
            return DisplayInfo(id: d.displayID, width: min(65535, mode?.pixelWidth ?? d.width),
                               height: min(65535, mode?.pixelHeight ?? d.height),
                               primary: d.displayID == CGMainDisplayID(), name: name)
        }
    }

    private func start(_ target: Target) async throws -> SCStream {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        guard let display = content.displays.first(where: { $0.displayID == target.display }) else {
            throw NSError(domain: "mote", code: 1, userInfo: [NSLocalizedDescriptionKey: "no display"])
        }
        let filter = SCContentFilter(display: display, excludingWindows: [])
        let pw = Double(Float(display.width) * filter.pointPixelScale)
        let ph = Double(Float(display.height) * filter.pointPixelScale)
        var scale = min(1, Double(hostMaxWidth) / pw)
        if target.maxWidth > 0 { scale = min(scale, Double(target.maxWidth) / pw) }
        if target.maxHeight > 0 { scale = min(scale, Double(target.maxHeight) / ph) }
        let cfg = SCStreamConfiguration()
        cfg.width = max(2, Int(pw * scale) & ~1)
        cfg.height = max(2, Int(ph * scale) & ~1)
        cfg.minimumFrameInterval = CMTime(value: 1, timescale: fps)
        cfg.pixelFormat = kCVPixelFormatType_32BGRA
        cfg.showsCursor = !target.hideCursor
        cfg.queueDepth = 5
        let s = SCStream(filter: filter, configuration: cfg, delegate: sink)
        try s.addStreamOutput(sink, type: .screen, sampleHandlerQueue: sink.queue)
        try await s.startCapture()
        log("capture started display \(target.display) \(cfg.width)x\(cfg.height)")
        return s
    }
}

func screenNames() -> [UInt32: String] {
    var names: [UInt32: String] = [:]
    for screen in NSScreen.screens {
        if let n = screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber {
            names[n.uint32Value] = screen.localizedName
        }
    }
    return names
}

/// The current system cursor as a cursorShape message; main thread only.
func cursorShapePacket() -> Data? {
    let cursor = NSCursor.currentSystem ?? NSCursor.arrow
    let image = cursor.image
    guard image.size.width > 0, image.size.height > 0 else { return nil }
    var rect = CGRect(origin: .zero, size: CGSize(width: image.size.width * 2, height: image.size.height * 2))
    guard let cg = image.cgImage(forProposedRect: &rect, context: nil, hints: nil),
          (1...256).contains(cg.width), (1...256).contains(cg.height),
          let png = NSBitmapImageRep(cgImage: cg).representation(using: .png, properties: [:]) else { return nil }
    let hx = min(max(Int((cursor.hotSpot.x * CGFloat(cg.width) / image.size.width).rounded()), 0), cg.width - 1)
    let hy = min(max(Int((cursor.hotSpot.y * CGFloat(cg.height) / image.size.height).rounded()), 0), cg.height - 1)
    var p = Data()
    p.put8(1)
    p.put16(hx)
    p.put16(hy)
    p.put16(cg.width)
    p.put16(cg.height)
    p.append(png)
    return packet(Msg.cursorShape, p)
}

// Touched only on the server queue.
final class Client: @unchecked Sendable {
    let conn: NWConnection
    var authed = false
    var ready = false
    var codec = Codec.jpeg
    var cursor = false
    var maxWidth = 0
    var maxHeight = 0
    var sending = false
    var queue: [Data] = []
    var waitingKey = true
    var lastKeyRequest = 0.0
    var clipboard = false
    init(_ conn: NWConnection) { self.conn = conn }
}

// State is touched only on `q`.
final class Server: @unchecked Sendable {
    private let q = DispatchQueue(label: "mote.server")
    private let pin: String
    private var listener: NWListener?
    private var clients: [ObjectIdentifier: Client] = [:]
    private var failures = 0
    private let input = Input()
    private let capture = Capture()
    private var clipChange = -1 // main thread only
    private let targets = AsyncStream<Target?>.makeStream()
    private var displays: [DisplayInfo] = []
    private var selected = CGMainDisplayID()
    private var lastCursor: [Float] = []
    private var shape: Data?
    private var cursorOn = false // main thread only
    private var cursorTick = 0 // main thread only
    var onCount: ((Int) -> Void)?
    var onAdvertised: (() -> Void)?

    /// Called on the main thread. Sends the Mac clipboard to subscribed clients when it changes,
    /// skipping entries a password manager marked as concealed.
    func pollClipboard() {
        let pb = NSPasteboard.general
        guard pb.changeCount != clipChange else { return }
        clipChange = pb.changeCount
        let concealed = NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType")
        guard pb.types?.contains(concealed) != true, let content = clipContent(pb) else { return }
        let message = packet(Msg.clip, content)
        q.async {
            for c in self.clients.values where c.ready && c.clipboard {
                c.conn.send(content: message, completion: .contentProcessed { _ in })
            }
        }
    }

    /// Called on the main thread at display rate while a client uses the cursor channel.
    func pollCursor() {
        guard cursorOn else { return }
        let loc = CGEvent(source: nil)?.location ?? .zero
        cursorTick += 1
        let shape = cursorTick % 3 == 0 ? cursorShapePacket() : nil
        q.async { self.publishCursor(loc, shape) }
    }

    private func publishCursor(_ loc: CGPoint, _ newShape: Data?) {
        let b = CGDisplayBounds(selected)
        let pos: [Float] = [Float((loc.x - b.minX) / max(1, b.width - 1)), Float((loc.y - b.minY) / max(1, b.height - 1)),
                            b.contains(loc) ? 1 : 0]
        let users = clients.values.filter { $0.ready && $0.cursor }
        if pos != lastCursor {
            lastCursor = pos
            var p = Data()
            p.putF32(pos[0])
            p.putF32(pos[1])
            p.put8(Int(pos[2]))
            let message = packet(Msg.cursorPos, p)
            for c in users { c.conn.send(content: message, completion: .contentProcessed { _ in }) }
        }
        if let newShape, newShape != shape {
            shape = newShape
            for c in users { c.conn.send(content: newShape, completion: .contentProcessed { _ in }) }
        }
    }

    private func setClipboard(_ kind: UInt8, _ data: Data) {
        DispatchQueue.main.async {
            let pb = NSPasteboard.general
            if kind == Clip.text {
                guard let s = String(data: data, encoding: .utf8) else { return }
                pb.clearContents()
                pb.setString(s, forType: .string)
            } else {
                guard (1...maxClipPixels).contains(imagePixels(data)) else { return }
                pb.clearContents()
                pb.setData(data, forType: Clip.type(kind))
                // Most apps paste TIFF or PNG only.
                if kind != Clip.png, let tiff = NSImage(data: data)?.tiffRepresentation { pb.setData(tiff, forType: .tiff) }
            }
            self.clipChange = pb.changeCount
        }
    }

    private let identity: SecIdentity

    init(pin: String, identity: SecIdentity) {
        self.pin = pin
        self.identity = identity
    }

    func start() throws {
        _ = Codec.encodable
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 10
        tcp.keepaliveInterval = 5
        tcp.keepaliveCount = 3
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv13)
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, sec_identity_create(identity)!)
        let params = NWParameters(tls: tls, tcp: tcp)
        params.allowLocalEndpointReuse = true
        let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: port)!)
        l.service = NWListener.Service(type: "_mote._tcp")
        l.serviceRegistrationUpdateHandler = { [unowned self] change in
            log("advertising \(change)")
            if case .add = change { DispatchQueue.main.async { self.onAdvertised?() } }
        }
        l.newConnectionHandler = { [unowned self] c in self.accept(c) }
        l.stateUpdateHandler = { log("listener \($0)") }
        l.start(queue: q)
        listener = l
        capture.sink.onEncoded = { [unowned self] codec, key, pts, data in
            let message = framePacket(key: key, pts: pts, data)
            self.q.async { self.broadcast(codec, key, message) }
        }
        // Capture that stops or cannot start drops the clients, so they reconnect into a fresh stream.
        capture.sink.onStop = { [unowned self] in
            Task { await self.capture.stopped() }
            self.q.async { for c in Array(self.clients.values) where c.authed { self.close(c) } }
        }
        Task { [capture, targets] in
            for await target in targets.stream { await capture.set(target) }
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
            let limit = c.authed && head[0] == Msg.clipSet ? maxClipImage + 1 : maxClientPayload
            guard length <= limit else { return self.close(c) }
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
            guard type == Msg.hello, let hello = parseHello(b) else { return close(c) }
            if failures < maxAuthFailures && sameText(hello.pin, pin) {
                join(c, hello)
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
        case Msg.pointer:
            guard b.count == 10, b[0] <= 2, b[1] <= 2 else { return close(c) }
            input.pointer(action: b[0], button: b[1], x: f32(b, 2), y: f32(b, 6))
        case Msg.scroll:
            guard b.count == 8 else { return close(c) }
            input.scroll(dx: f32(b, 0), dy: f32(b, 4))
        case Msg.key:
            guard b.count == 5, b[0] <= 1 else { return close(c) }
            input.key(down: b[0] != 0, android: Int32(bitPattern: u32(b, 1)))
        case Msg.text:
            guard b.count <= maxText, let s = String(bytes: b, encoding: .utf8) else { return close(c) }
            input.text(s)
        case Msg.clipSet:
            guard let kind = b.first, clipValid(kind, b.dropFirst()) else { return close(c) }
            if c.clipboard && b.count > 1 { setClipboard(kind, Data(b.dropFirst())) }
        case Msg.clipEnable:
            guard b.count == 1, b[0] <= 1 else { return close(c) }
            c.clipboard = b[0] != 0
            // A new subscriber gets the current clipboard on the next poll.
            if c.clipboard { DispatchQueue.main.async { self.clipChange = -1 } }
        case Msg.requestKeyframe:
            guard b.isEmpty else { return close(c) }
            if c.ready && c.codec != Codec.jpeg { requestKey(c, explicit: true) }
        case Msg.selectDisplay:
            guard b.count == 4 else { return close(c) }
            if c.ready { select(u32(b, 0)) }
        case Msg.ping:
            guard b.count == 8 else { return close(c) }
            var answer = Data(b)
            answer.put64(nowMicros())
            c.conn.send(content: packet(Msg.pong, answer), completion: .contentProcessed { _ in })
        default:
            return close(c)
        }
        read(c)
    }

    /// Answers ok, then sends displays, the cursor shape and the first picture once the display list is known.
    private func join(_ c: Client, _ hello: Hello) {
        c.authed = true
        c.codec = hello.codecs.first { Codec.encodable.contains($0) } ?? Codec.jpeg
        c.cursor = hello.wantCursor
        c.maxWidth = hello.maxWidth
        c.maxHeight = hello.maxHeight
        log("client connected \(c.conn.endpoint), codec \(c.codec)\(c.cursor ? ", cursor channel" : "")")
        c.conn.send(content: packet(Msg.ok, Data([c.codec, c.cursor ? 1 : 0])), completion: .contentProcessed { _ in })
        countChanged()
        Task { [unowned self, capture] in
            let list = await capture.displays()
            var initial: Data?
            if c.cursor { initial = await MainActor.run { cursorShapePacket() } }
            self.q.async { self.finishJoin(c, list, initial) }
        }
        read(c)
    }

    private func finishJoin(_ c: Client, _ list: [DisplayInfo], _ cursorShape: Data?) {
        guard clients[ObjectIdentifier(c)] != nil else { return }
        guard !list.isEmpty else { return close(c) }
        displays = list
        if !list.contains(where: { $0.id == selected }) {
            selected = (list.first { $0.primary } ?? list[0]).id
            input.display = selected
            targetChanged()
        }
        c.conn.send(content: displaysPacket(), completion: .contentProcessed { _ in })
        if c.cursor {
            if let cursorShape {
                shape = cursorShape
                c.conn.send(content: cursorShape, completion: .contentProcessed { _ in })
            }
            lastCursor = []
        }
        c.ready = true
        c.waitingKey = true
        capture.sink.refresh(c.codec)
    }

    private func displaysPacket() -> Data {
        var p = Data()
        p.put32(selected)
        p.put8(displays.count)
        for d in displays {
            let name = Data(d.name.utf8)
            p.put32(d.id)
            p.put16(d.width)
            p.put16(d.height)
            p.put8(d.primary ? 1 : 0)
            p.put8(name.count)
            p.append(name)
        }
        return packet(Msg.displays, p)
    }

    private func select(_ id: UInt32) {
        guard displays.contains(where: { $0.id == id }) else { return }
        let changed = id != selected
        selected = id
        input.display = id
        let message = displaysPacket()
        for c in clients.values where c.ready { c.conn.send(content: message, completion: .contentProcessed { _ in }) }
        lastCursor = []
        if changed {
            capture.sink.newSource()
            targetChanged()
        }
        for codec in Set(clients.values.filter(\.ready).map(\.codec)) { capture.sink.refresh(codec) }
    }

    private func requestKey(_ c: Client, explicit: Bool = false) {
        let now = ProcessInfo.processInfo.systemUptime
        guard explicit || now - c.lastKeyRequest >= keyRequestInterval else { return }
        c.lastKeyRequest = now
        capture.sink.refresh(c.codec)
    }

    private func broadcast(_ codec: UInt8, _ key: Bool, _ message: Data) {
        for c in clients.values where c.ready && c.codec == codec { deliver(c, message, key) }
    }

    /// jpeg: one frame in flight per client and the newest replaces the one waiting. h264 and hevc: a frame that
    /// finds the client's queue full is dropped along with every delta after it, and a keyframe is requested.
    private func deliver(_ c: Client, _ message: Data, _ key: Bool) {
        if c.codec == Codec.jpeg {
            if c.sending { c.queue = [message] } else { transmit(c, message) }
            return
        }
        if (c.waitingKey && !key) || (c.sending && c.queue.count >= maxQueuedFrames) {
            c.waitingKey = true
            requestKey(c)
            return
        }
        c.waitingKey = false
        if c.sending { c.queue.append(message) } else { transmit(c, message) }
    }

    private func transmit(_ c: Client, _ message: Data) {
        c.sending = true
        c.conn.send(content: message, completion: .contentProcessed { [unowned self] error in
            c.sending = false
            if error != nil { return self.close(c) }
            if !c.queue.isEmpty { self.transmit(c, c.queue.removeFirst()) }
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
        let authed = clients.values.filter(\.authed)
        capture.sink.configure(Set(authed.map(\.codec)))
        targetChanged()
        let n = authed.count
        let cursor = authed.contains { $0.cursor }
        DispatchQueue.main.async {
            self.cursorOn = cursor
            self.onCount?(n)
        }
    }

    /// The stream follows the smallest size limit among clients, and hides the cursor when any client uses the cursor channel.
    private func targetChanged() {
        let authed = clients.values.filter(\.authed)
        var target: Target?
        if !authed.isEmpty {
            target = Target(display: selected,
                            maxWidth: authed.map(\.maxWidth).filter { $0 > 0 }.min() ?? 0,
                            maxHeight: authed.map(\.maxHeight).filter { $0 > 0 }.min() ?? 0,
                            hideCursor: authed.contains { $0.cursor })
        }
        targets.continuation.yield(target)
    }
}

/// The host's TLS identity and its certificate's SHA-256, making the key and certificate on first use.
func loadIdentity() -> (SecIdentity, Data)? {
    let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Mote")
    let file = folder.appendingPathComponent("identity.p12")
    if !FileManager.default.fileExists(atPath: file.path) {
        let work = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: work) }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            try FileManager.default.createDirectory(at: work, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        } catch {
            log("identity folder: \(error)")
            return nil
        }
        let key = work.appendingPathComponent("key.pem").path, cert = work.appendingPathComponent("cert.pem").path
        // An RSA key: SecPKCS12Import does not read the EC keys openssl writes.
        let made = openssl(["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "36500", "-subj", "/CN=Mote host", "-keyout", key, "-out", cert])
            && openssl(["pkcs12", "-export", "-inkey", key, "-in", cert, "-out", file.path, "-passout", "pass:mote"])
        guard made else {
            log("openssl could not make the host key")
            return nil
        }
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
    }
    guard let data = try? Data(contentsOf: file) else { return nil }
    var items: CFArray?
    let options: [String: Any] = [kSecImportExportPassphrase as String: "mote", kSecImportToMemoryOnly as String: true]
    guard SecPKCS12Import(data as CFData, options as CFDictionary, &items) == errSecSuccess,
          let first = (items as? [[String: Any]])?.first, let item = first[kSecImportItemIdentity as String] else { return nil }
    let identity = item as! SecIdentity
    var certificate: SecCertificate?
    guard SecIdentityCopyCertificate(identity, &certificate) == errSecSuccess, let certificate else { return nil }
    return (identity, Data(SHA256.hash(data: SecCertificateCopyData(certificate) as Data)))
}

func openssl(_ arguments: [String]) -> Bool {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
    process.arguments = arguments
    process.standardOutput = FileHandle.nullDevice
    process.standardError = FileHandle.nullDevice
    guard (try? process.run()) != nil else { return false }
    process.waitUntilExit()
    return process.terminationStatus == 0
}

/// The PIN followed by the 4 check digits that tie it to this host's certificate.
/// Compares in time that does not depend on where the texts differ.
func sameText(_ a: String, _ b: String) -> Bool {
    let x = Array(a.utf8), y = Array(b.utf8)
    var difference = UInt8(x.count == y.count ? 0 : 1)
    for i in 0..<max(x.count, y.count) { difference |= (i < x.count ? x[i] : 0) ^ (i < y.count ? y[i] : 0) }
    return difference == 0
}

/// Clipboard content kinds in PROTOCOL.md.
enum Clip {
    static let text: UInt8 = 0
    static let png: UInt8 = 1
    static let jpeg: UInt8 = 2
    static let gif: UInt8 = 3
    static let jpegType = NSPasteboard.PasteboardType("public.jpeg")
    static let gifType = NSPasteboard.PasteboardType("com.compuserve.gif")

    static func type(_ kind: UInt8) -> NSPasteboard.PasteboardType {
        kind == jpeg ? jpegType : kind == gif ? gifType : .png
    }
}

/// Whether a clipSet payload's kind and data keep to PROTOCOL.md.
func clipValid(_ kind: UInt8, _ data: ArraySlice<UInt8>) -> Bool {
    switch kind {
    case Clip.text: return data.count <= maxClipText && String(bytes: data, encoding: .utf8) != nil
    case Clip.png: return data.count <= maxClipImage && data.starts(with: [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
    case Clip.jpeg: return data.count <= maxClipImage && data.starts(with: [0xFF, 0xD8, 0xFF])
    case Clip.gif: return data.count <= maxClipImage && (data.starts(with: Array("GIF87a".utf8)) || data.starts(with: Array("GIF89a".utf8)))
    default: return false
    }
}

func imagePixels(_ data: Data) -> Int {
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = properties[kCGImagePropertyPixelWidth] as? Int,
          let height = properties[kCGImagePropertyPixelHeight] as? Int else { return 0 }
    return width * height
}

/// The pasteboard as a clip payload (kind, then data) that may be sent, or nil. Text wins over an image.
func clipContent(_ pb: NSPasteboard) -> Data? {
    if let s = pb.string(forType: .string), !s.isEmpty {
        return s.utf8.count <= maxClipText ? Data([Clip.text]) + Data(s.utf8) : nil
    }
    var kind = Clip.png
    var image: Data?
    for candidate in [Clip.gif, Clip.jpeg, Clip.png] {
        // Only what the copying app declared: the pasteboard can make other formats up on request.
        if pb.types?.contains(Clip.type(candidate)) == true, let data = pb.data(forType: Clip.type(candidate)) {
            kind = candidate
            image = data
            break
        }
    }
    if image == nil, let tiff = pb.data(forType: .tiff), (1...maxClipPixels).contains(imagePixels(tiff)) {
        image = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:])
    }
    guard let image, image.count <= maxClipImage, clipValid(kind, ArraySlice(image)),
          (1...maxClipPixels).contains(imagePixels(image)) else { return nil }
    return Data([kind]) + image
}

func pairingCode(pin: String, fingerprint: Data) -> String {
    let mac = HMAC<SHA256>.authenticationCode(for: fingerprint, using: SymmetricKey(data: Data(pin.utf8)))
    let value = Array(mac).prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
    return pin + String(format: "%04d", value % 10000)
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
    private let hiddenItem = NSMenuItem(title: "Not discoverable: allow Local Network for Mote", action: nil, keyEquivalent: "")

    func applicationDidFinishLaunching(_ note: Notification) {
        let defaults = UserDefaults.standard
        let pin = defaults.string(forKey: "pin") ?? String(format: "%06d", Int.random(in: 0..<1_000_000))
        defaults.set(pin, forKey: "pin")
        guard let (identity, fingerprint) = loadIdentity() else {
            log("no host key, quitting")
            NSApp.terminate(nil)
            return
        }
        let code = pairingCode(pin: pin, fingerprint: fingerprint)

        let screen = CGPreflightScreenCaptureAccess() || CGRequestScreenCaptureAccess()
        let prompt = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        let control = AXIsProcessTrustedWithOptions(prompt)
        log("started on \(lanAddress()):\(port), screen recording \(screen ? "granted" : "missing"), accessibility \(control ? "granted" : "missing")")

        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.image = menuIcon()
        let menu = NSMenu()
        menu.addItem(withTitle: "\(lanAddress()):\(port)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "Pairing code \(code.prefix(6)) \(code.suffix(4))", action: nil, keyEquivalent: "")
        menu.addItem(clientsItem)
        menu.addItem(hiddenItem)
        if !screen { menu.addItem(withTitle: "Screen Recording not granted", action: nil, keyEquivalent: "") }
        if !control { menu.addItem(withTitle: "Accessibility not granted", action: nil, keyEquivalent: "") }
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit Mote", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        item.menu = menu

        server = Server(pin: pin, identity: identity)
        server.onAdvertised = { [weak self] in self?.hiddenItem.isHidden = true }
        server.onCount = { [weak self] n in
            self?.clientsItem.title = n == 0 ? "No clients" : n == 1 ? "1 client" : "\(n) clients"
        }
        Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in self?.server.pollClipboard() }
        Timer.scheduledTimer(withTimeInterval: 1.0 / 60, repeats: true) { [weak self] _ in self?.server.pollCursor() }
        do { try server.start() } catch {
            log("listen failed: \(error.localizedDescription)")
            NSApp.terminate(nil)
        }
    }
}

if CommandLine.arguments.dropFirst().first == "pin" {
    guard let pin = UserDefaults.standard.string(forKey: "pin"), let (_, fingerprint) = loadIdentity() else {
        print("Mote has not run yet")
        exit(1)
    }
    print("address \(lanAddress()), pairing code \(pairingCode(pin: pin, fingerprint: fingerprint))")
    exit(0)
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
