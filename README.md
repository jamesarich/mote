# Mote

View and control your computers from an Android headset or tablet over the LAN. Each host opens as its own panel, so several can sit side by side.

- `host-mac/` is a menu-bar Mac app: ScreenCaptureKit frames of the main display, input injected with `CGEvent`.
- `host-linux/` is a Python service for GNOME on Wayland, through Mutter's RemoteDesktop and ScreenCast D-Bus API.
- `app/` is an Android app in Jetpack Compose with Material 3 Expressive, shown as 2D panels on Android XR.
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

## Client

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

## Limits

- The stream and the clipboard are not encrypted and the PIN is the only check: use it on a network you trust. Ten wrong PINs lock connections until the host restarts.
- Capture runs only while a client is connected, and covers one display: the main one on a Mac, the primary monitor on GNOME.
- Frames are JPEG at up to 1920 px wide and 30 fps.
- The Mac host does not send clipboard entries a password manager marks concealed. The Linux host has no such filter.
