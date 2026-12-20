#!/usr/bin/python3
"""Mote host for GNOME on Wayland, through Mutter's RemoteDesktop and ScreenCast D-Bus API.

Wire format: ../PROTOCOL.md. Run `mote.py pin` to print the address and PIN.
"""

import collections
import hashlib
import hmac
import os
import secrets
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time

import gi

gi.require_version("Gst", "1.0")
from gi.repository import Gio, GLib, Gst  # noqa: E402

PORT = 7878
MAX_WIDTH = 1920
FPS = 30
JPEG_QUALITY = 60
BITRATE_KBPS = 8000
MAX_AUTH_FAILURES = 10
MAX_PAYLOAD = 1 << 16
MAX_TEXT = 4096
MAX_PIN = 64
MAX_CODECS = 3
MAX_DISPLAYS = 255
MAX_DISPLAY_NAME = 255
MAX_FRAME_LAG = 0.5
SEND_BUFFER = 256 * 1024

HELLO, POINTER, SCROLL, KEY, TEXT, CLIP_SET, CLIP_ENABLE, REQUEST_KEYFRAME, SELECT_DISPLAY = range(1, 10)
FRAME, OK, DENIED, CLIP, DISPLAYS = 16, 17, 18, 19, 20
PING, PONG = 10, 23
JPEG, H264, HEVC = 0, 1, 2

RD = "org.gnome.Mutter.RemoteDesktop"
SC = "org.gnome.Mutter.ScreenCast"
DC = "org.gnome.Mutter.DisplayConfig"
TEXT_MIME = "text/plain;charset=utf-8"
MAX_CLIP_TEXT = 1 << 20
MAX_CLIP_IMAGE = 8 << 20
MAX_CLIP_PIXELS = 7680 * 4320
CLIP_TEXT, CLIP_PNG, CLIP_JPEG, CLIP_GIF = range(4)
CLIP_MIMES = {CLIP_PNG: "image/png", CLIP_JPEG: "image/jpeg", CLIP_GIF: "image/gif"}
CLIP_SIGNATURES = {
    CLIP_PNG: (b"\x89PNG\r\n\x1a\n",),
    CLIP_JPEG: (b"\xff\xd8\xff",),
    CLIP_GIF: (b"GIF87a", b"GIF89a"),
}


def clip_valid(kind, data):
    """Whether clipboard content keeps to PROTOCOL.md."""
    if kind == CLIP_TEXT:
        try:
            data.decode("utf-8")
        except UnicodeDecodeError:
            return False
        return len(data) <= MAX_CLIP_TEXT
    return kind in CLIP_SIGNATURES and len(data) <= MAX_CLIP_IMAGE and data.startswith(CLIP_SIGNATURES[kind])


def image_pixels(kind, data):
    """Width times height from an image's header, or 0 when it cannot be found."""
    try:
        if kind == CLIP_PNG:
            width, height = struct.unpack(">II", data[16:24])
            return width * height
        if kind == CLIP_GIF:
            width, height = struct.unpack("<HH", data[6:10])
            return width * height
        at = 2
        while at + 9 <= len(data) and data[at] == 0xFF:
            marker, size = data[at + 1], struct.unpack(">H", data[at + 2 : at + 4])[0]
            if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
                height, width = struct.unpack(">HH", data[at + 5 : at + 9])
                return width * height
            at += 2 + size
    except struct.error:
        pass
    return 0
PIN_PATH = os.path.join(GLib.get_user_config_dir(), "mote", "pin")

BUTTONS = {0: 0x110, 1: 0x111, 2: 0x112}  # BTN_LEFT, BTN_RIGHT, BTN_MIDDLE
KEY_ENTER = 28

Encoder = collections.namedtuple("Encoder", "name element format caps")

H264_CAPS = "video/x-h264,stream-format=byte-stream,alignment=au"
H265_CAPS = "video/x-h265,stream-format=byte-stream,alignment=au"

# Tried in order; the first whose element exists and starts on this machine is used.
CANDIDATES = {
    H264: [
        Encoder(
            "nvh264enc",
            f"nvh264enc name=enc bitrate={BITRATE_KBPS} gop-size=-1 bframes=0 zerolatency=true repeat-sequence-header=true",
            "NV12", H264_CAPS,
        ),
        Encoder(
            "vaapih264enc",
            f"vaapih264enc name=enc bitrate={BITRATE_KBPS} keyframe-period=0 max-bframes=0 rate-control=cbr",
            "NV12", H264_CAPS,
        ),
        Encoder(
            "x264enc",
            f"x264enc name=enc tune=zerolatency speed-preset=veryfast bitrate={BITRATE_KBPS} "
            'key-int-max=2147483647 bframes=0 byte-stream=true option-string="scenecut=0:repeat-headers=1"',
            "I420", H264_CAPS,
        ),
    ],
    HEVC: [
        Encoder(
            "nvh265enc",
            f"nvh265enc name=enc bitrate={BITRATE_KBPS} gop-size=-1 zerolatency=true repeat-sequence-header=true",
            "NV12", H265_CAPS,
        ),
        Encoder(
            "vaapih265enc",
            f"vaapih265enc name=enc bitrate={BITRATE_KBPS} keyframe-period=0 max-bframes=0 rate-control=cbr",
            "NV12", H265_CAPS,
        ),
        Encoder(
            "x265enc",
            f"x265enc name=enc tune=zerolatency speed-preset=veryfast bitrate={BITRATE_KBPS} "
            'key-int-max=2147483647 option-string="scenecut=0:repeat-headers=1"',
            "I420", H265_CAPS,
        ),
    ],
}

ENCODERS = {JPEG: Encoder("jpegenc", f"jpegenc name=enc quality={JPEG_QUALITY}", None, "image/jpeg")}


class Malformed(Exception):
    """A client message that breaks its layout; the connection closes."""


def _keymap():
    """Android KeyEvent keycode -> Linux evdev keycode (input-event-codes.h)."""
    m = {
        66: 28, 67: 14, 112: 111, 61: 15, 62: 57, 111: 1,
        19: 103, 20: 108, 21: 105, 22: 106,
        59: 42, 60: 54, 57: 56, 58: 100, 113: 29, 114: 97, 117: 125, 118: 126, 115: 58,
        55: 51, 56: 52, 69: 12, 70: 13, 71: 26, 72: 27, 73: 43, 74: 39, 75: 40, 76: 53, 68: 41,
        92: 104, 93: 109, 122: 102, 123: 107,
    }
    letters = [30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44]
    m.update({29 + i: code for i, code in enumerate(letters)})
    m.update({7 + i: code for i, code in enumerate([11, 2, 3, 4, 5, 6, 7, 8, 9, 10])})
    m.update({131 + i: code for i, code in enumerate([59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88])})
    return m


KEYMAP = _keymap()


def log(message):
    print(message, file=sys.stderr, flush=True)


def packet(kind, payload=b""):
    return struct.pack(">BI", kind, len(payload)) + payload


def load_pin():
    try:
        with open(PIN_PATH) as f:
            pin = f.read().strip()
        if len(pin) == 6 and pin.isdigit():
            return pin
    except FileNotFoundError:
        pass
    pin = f"{secrets.randbelow(1_000_000):06d}"
    os.makedirs(os.path.dirname(PIN_PATH), mode=0o700, exist_ok=True)
    with open(os.open(PIN_PATH, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
        f.write(pin + "\n")
    return pin


def load_identity():
    """The TLS context for clients and the certificate's fingerprint, making the key and certificate on first use."""
    folder = os.path.dirname(PIN_PATH)
    key, cert = os.path.join(folder, "key.pem"), os.path.join(folder, "cert.pem")
    if not (os.path.exists(key) and os.path.exists(cert)):
        os.makedirs(folder, mode=0o700, exist_ok=True)
        old = os.umask(0o077)
        try:
            subprocess.run(
                ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "36500", "-subj", "/CN=Mote host",
                 "-keyout", key, "-out", cert],
                check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        finally:
            os.umask(old)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.load_cert_chain(cert, key)
    with open(cert) as f:
        return context, hashlib.sha256(ssl.PEM_cert_to_DER_cert(f.read())).digest()


def pairing_code(pin, fingerprint):
    check = int.from_bytes(hmac.new(pin.encode(), fingerprint, hashlib.sha256).digest()[:4], "big") % 10000
    return f"{pin}{check:04d}"


def advertise():
    """Publishes _mote._tcp through Avahi; the returned connection keeps it published."""
    avahi = "org.freedesktop.Avahi"
    try:
        bus = Gio.bus_get_sync(Gio.BusType.SYSTEM)

        def call(path, interface, method, args=None, reply=None):
            return bus.call_sync(avahi, path, interface, method, args, reply, Gio.DBusCallFlags.NONE, 5000, None)

        name = call("/", avahi + ".Server", "GetHostName", None, GLib.VariantType("(s)")).unpack()[0]
        group = call("/", avahi + ".Server", "EntryGroupNew", None, GLib.VariantType("(o)")).unpack()[0]
        service = GLib.Variant("(iiussssqaay)", (-1, -1, 0, name, "_mote._tcp", "", "", PORT, []))
        call(group, avahi + ".EntryGroup", "AddService", service)
        call(group, avahi + ".EntryGroup", "Commit")
        log(f"advertising as {name}")
        return bus
    except GLib.Error as e:
        log(f"not advertising, clients need the address: {e.message}")
        return None


def lan_address():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.connect(("192.0.2.1", 9))  # no packet is sent; this only picks the outbound interface
            return s.getsockname()[0]
        except OSError:
            return "?"


def probe_encoders():
    """Fills ENCODERS with the first working element per codec; the parse also checks its property names."""
    for codec, candidates in CANDIDATES.items():
        for encoder in candidates:
            if Gst.ElementFactory.find(encoder.name) is None:
                continue
            try:
                probe = Gst.parse_bin_from_description(encoder.element, True)
            except GLib.Error as e:
                log(f"{encoder.name} unusable: {e.message}")
                continue
            ready = probe.set_state(Gst.State.READY) != Gst.StateChangeReturn.FAILURE
            probe.set_state(Gst.State.NULL)
            if ready:
                ENCODERS[codec] = encoder
                break
            log(f"{encoder.name} does not start")
    names = {JPEG: "jpeg", H264: "h264", HEVC: "hevc"}
    log("video: " + ", ".join(f"{names[codec]} ({e.name})" for codec, e in sorted(ENCODERS.items())))


def fit(size, max_width, max_height):
    """The even output size within the client's limits and the host's width cap, keeping the aspect ratio."""
    width, height = size
    scale = min(1.0, (min(max_width, MAX_WIDTH) if max_width else MAX_WIDTH) / width)
    if max_height:
        scale = min(scale, max_height / height)
    return max(int(width * scale) & ~1, 2), max(int(height * scale) & ~1, 2)


def branch_description(key):
    codec, width, height = key
    encoder = ENCODERS[codec]
    raw = f"video/x-raw,width={width},height={height}"
    if encoder.format:
        raw += f",format={encoder.format},colorimetry=bt709"
    return (
        "queue leaky=downstream max-size-buffers=2 max-size-bytes=0 max-size-time=0 ! videoconvert ! videoscale ! "
        f"{raw} ! {encoder.element} ! {encoder.caps} ! "
        "appsink name=sink emit-signals=true max-buffers=2 drop=false sync=false"
    )


class Branch:
    """One encoder fed from the capture tee, shared by every client with the same codec and size."""

    def __init__(self, key, on_frame):
        self.key = key
        self.on_frame = on_frame
        self.last_pts = 0
        self.bin = Gst.parse_bin_from_description(branch_description(key), True)
        self.encoder = self.bin.get_by_name("enc")
        self.bin.get_by_name("sink").connect("new-sample", self._sample)
        self.pad = None

    def _sample(self, sink):
        sample = sink.emit("pull-sample")
        if sample is None:
            return Gst.FlowReturn.OK
        buffer = sample.get_buffer()
        ok, info = buffer.map(Gst.MapFlags.READ)
        if not ok:
            return Gst.FlowReturn.OK
        data = bytes(info.data)
        buffer.unmap(info)
        keyframe = self.key[0] == JPEG or not buffer.has_flags(Gst.BufferFlags.DELTA_UNIT)
        if buffer.pts == Gst.CLOCK_TIME_NONE:
            pts = time.monotonic_ns() // 1000
        else:
            pts = (buffer.pts + self.bin.get_base_time()) // 1000
        self.last_pts = max(pts, self.last_pts + 1)
        self.on_frame(self.key, keyframe, self.last_pts, data)
        return Gst.FlowReturn.OK

    def force_keyframe(self):
        if self.key[0] == JPEG:
            return
        request = Gst.Structure.new_from_string("GstForceKeyUnit, all-headers=(boolean)true")
        self.encoder.send_event(Gst.Event.new_custom(Gst.EventType.CUSTOM_UPSTREAM, request))


class Desktop:
    """One Mutter remote-desktop session with a screen cast of one monitor, fanned out to encoder branches."""

    def __init__(self, on_frame, on_clip, on_closed):
        self.bus = Gio.bus_get_sync(Gio.BusType.SESSION)
        self.on_frame = on_frame
        self.on_clip = on_clip
        self.on_closed = on_closed
        self.lock = threading.RLock()
        self.session = None
        self.stream = None
        self.connector = None
        self.size = (1, 1)
        self.pipeline = None
        self.tee = None
        self.branches = {}
        self.wanted = set()
        self.subs = []
        self.clip_out = b""

    def _call(self, dest, path, iface, method, args=None):
        return self.bus.call_sync(dest, path, iface, method, args, None, Gio.DBusCallFlags.NONE, 5000, None)

    def notify(self, method, signature, *args):
        """Send one input event; a session that is gone drops it."""
        with self.lock:
            session = self.session
        if session is None:
            return
        try:
            self._call(RD, session, RD + ".Session", method, GLib.Variant(signature, args))
        except GLib.Error as e:
            log(f"{method} failed: {e.message}")

    def displays(self):
        """The logical monitors from Mutter's DisplayConfig, as dicts with connector, name, size and primary."""
        state = self._call(DC, "/org/gnome/Mutter/DisplayConfig", DC, "GetCurrentState").unpack()
        monitors = {m[0][0]: m for m in state[1]}
        result = []
        for _x, _y, _scale, transform, primary, members, _props in state[2]:
            connector = members[0][0]
            _spec, modes, props = monitors[connector]
            current = next((m for m in modes if m[6].get("is-current")), None)
            if current is None:
                continue
            width, height = (current[2], current[1]) if transform & 1 else (current[1], current[2])
            result.append({
                "connector": connector,
                "name": props.get("display-name", connector),
                "width": min(width, 0xFFFF),
                "height": min(height, 0xFFFF),
                "primary": primary,
            })
        return result

    def start(self, connector=None):
        with self.lock:
            if self.session is not None:
                return
            if connector is None:
                displays = self.displays()
                if not displays:
                    raise RuntimeError("no display")
                connector = next((d for d in displays if d["primary"]), displays[0])["connector"]
            session = self._call(RD, "/org/gnome/Mutter/RemoteDesktop", RD, "CreateSession").unpack()[0]
            get = GLib.Variant("(ss)", (RD + ".Session", "SessionId"))
            session_id = self._call(RD, session, "org.freedesktop.DBus.Properties", "Get", get).unpack()[0]
            link = GLib.Variant("(a{sv})", ({"remote-desktop-session-id": GLib.Variant("s", session_id)},))
            cast = self._call(SC, "/org/gnome/Mutter/ScreenCast", SC, "CreateSession", link).unpack()[0]
            record = GLib.Variant("(sa{sv})", (connector, {"cursor-mode": GLib.Variant("u", 1)}))
            stream = self._call(SC, cast, SC + ".Session", "RecordMonitor", record).unpack()[0]
            get = GLib.Variant("(ss)", (SC + ".Stream", "Parameters"))
            params = self._call(SC, stream, "org.freedesktop.DBus.Properties", "Get", get).unpack()[0]
            self.size = params.get("size", (1920, 1080))
            self.connector = connector
            sub = self.bus.signal_subscribe
            self.subs = [
                sub(SC, SC + ".Stream", "PipeWireStreamAdded", stream, None, 0, self._stream_added),
                sub(RD, RD + ".Session", "SelectionOwnerChanged", session, None, 0, self._owner_changed),
                sub(RD, RD + ".Session", "SelectionTransfer", session, None, 0, self._transfer),
                sub(RD, RD + ".Session", "Closed", session, None, 0, self._closed),
            ]
            self.session, self.stream = session, stream
            self._call(RD, session, RD + ".Session", "Start")
            try:
                self._call(RD, session, RD + ".Session", "EnableClipboard", GLib.Variant("(a{sv})", ({},)))
            except GLib.Error as e:
                log(f"clipboard unavailable: {e.message}")
            log(f"session started on {connector}, {self.size[0]}x{self.size[1]}")

    def stop(self):
        with self.lock:
            session, self.session, self.stream = self.session, None, None
            pipeline, self.pipeline, self.tee = self.pipeline, None, None
            self.branches = {}
            self.wanted = set()
            subs, self.subs = self.subs, []
        for sub in subs:
            self.bus.signal_unsubscribe(sub)
        if pipeline is not None:
            pipeline.set_state(Gst.State.NULL)
        if session is not None:
            try:
                self._call(RD, session, RD + ".Session", "Stop")
            except GLib.Error:
                pass
            log("session stopped")

    def _closed(self, *_):
        log("session closed by the desktop")
        with self.lock:
            self.session = None
        self.stop()
        self.on_closed()

    def _stream_added(self, _bus, _sender, _path, _iface, _signal, params):
        pipeline = Gst.parse_launch(
            f"pipewiresrc path={params.unpack()[0]} do-timestamp=true keepalive-time=1000 ! "
            # videoconvert pins raw system-memory video, so capture negotiates before any encoder is attached.
            f"videorate drop-only=true max-rate={FPS} ! videoconvert ! tee name=tee allow-not-linked=true"
        )
        bus = pipeline.get_bus()
        bus.add_signal_watch()
        bus.connect("message::error", lambda _b, m: self._capture_error(pipeline, m))
        try:
            with self.lock:
                if self.session is None:
                    return
                self.pipeline, self.tee = pipeline, pipeline.get_by_name("tee")
                for key in self.wanted:
                    self._attach(key)
            pipeline.set_state(Gst.State.PLAYING)
        except Exception as e:  # noqa: BLE001 - a capture that cannot start closes the clients
            log(f"capture failed: {e}")
            GLib.idle_add(self._capture_failed, pipeline)

    def _capture_error(self, pipeline, message):
        log(f"capture error: {message.parse_error()[0].message}")
        GLib.idle_add(self._capture_failed, pipeline)

    def _capture_failed(self, pipeline):
        with self.lock:
            current = self.pipeline is pipeline
        if current:
            self.stop()
            self.on_closed()
        return False

    def set_branches(self, wanted):
        """Makes the running encoders exactly the wanted (codec, width, height) keys."""
        with self.lock:
            self.wanted = set(wanted)
            if self.pipeline is None:
                return
            for key in [k for k in self.branches if k not in self.wanted]:
                self._detach(key)
            for key in self.wanted:
                if key not in self.branches:
                    self._attach(key)

    def _attach(self, key):
        branch = Branch(key, self.on_frame)
        self.pipeline.add(branch.bin)
        branch.pad = self.tee.request_pad_simple("src_%u")
        if branch.pad.link(branch.bin.get_static_pad("sink")) != Gst.PadLinkReturn.OK:
            raise RuntimeError(f"cannot link the encoder for {key}")
        branch.bin.sync_state_with_parent()
        self.branches[key] = branch

    def _detach(self, key):
        branch, pipeline, tee = self.branches.pop(key), self.pipeline, self.tee

        def unlink(pad, _info):
            pad.unlink(branch.bin.get_static_pad("sink"))
            tee.release_request_pad(pad)
            GLib.idle_add(dispose)
            return Gst.PadProbeReturn.REMOVE

        def dispose():
            branch.bin.set_state(Gst.State.NULL)
            pipeline.remove(branch.bin)
            return False

        branch.pad.add_probe(Gst.PadProbeType.IDLE, unlink)

    def clock_micros(self, key):
        """The time on the clock the frames of [key] are stamped with."""
        with self.lock:
            branch = self.branches.get(key)
        clock = branch.bin.get_clock() if branch is not None else None
        return clock.get_time() // 1000 if clock is not None else time.monotonic_ns() // 1000

    def force_keyframe(self, key):
        with self.lock:
            branch = self.branches.get(key)
        if branch is not None:
            branch.force_keyframe()
        return False

    def pointer(self, x, y):
        with self.lock:
            stream, (width, height) = self.stream, self.size
        if stream is not None:
            x, y = min(max(x, 0.0), 1.0), min(max(y, 0.0), 1.0)
            self.notify("NotifyPointerMotionAbsolute", "(sdd)", stream, x * (width - 1), y * (height - 1))

    def set_clipboard(self, kind, data):
        if kind != CLIP_TEXT and not 0 < image_pixels(kind, data) <= MAX_CLIP_PIXELS:
            return
        self.clip_out = data
        offered = [TEXT_MIME, "text/plain", "UTF8_STRING"] if kind == CLIP_TEXT else [CLIP_MIMES[kind]]
        mimes = GLib.Variant("as", offered)
        self.notify("SetSelection", "(a{sv})", {"mime-types": mimes})

    def _fd_call(self, method, args):
        with self.lock:
            session = self.session
        if session is None:
            return None
        reply, fds = self.bus.call_with_unix_fd_list_sync(
            RD, session, RD + ".Session", method, args, None, Gio.DBusCallFlags.NONE, 5000, None, None
        )
        return fds.get(reply.unpack()[0])

    # Mutter marks the selections this session set, so a clipboard a client handed over is not read back.
    def _owner_changed(self, _bus, _sender, _path, _iface, _signal, params):
        options = params.unpack()[0]
        if options.get("session-is-owner"):
            return
        offered = options.get("mime-types", [])
        # Text wins over an image; a GIF or JPEG goes as it is.
        choices = [(CLIP_TEXT, TEXT_MIME), (CLIP_GIF, "image/gif"), (CLIP_JPEG, "image/jpeg"), (CLIP_PNG, "image/png")]
        choice = next(((kind, mime) for kind, mime in choices if mime in offered), None)
        if choice is not None:
            threading.Thread(target=self._read_selection, args=choice, daemon=True).start()

    def _read_selection(self, kind, mime):
        limit = MAX_CLIP_TEXT if kind == CLIP_TEXT else MAX_CLIP_IMAGE
        try:
            fd = self._fd_call("SelectionRead", GLib.Variant("(s)", (mime,)))
            if fd is None:
                return
            with os.fdopen(fd, "rb") as f:
                data = f.read(limit + 1)
        except (GLib.Error, OSError) as e:
            log(f"clipboard read failed: {e}")
            return
        if not data or not clip_valid(kind, data):
            return
        if kind != CLIP_TEXT and not 0 < image_pixels(kind, data) <= MAX_CLIP_PIXELS:
            return
        self.on_clip(bytes([kind]) + data)

    def _transfer(self, _bus, _sender, _path, _iface, _signal, params):
        _mime, serial = params.unpack()
        threading.Thread(target=self._write_selection, args=(serial,), daemon=True).start()

    def _write_selection(self, serial):
        ok = False
        try:
            fd = self._fd_call("SelectionWrite", GLib.Variant("(u)", (serial,)))
            if fd is not None:
                with os.fdopen(fd, "wb") as f:
                    f.write(self.clip_out)
                ok = True
        except (GLib.Error, OSError) as e:
            log(f"clipboard write failed: {e}")
        self.notify("SelectionWriteDone", "(ub)", serial, ok)


class Client:
    def __init__(self, sock, address):
        self.sock = sock
        self.address = f"{address[0]}:{address[1]}"
        self.clipboard = False
        self.codec = JPEG
        self.max_width = 0
        self.max_height = 0
        self.key = None
        self.cond = threading.Condition()
        self.control = []
        self.frame = None
        self.frames = collections.deque()
        self.waiting_key = True
        self.forced = time.monotonic()
        self.closed = False
        self.deadline = None

    def read(self):
        kind, length = struct.unpack(">BI", self._exactly(5))
        # The deadline is set until the PIN is accepted; only then may a clipboard image come.
        limit = 1 + MAX_CLIP_IMAGE if kind == CLIP_SET and self.deadline is None else MAX_PAYLOAD
        if length > limit:
            raise EOFError
        return kind, self._exactly(length)

    def _exactly(self, count):
        data = bytearray()
        while len(data) < count:
            if self.deadline is not None:
                self.sock.settimeout(max(self.deadline - time.monotonic(), 0.001))
            chunk = self.sock.recv(min(count - len(data), 1 << 16))
            if not chunk:
                raise EOFError
            data += chunk
        return bytes(data)

    def send(self, message):
        with self.cond:
            self.control.append(message)
            self.cond.notify()

    def retarget(self, key):
        """Points the client at another encoder; whatever it had queued belongs to the old one."""
        with self.cond:
            self.key = key
            self.frame = None
            self.frames.clear()
            self.waiting_key = True
            self.forced = time.monotonic()

    def offer(self, message, keyframe):
        """Queues a frame message; true when the client now needs its encoder to emit a keyframe.

        jpeg keeps only the newest frame. h264 and hevc drop every frame from the first one that
        could not be sent in time until the next keyframe, which supersedes whatever is still queued.
        """
        with self.cond:
            if self.closed:
                return False
            if self.codec == JPEG:
                self.frame = message
                self.cond.notify()
                return False
            now = time.monotonic()
            if self.waiting_key:
                if not keyframe:
                    if now - self.forced < 1.0:
                        return False
                    self.forced = now
                    return True
                self.waiting_key = False
                self.frames.clear()
            elif keyframe:
                self.frames.clear()
            elif self.frames and now - self.frames[0][0] > MAX_FRAME_LAG:
                self.waiting_key = True
                self.forced = now
                return True
            self.frames.append((now, message))
            self.cond.notify()
            return False

    def write(self):
        try:
            while True:
                with self.cond:
                    self.cond.wait_for(lambda: self.control or self.frame or self.frames or self.closed)
                    if self.closed:
                        return
                    control, self.control = self.control, []
                    frame, self.frame = self.frame, None
                    queued = self.frames.popleft()[1] if self.frames else None
                for message in control:
                    self.sock.sendall(message)
                if frame:
                    self.sock.sendall(frame)
                if queued:
                    self.sock.sendall(queued)
        except OSError:
            self.close()

    def close(self):
        with self.cond:
            self.closed = True
            self.cond.notify()
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        self.sock.close()


def parse_hello(body):
    """Returns (max_width, max_height, codecs, pin bytes) or raises Malformed."""
    if len(body) < 6:
        raise Malformed
    flags, max_width, max_height, count = struct.unpack(">BHHB", body[:6])
    if flags & ~1 or count > MAX_CODECS or len(body) < 6 + count or len(body) - 6 - count > MAX_PIN:
        raise Malformed
    codecs = list(body[6:6 + count])
    pin = body[6 + count:]
    if any(codec > HEVC for codec in codecs):
        raise Malformed
    try:
        pin.decode("utf-8")
    except UnicodeDecodeError:
        raise Malformed from None
    return max_width, max_height, codecs, pin


def text_of(body):
    if len(body) > MAX_TEXT:
        raise Malformed
    try:
        return body.decode("utf-8")
    except UnicodeDecodeError:
        raise Malformed from None


class Server:
    def __init__(self, pin, tls):
        self.pin = pin.encode()
        self.tls = tls
        self.lock = threading.Lock()
        self.clients = set()
        self.failures = 0
        self.last_jpeg = {}
        self.last_clip = None
        self.buttons = set()
        self.keys = set()
        self.scroll = [0.0, 0.0]
        self.display_ids = {}
        self.session_lock = threading.Lock()
        self.desktop = Desktop(self.frame, self.clip, self.drop_all)

    def drop_all(self):
        with self.lock:
            clients = list(self.clients)
        for c in clients:
            c.close()

    def listen(self):
        listener = socket.create_server(("", PORT), reuse_port=False)
        log(f"listening on {lan_address()}:{PORT}")
        while True:
            try:
                sock, address = listener.accept()
            except OSError as e:
                log(f"accept failed: {e}")
                time.sleep(1)
                continue
            try:
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, SEND_BUFFER)
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_KEEPIDLE, 10)
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_KEEPINTVL, 5)
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_KEEPCNT, 3)
            except OSError:
                sock.close()
                continue
            threading.Thread(target=self.serve, args=(Client(sock, address),), daemon=True).start()

    def frame(self, key, keyframe, pts, data):
        message = struct.pack(">BIBQ", FRAME, 9 + len(data), 1 if keyframe else 0, pts) + data
        with self.lock:
            if key[0] == JPEG:
                self.last_jpeg[key] = message
            clients = [c for c in self.clients if c.key == key]
        if any([c.offer(message, keyframe) for c in clients]):
            GLib.idle_add(self.desktop.force_keyframe, key)

    def clip(self, data):
        with self.lock:
            self.last_clip = data
            clients = [c for c in self.clients if c.clipboard]
        for c in clients:
            c.send(packet(CLIP, data))

    def serve(self, c):
        joined = False
        raw = c.sock

        def give_up():
            try:
                raw.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

        # A timeout on the socket bounds each read, not the handshake and hello together.
        limit = threading.Timer(5, give_up)
        limit.daemon = True
        limit.start()
        try:
            c.deadline = time.monotonic() + 5
            c.sock.settimeout(5)
            c.sock = self.tls.wrap_socket(c.sock, server_side=True)
            kind, body = c.read()
            limit.cancel()
            if kind != HELLO:
                return
            c.max_width, c.max_height, codecs, pin = parse_hello(body)
            with self.lock:
                good = self.failures < MAX_AUTH_FAILURES and secrets.compare_digest(pin, self.pin)
                if not good:
                    self.failures += 1
                    failures = self.failures
            if not good:
                log(f"auth failed from {c.address} ({failures}/{MAX_AUTH_FAILURES}, locked at the limit until restart)")
                time.sleep(1)
                c.sock.sendall(packet(DENIED))
                return
            c.deadline = None
            c.sock.settimeout(None)
            c.codec = next((codec for codec in codecs if codec in ENCODERS), JPEG)
            threading.Thread(target=c.write, daemon=True).start()
            c.send(packet(OK, bytes([c.codec, 0])))
            joined = True
            self.join(c)
            while True:
                self.handle(c, *c.read())
        except (OSError, EOFError, struct.error, Malformed):
            pass  # ssl.SSLError is an OSError
        finally:
            limit.cancel()
            c.close()
            if joined:
                self.leave(c)

    def display_list(self):
        """The displays with their wire ids, which stay the same for a connector while the host runs."""
        displays = self.desktop.displays()[:MAX_DISPLAYS]
        for d in displays:
            d["id"] = self.display_ids.setdefault(d["connector"], len(self.display_ids))
        return displays

    def displays_message(self):
        displays = self.display_list()
        selected = self.display_ids.setdefault(self.desktop.connector, len(self.display_ids))
        body = struct.pack(">IB", selected, len(displays))
        for d in displays:
            name = d["name"].encode("utf-8")[:MAX_DISPLAY_NAME].decode("utf-8", "ignore").encode("utf-8")
            body += struct.pack(">IHHBB", d["id"], d["width"], d["height"], 1 if d["primary"] else 0, len(name)) + name
        return packet(DISPLAYS, body)

    def key_for(self, c):
        width, height = fit(self.desktop.size, c.max_width, c.max_height)
        return c.codec, width, height

    def wanted_keys(self):
        with self.lock:
            return {c.key for c in self.clients if c.key is not None}

    def join(self, c):
        log(f"client connected {c.address}")
        with self.session_lock:
            try:
                self.desktop.start()
                key = self.key_for(c)
                c.retarget(key)
                c.send(self.displays_message())
                with self.lock:
                    shared = any(o.key == key for o in self.clients)
                    self.clients.add(c)
                    last = self.last_jpeg.get(key)
                self.desktop.set_branches(self.wanted_keys())
                if last:
                    c.offer(last, True)
                elif shared:
                    self.desktop.force_keyframe(key)
            except Exception as e:  # noqa: BLE001 - whatever went wrong, this client must not stay half-joined
                log(f"session failed: {e}")
                c.close()

    def release_input(self):
        with self.lock:
            buttons, self.buttons = self.buttons, set()
            keys, self.keys = self.keys, set()
            self.scroll = [0.0, 0.0]
        for button in buttons:
            self.desktop.notify("NotifyPointerButton", "(ib)", BUTTONS[button], False)
        for code in keys:
            self.desktop.notify("NotifyKeyboardKeycode", "(ub)", code, False)

    def leave(self, c):
        log(f"client disconnected {c.address}")
        with self.session_lock:
            with self.lock:
                self.clients.discard(c)
                last = not self.clients
            self.release_input()
            if last:
                self.desktop.stop()
                with self.lock:
                    self.last_jpeg = {}
                    self.last_clip = None
            else:
                self.desktop.set_branches(self.wanted_keys())

    def select_display(self, display_id):
        with self.session_lock:
            connector = next((k for k, v in self.display_ids.items() if v == display_id), None)
            if connector is None:
                return
            try:
                if connector not in [d["connector"] for d in self.desktop.displays()]:
                    return
                moved = connector != self.desktop.connector
                if moved:
                    self.release_input()
                    self.desktop.stop()
                    self.desktop.start(connector)
                    with self.lock:
                        self.last_jpeg = {}
                        clients = list(self.clients)
                    for c in clients:
                        c.retarget(self.key_for(c))
                message = self.displays_message()
                with self.lock:
                    clients = list(self.clients)
                for c in clients:
                    c.send(message)
                self.desktop.set_branches(self.wanted_keys())
                if not moved:
                    for key in self.wanted_keys():
                        self.desktop.force_keyframe(key)
            except Exception as e:  # noqa: BLE001 - a capture that cannot move closes the clients
                log(f"display switch failed: {e}")
                self.drop_all()

    def handle(self, c, kind, b):
        if kind == POINTER:
            if len(b) != 10:
                raise Malformed
            action, button, x, y = struct.unpack(">BBff", b)
            if action > 2 or button > 2:
                raise Malformed
            if x == x and y == y:
                self.desktop.pointer(x, y)
            if action in (1, 2):
                down = action == 1
                with self.lock:
                    changed = (button not in self.buttons) if down else (button in self.buttons)
                    (self.buttons.add if down else self.buttons.discard)(button)
                if changed:
                    self.desktop.notify("NotifyPointerButton", "(ib)", BUTTONS[button], down)
        elif kind == SCROLL:
            if len(b) != 8:
                raise Malformed
            # Mutter counts wheel steps down and right as positive; Android counts up and right.
            for axis, (value, sign) in enumerate(zip(struct.unpack(">ff", b)[::-1], (-1, 1))):
                if value != value or abs(value) > 100:
                    continue
                self.scroll[axis] += value * sign
                steps = int(self.scroll[axis])
                if steps:
                    self.scroll[axis] -= steps
                    self.desktop.notify("NotifyPointerAxisDiscrete", "(ui)", axis, steps)
        elif kind == KEY:
            if len(b) != 5:
                raise Malformed
            down, android = struct.unpack(">Bi", b)
            if down > 1:
                raise Malformed
            code = KEYMAP.get(android)
            if code is None:
                return
            with self.lock:
                if not down and code not in self.keys:
                    return
                (self.keys.add if down else self.keys.discard)(code)
            self.desktop.notify("NotifyKeyboardKeycode", "(ub)", code, bool(down))
        elif kind == TEXT:
            for ch in text_of(b):
                if ch == "\n":
                    self.desktop.notify("NotifyKeyboardKeycode", "(ub)", KEY_ENTER, True)
                    self.desktop.notify("NotifyKeyboardKeycode", "(ub)", KEY_ENTER, False)
                    continue
                point = ord(ch)
                if point < 0x20:
                    continue
                keysym = point if point < 0x100 else 0x01000000 + point
                self.desktop.notify("NotifyKeyboardKeysym", "(ub)", keysym, True)
                self.desktop.notify("NotifyKeyboardKeysym", "(ub)", keysym, False)
        elif kind == CLIP_SET:
            if not b or not clip_valid(b[0], b[1:]):
                raise Malformed
            if c.clipboard and len(b) > 1:
                self.desktop.set_clipboard(b[0], b[1:])
        elif kind == CLIP_ENABLE:
            if len(b) != 1 or b[0] > 1:
                raise Malformed
            c.clipboard = b[0] != 0
            with self.lock:
                current = self.last_clip
            if c.clipboard and current:
                c.send(packet(CLIP, current))
        elif kind == REQUEST_KEYFRAME:
            if b:
                raise Malformed
            if c.key is not None:
                self.desktop.force_keyframe(c.key)
        elif kind == SELECT_DISPLAY:
            if len(b) != 4:
                raise Malformed
            self.select_display(struct.unpack(">I", b)[0])
        elif kind == PING:
            if len(b) != 8:
                raise Malformed
            c.send(packet(PONG, b + struct.pack(">Q", self.desktop.clock_micros(c.key))))
        else:
            raise Malformed


def main():
    pin = load_pin()
    tls, fingerprint = load_identity()
    if sys.argv[1:] == ["pin"]:
        print(f"{lan_address()}:{PORT}  pairing code {pairing_code(pin, fingerprint)}")
        return
    Gst.init(None)
    probe_encoders()
    server = Server(pin, tls)
    published = advertise()  # noqa: F841
    threading.Thread(target=server.listen, daemon=True).start()
    GLib.MainLoop().run()


if __name__ == "__main__":
    main()
