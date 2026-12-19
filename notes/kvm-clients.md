# Client support for other remote-desktop and KVM protocols

Scoped, not started. The client would reach machines and devices that do not run a Mote host.

## Shape

- The connection in `shared` becomes a backend interface: phase, a frame sink, pointer, scroll, key, text, clipboard, close. Mote's own protocol is one backend.
- A saved host gains a protocol field, and the host form a protocol picker with the fields that protocol needs.
- Backends that deliver raw pixels need a framebuffer draw path beside the encoded-frame one: a mutable bitmap per session with dirty rectangles, on `SurfaceView` for Android and Skia elsewhere.
- Keys leave the client as Android keycodes today. Backends that want X11 keysyms or USB HID usages each need a table from those codes.

## Order

1. **VNC (RFB, RFC 6143).** Pure Kotlin in `shared`.
   - Encodings: Raw, CopyRect, Hextile, ZRLE, Tight, plus the cursor and desktop-size pseudo-encodings.
   - Auth: None and VNC challenge first; Apple's (type 30) for macOS Screen Sharing after.
   - Needs zlib per platform (`java.util.zip` on JVM and Android, the system zlib on iOS).
   - Targets: Proxmox and QEMU consoles, wayvnc, TigerVNC, PiKVM's VNC port, macOS Screen Sharing.
   - Proxmox serves VNC over a WebSocket behind an API ticket, so it also needs that wrapper.
2. **HTTP-style IP-KVMs** (PiKVM, NanoKVM). MJPEG or H.264 over HTTP for video, a WebSocket for keyboard and mouse as HID reports. Reuses the video decoders. One small adapter per vendor API.
3. **WebRTC IP-KVMs** (JetKVM, PiKVM's H.264 mode). Blocked on finding a WebRTC stack that covers Android, desktop and iOS from Kotlin; unchecked.
4. **RDP.** Wrap FreeRDP natively per platform; not shared code. Only if still wanted after the above.

Not planned: SPICE (Proxmox also offers VNC), and input-sharing tools such as Deskflow or Input Leap, which carry no picture.

## Open questions

- Which hardware and targets matter first. That decides whether VNC alone is enough.
- Whether the non-Mote backends should offer clipboard sync, which each protocol does differently.
