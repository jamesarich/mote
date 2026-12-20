<p align="center"><img src="brand/mote.svg" width="96" alt="Mote"></p>
<p align="center">
  <a href="https://github.com/jamesarich/mote/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/jamesarich/mote/ci.yml?branch=main&label=build&labelColor=101826" alt="Build status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-FFB347?labelColor=101826" alt="License: GPL-3.0"></a>
  <img src="https://img.shields.io/badge/hosts-macOS%20%7C%20Linux%20%7C%20Windows-E8ECF4?labelColor=101826" alt="Hosts: macOS, Linux, Windows">
  <img src="https://img.shields.io/badge/clients-Android%20XR%20%7C%20desktop%20%7C%20iOS-E8ECF4?labelColor=101826" alt="Clients: Android XR, desktop, iOS">
  <a href="PROTOCOL.md"><img src="https://img.shields.io/badge/channel-TLS%201.3-E8ECF4?labelColor=101826" alt="Channel: TLS 1.3"></a>
</p>

# Mote

**Your computers, on any screen.** A small remote desktop for your own network: start a host on a computer, open it from a headset, tablet, phone or another computer. Each host gets its own panel or window, so several sit side by side.

## 1. Start a host

Each host shows a 10-digit pairing code, and announces itself on the network so clients can find it.

| Computer | Command |
| --- | --- |
| Mac | `host-mac/build.sh && open host-mac/build/Mote.app` |
| Linux, GNOME on Wayland | `host-linux/install.sh` |
| Windows, Linux on X11 | `./kotlin run -m hostApp` |

- **Mac:** allow Screen Recording, Accessibility and Local Network when asked, then reopen Mote. The address and pairing code are in its menu-bar item, which also says if a permission is missing. `Mote.app/Contents/MacOS/mote pin` prints them. Mote does not start at login; open it again after a restart.
- **GNOME:** installs a user service that starts with your session. `host-linux/mote.py pin` prints the address and pairing code again. It is found on the network when Avahi is running.
- **Windows, X11:** prints the address and pairing code when it starts; `./kotlin run -m hostApp -- pin` prints them again.

## 2. Open a client

| Device | Command |
| --- | --- |
| Android, Android XR | `./kotlin build -m androidApp`, then `adb install -g build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk` |
| Mac, Linux, Windows | `./kotlin run -m desktopApp` |
| iPhone, iPad | `./kotlin build -m iosApp` on a Mac (builds; not yet run on a device) |

Hosts on the same network appear under **On this network**: choose one and enter its pairing code. If a host is not listed, choose **Add host** and enter its address too. The code is typed once; the client remembers the host after that.

To skip the form, the desktop client takes `-- --host <ip> --code <pairing code> --name <name>`, and a debug Android build takes `adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e code <pairing code> -e name <name>`.

## In a session

The button at the top opens the toolbar:

- **Mouse** and **Keyboard input** stop that input from reaching the host.
- **Clipboard sync** copies text and images both ways: text up to 1 MB, images up to 8 MB. A GIF keeps its animation when the app it was copied from put the whole GIF on the clipboard. Copied files are not synced.
- **On-screen keyboard** (Android, iOS) types text. Shortcuts need a hardware keyboard.
- **Switch display** appears when the host has more than one.
- **Stats** shows the codec, the display size, frames and megabits per second, keyframes, the round trip to the host, how old each picture is when it arrives, the TLS version and cipher, and the host's address and key.

A panel that loses its host says why and offers Reconnect. After a refused pairing code it waits for you to correct the code in the host list.

## Limits

- Android 14 or later.
- Hosts are found by mDNS, so only on the same network segment, and over IPv4. Others are added by address.
- A host that has refused ten codes refuses every code until it restarts. A code mistyped in its last 4 digits never reaches the host.
- Video is H.264 or HEVC when both ends have it, JPEG otherwise. The Mac host encodes both, the GNOME host encodes what its GStreamer has, and the JVM host sends JPEG. Android decodes both; the desktop and iOS clients take JPEG.
- A host captures only while a client is connected, one display at a time.
- The Mac host skips clipboard entries a password manager marks concealed. The other hosts do not.

## Security

- Every connection is TLS 1.3 with a key the host makes for itself on first start. All three hosts accept the hybrid post-quantum key exchange X25519MLKEM768, measured with an OpenSSL 4 client. A client uses it when its platform's TLS offers it, and X25519 otherwise.
- The pairing code is the host's PIN plus 4 digits tied to its key. A client checks those digits before it sends anything, so another computer answering at that address gets nothing. After pairing the client only talks to that key.
- Someone on your network who answers in the host's place during the first pairing has a 1 in 10,000 chance of guessing the 4 digits. The client then says the code is not for that host.
- A host that is reinstalled gets a new key and a new pairing code; clients refuse it until you enter the new code.
- The host's key is a file only your user can read: `~/Library/Application Support/Mote/identity.p12` on a Mac, `~/.config/mote/` on Linux, `%APPDATA%\mote\` on Windows. Delete it to get a new key and pairing code.
- A host's name and address on the network are a hint, not proof: only the pairing code decides which computer a client talks to.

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

Built with the [Kotlin Toolchain](https://kotlin-toolchain.org): `./kotlin build`, `./kotlin test`. CI builds every target, runs the tests and fails on any build warning.

Preview the docs site with `uvx --with-requirements .github/docs-requirements.txt zensical serve`.

## License

[GPL-3.0](LICENSE).
