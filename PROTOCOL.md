# Mote wire protocol

One TLS connection per session, TCP port 7878 by default. Inside it every message, in both directions, is

```
type u8 | length u32 big-endian | payload
```

Numbers in payloads are big-endian; f32 is IEEE 754 bits. A host closes a connection that sends a payload over 65536 bytes, or a clipSet payload over 8388609 bytes. A client closes a connection that receives one over 16777216 bytes. A message whose payload does not match its layout exactly (wrong length, undefined enum value or flag bit, invalid UTF-8) closes the connection; unknown types do too.

## Channel

- Every connection is TLS 1.3 from its first byte. There is no unencrypted form.
- A host makes a key and a self-signed certificate once and keeps them. Its fingerprint is the SHA-256 of the certificate in DER. Names and dates in the certificate mean nothing.
- A host shows a pairing code: its PIN, then 4 check digits. The check digits are the first 4 bytes of HMAC-SHA256(key: the PIN as text, message: the 32-byte fingerprint) read as a big-endian u32, modulo 10000, padded to 4 digits.
- Pairing: a client that has no fingerprint for the host computes the check digits from the typed PIN and the certificate it was offered. When they differ from the typed ones it closes without sending anything. Otherwise it keeps the fingerprint and sends hello.
- Afterwards the client closes any connection whose certificate does not have the kept fingerprint, before sending anything. It drops a kept fingerprint only when its user enters another address or code for the host.
- Nothing derived from the PIN is sent outside the TLS connection.

## Discovery

A host advertises the DNS-SD service `_mote._tcp` over mDNS with its port, named after the computer. It carries no TXT records. A client lists what it finds as places to pair with, at most 32 of them; it trusts nothing from the advertisement.

## Client to host

| Type | Name | Payload |
| --- | --- | --- |
| 1 | hello | flags u8 (bit 0 wantCursor), maxWidth u16, maxHeight u16 (0 is no limit), codecCount u8 (0..3), codecs u8 each, PIN UTF-8 (at most 64 bytes) to the end. Must be the first message, within 5 seconds of connecting, the TLS handshake included. |
| 2 | pointer | action u8 (0 move, 1 down, 2 up), button u8 (0 left, 1 right, 2 middle), x f32, y f32. Position is 0..1 across the selected display. |
| 3 | scroll | dx f32, dy f32 in wheel notches, with Android's axis signs (positive dy scrolls up, positive dx right). |
| 4 | key | down u8 (0 or 1), Android `KeyEvent` keycode i32. |
| 5 | text | UTF-8 text to type as is, at most 4096 bytes. A newline is the Return key. |
| 6 | clipSet | kind u8, data to the end, as under Clipboard. It becomes the host clipboard. Ignored unless clipboard is enabled. |
| 7 | clipEnable | u8, 1 to receive the host clipboard and allow clipSet. Off by default. |
| 8 | requestKeyframe | Empty. |
| 9 | selectDisplay | id u32, one of the ids in the last displays message. An unknown id is ignored. |
| 10 | ping | sent u64: any number the client chooses, usually its own clock in microseconds. |

Codec ids: 0 jpeg, 1 h264, 2 hevc. `codecs` lists what the client can decode, most preferred first. Every host and client supports jpeg whether listed or not.

## Host to client

| Type | Name | Payload |
| --- | --- | --- |
| 16 | frame | flags u8 (bit 0 keyframe), pts u64, data. `pts` is microseconds on the host's monotonic clock. `data` is per the chosen codec below. |
| 17 | ok | codec u8, flags u8 (bit 0 cursorChannel). The PIN was accepted. |
| 18 | denied | Empty. Sent one second after a wrong PIN, then the host closes. |
| 19 | clip | kind u8, data to the end, as under Clipboard: the host clipboard, sent whenever it changes, and on enable when the host knows it. The GNOME host only learns of a clipboard that changes during the session. |
| 20 | displays | selected u32, count u8, then per display: id u32, width u16, height u16 (pixels), primary u8 (0 or 1), nameLength u8, name UTF-8. |
| 21 | cursorPos | x f32, y f32 (0..1 across the selected display, may fall outside while the cursor is elsewhere), visible u8 (0 or 1). |
| 22 | cursorShape | format u8 (0 RGBA, 1 PNG), hotX u16, hotY u16, width u16, height u16 (1..256), image. The hotspot is in image pixels inside the image. RGBA is width x height x 4 bytes, straight alpha, rows top to bottom. PNG is a whole PNG file. |
| 23 | pong | sent u64 from the ping, then hostMicros u64: the host's clock when it answered, the same clock frame `pts` is on. |

## Session

1. The client sends hello. The host answers `ok` or `denied`.
2. `ok` names the codec the host chose: the first codec in the client's list the host can encode, else jpeg. The video is scaled to fit inside maxWidth x maxHeight, keeping its aspect ratio, when those are nonzero. `cursorChannel` is 1 only if the client set wantCursor and the host can supply it.
3. Right after `ok` the host sends displays, a cursorShape if the channel is on, then video.
4. selectDisplay switches the video to that display; the host answers with displays carrying the new selection, then a keyframe. Pointer positions always refer to the selected display.

## Video

Every frame message carries one whole picture of the selected display, in the chosen codec.

- jpeg: one JPEG, flags keyframe set.
- h264, hevc: one Annex-B access unit (start codes), one picture. Every keyframe starts with the parameter sets (SPS and PPS; VPS, SPS and PPS for hevc) in band, then an IDR. Delta frames reference only earlier frames.
- A picture size change always arrives as a keyframe.

Encoder rules for h264 and hevc, for low latency:

- No B-frames, no frame reordering, no lookahead; pts increases with every frame.
- No periodic keyframes.
- A keyframe is sent when a client joins, when the host dropped a frame for that client, when the client sends requestKeyframe, and after selectDisplay.
- A client drops delta frames until its first keyframe, and sends requestKeyframe on any decode error.

## Timing

- A host answers every ping with a pong, in order, ahead of any video it has queued.
- With `sent` and the arrival time `received` on its own clock, a client has the round trip, `received - sent`, and the host clock's lead over its own, `hostMicros - (sent + received) / 2`.
- A frame's age on arrival is the client's clock plus that lead, minus the frame's `pts`.

## Clipboard

clipSet and clip carry one piece of content: a kind, then its data.

| Kind | Content | Data |
| --- | --- | --- |
| 0 | text | UTF-8, at most 1048576 bytes |
| 1 | png | a whole PNG file, at most 8388608 bytes |
| 2 | jpeg | a whole JPEG file, at most 8388608 bytes |
| 3 | gif | a whole GIF file, at most 8388608 bytes |

- An image must start with its format's signature: 89 50 4E 47 0D 0A 1A 0A for png, FF D8 FF for jpeg, `GIF87a` or `GIF89a` for gif.
- A sender skips content over these limits, and an image of more than 33177600 pixels (7680 x 4320). It never sends part of it.
- A sender sends a JPEG or a GIF as it is and converts any other image to PNG.
- When a clipboard holds both text and an image, the text is sent.
- A receiver that can only place still images places the first frame of a GIF.
- A receiver ignores empty data, an image it cannot put on its clipboard, and an image of more than 33177600 pixels.

## Host rules

- Nothing but hello is read before the PIN is accepted. After ten wrong PINs a host refuses every hello until it restarts.
- Capture runs only while a client is connected. A new client gets the latest picture at once, since frames may only arrive when the screen changes.
- Drop rule: with jpeg a host sends each client the newest frame and drops the ones it could not send in time. With h264 and hevc a host that could not send a frame in time drops every frame for that client until its next keyframe, and forces one.
- When the client asked for the cursor channel, the host leaves the cursor out of the video and sends cursorPos at input rate and cursorShape whenever the shape changes. Otherwise the host draws the cursor into the video where it can and sends neither.
- When a client disconnects, the host releases every button and key that is still down.
- A host does not send back a clipboard it was just given.
- A host whose capture stops or cannot start closes its clients, and sends TCP keepalives so a vanished client is dropped.

## Not yet specified

- UDP transport.
