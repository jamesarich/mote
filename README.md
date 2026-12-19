<p align="center"><img src="brand/mote.svg" width="96" alt="Mote"></p>

# Mote

**Your computers, on any screen.** A small remote desktop for your own network: start a host on a computer, open it from a headset, tablet, phone or another computer. Each host gets its own panel or window, so several sit side by side.

## 1. Start a host

Each host prints its address and a 6-digit PIN.

| Computer | Command |
| --- | --- |
| Mac | `host-mac/build.sh && open host-mac/build/Mote.app` |
| Linux, GNOME on Wayland | `host-linux/install.sh` |
| Windows, Linux on X11 | `./kotlin run -m hostApp` |

- **Mac:** allow Screen Recording and Accessibility when asked, then reopen Mote. The address and PIN are in its menu-bar item, which also says if a permission is missing.
- **GNOME:** installs a user service that starts with your session. `host-linux/mote.py pin` prints the address and PIN again.

## 2. Open a client

| Device | Command |
| --- | --- |
| Android, Android XR | `./kotlin build -m androidApp`, then `adb install -g build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk` |
| Mac, Linux, Windows | `./kotlin run -m desktopApp` |
| iPhone, iPad | `./kotlin build -m iosApp` (builds; not yet run on a device) |

Choose **Add host**, enter a name, the address and the PIN, then open it.

To skip the form, the desktop client takes `-- --host <ip> --pin <pin> --name <name>`, and a debug Android build takes `adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e pin <pin> -e name <name>`.

## In a session

The button at the top opens the toolbar:

- **Mouse** and **Keyboard input** stop that input from reaching the host.
- **Clipboard sync** copies text both ways, up to 60 kB.
- **On-screen keyboard** (Android, iOS) types text. Shortcuts need a hardware keyboard.
- **Switch display** appears when the host has more than one.

A panel that loses its host says why and offers Reconnect. After a refused PIN it waits for you to correct the PIN in the host list.

## Limits

- Nothing is encrypted and the PIN is the only check. Use it on a network you trust. Ten wrong PINs lock a host until it restarts.
- Video is H.264 or HEVC when both ends have it, JPEG otherwise. The Mac host encodes both, the GNOME host encodes what its GStreamer has, and the JVM host sends JPEG. Android decodes both; the desktop and iOS clients take JPEG.
- A host captures only while a client is connected, one display at a time.
- The Mac host skips clipboard entries a password manager marks concealed. The other hosts do not.

## Logs

- Mac: `~/Library/Logs/mote.log`
- GNOME: `journalctl --user -u mote`

## Layout

| Path | What it is |
| --- | --- |
| `PROTOCOL.md` | the wire format |
| `protocol/` | the wire format in Kotlin, tested against `PROTOCOL.md` |
| `shared/` | the client: UI, host list, connection and session |
| `androidApp/`, `desktopApp/`, `iosApp/` | the client apps |
| `host-mac/`, `host-linux/` | the Mac and GNOME hosts |
| `server/`, `hostApp/` | the host rules in Kotlin, and the JVM host built on them |
| `brand/` | the mark, colors and tagline |
| `docs/`, `zensical.toml` | the docs site: links to the pages above, and its theme |
| `notes/` | build rules and parked plans |

Built with the [Kotlin Toolchain](https://kotlin-toolchain.org): `./kotlin build`, `./kotlin test`.

Preview the docs site with `uvx --with-requirements .github/docs-requirements.txt zensical serve`.

## License

[GPL-3.0](LICENSE).
