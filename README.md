# Mote

View and control your computers from an Android headset or tablet, or from another computer, over the LAN. Each host opens as its own panel or window, so several can sit side by side.

- `host-mac/` is a menu-bar Mac app: ScreenCaptureKit capture, VideoToolbox H.264 and HEVC, input injected with `CGEvent`.
- `host-linux/` is a Python service for GNOME on Wayland, through Mutter's RemoteDesktop and ScreenCast D-Bus API, with GStreamer encoders.
- `hostApp/` is a JVM host for Windows and X11 desktops, on `java.awt.Robot`. `server/` holds the host rules it runs on, with tests against `PROTOCOL.md`.
- `protocol/` is the wire format as a pure-Kotlin module, with tests against `PROTOCOL.md`.
- `shared/` is the client every app uses: the Compose UI with Material 3 Expressive, the host list, the connection and the session logic, as a Kotlin Multiplatform module. Its text is in `shared/composeResources`.
- `androidApp/` is the Android app, shown as 2D panels on Android XR.
- `desktopApp/` is the same client for Mac, Linux and Windows, one window per host.
- `iosApp/` is the same client for iPhone and iPad, one session at a time.
- `PROTOCOL.md` is the wire format the hosts and the app share.

## Mac host

```sh
host-mac/build.sh
open host-mac/build/Mote.app
```

Grant Mote both Screen Recording and Accessibility in System Settings → Privacy & Security, allow it in the firewall's incoming-connections dialog, then quit and reopen it. The menu shows the address and PIN. The log is `~/Library/Logs/mote.log`.

## Linux host

```sh
host-linux/install.sh
```

This installs and starts a systemd user service and prints the address and PIN; `host-linux/mote.py pin` prints them again. It needs the system Python with GObject and GStreamer's PipeWire plugin, which a GNOME desktop already has. GNOME shows its screen-sharing indicator while a client is connected. The log is `journalctl --user -u mote`.

## Windows and X11 host

```sh
./kotlin run -m hostApp
./kotlin run -m hostApp -- pin
```

The first form serves this desktop and prints the address and PIN; the second prints them and exits. It refuses to start on a Wayland session, where the Linux host is the one to use. It sends JPEG only.

## Android client

```sh
./kotlin build
adb install -r -g build/tasks/_androidApp_buildAndroidDebug/gradle-project-debug.apk
adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e pin <pin> -e name <name>
```

The launcher is the host list: add a host by name, address and PIN, then tap it to open its panel. A host can be edited, and removed with an undo. In a debug build the `am start` extras save a host and open it without typing in the headset.

In a session, the button at the top opens a toolbar with:

- Mouse and Keyboard input, which stop pointer or keyboard input from reaching the host.
- Clipboard sync, which syncs text both ways. A host's clipboard reaches the headset when it changes, and the headset's reaches a host when that host's panel has focus. Text over 60 kB is not sent.
- On-screen keyboard, which types text, so shortcuts need a hardware keyboard.

A panel that loses its host says why and offers Reconnect. After a refused PIN it waits for the PIN to be corrected in the host list instead of trying again.

## Desktop client

```sh
./kotlin run -m desktopApp
./kotlin run -m desktopApp -- --host <ip> --pin <pin> --name <name>
```

The second form saves a host and opens it. Hosts and toggles are kept in the user's Java preferences. There is no on-screen keyboard button; the computer's own keyboard types into the host.

## Limits

- The stream and the clipboard are not encrypted and the PIN is the only check: use it on a network you trust. Ten wrong PINs lock connections until the host restarts.
- Capture runs only while a client is connected, and covers one display at a time. A host with several displays lists them, and the toolbar gains a display picker.
- Video is H.264 or HEVC when both ends have it, JPEG otherwise. The Mac host encodes both; the Linux host encodes what its GStreamer install has an encoder for. Android decodes both; the desktop and iOS clients and the JVM host use JPEG.
- With H.264 or HEVC from the Mac host the pointer is sent beside the video and drawn by the client.
- The Mac host does not send clipboard entries a password manager marks concealed. The Linux host has no such filter.
