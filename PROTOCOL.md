# Mote wire protocol

One TCP connection per session, port 7878 by default. Every message, in both directions, is

```
type u8 | length u32 big-endian | payload
```

Numbers in payloads are big-endian. A host closes a connection that sends a payload over 65536 bytes.

## Client to host

| Type | Name | Payload |
| --- | --- | --- |
| 1 | hello | PIN, UTF-8. Must be the first message, within 5 seconds. |
| 2 | pointer | action u8 (0 move, 1 down, 2 up), button u8 (0 left, 1 right, 2 middle), x f32, y f32. Position is 0..1 across the captured display. |
| 3 | scroll | dx f32, dy f32 in wheel notches, with Android's axis signs (positive dy scrolls up, positive dx right). |
| 4 | key | down u8, Android `KeyEvent` keycode i32. |
| 5 | text | UTF-8 text to type as is, at most 4096 bytes. A newline is the Return key. |
| 6 | clipSet | UTF-8 text that becomes the host clipboard. Ignored unless clipboard is enabled. |
| 7 | clipEnable | u8, 1 to receive the host clipboard and allow clipSet. Off by default. |

## Host to client

| Type | Name | Payload |
| --- | --- | --- |
| 16 | frame | One JPEG of the whole display. |
| 17 | ok | Empty. The PIN was accepted. |
| 18 | denied | Empty. Sent one second after a wrong PIN, then the host closes. |
| 19 | clip | UTF-8 host clipboard, sent whenever it changes, and on enable when the host knows it. The GNOME host only learns of a clipboard that changes during the session. |

## Host rules

- Nothing but hello is read before the PIN is accepted. Ten wrong PINs refuse every hello until the host restarts.
- Capture runs only while a client is connected. A new client gets the latest frame at once, since frames may only arrive when the screen changes.
- A host sends each client the newest frame and drops the ones it could not send in time.
- When a client disconnects, the host releases every button and key that is still down.
- A host does not send back a clipboard it was just given.
- A host whose capture stops or cannot start closes its clients, and sends TCP keepalives so a vanished client is dropped.
