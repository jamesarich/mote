# XRDesk

View and control a Mac from an Android headset or tablet over the LAN.

- `host/` is a menu-bar Mac app: ScreenCaptureKit frames of the main display as JPEG over one TCP socket, input injected with `CGEvent`.
- `app/` is a plain Android app with no dependencies, shown as a 2D panel on Android XR.

## Host

```sh
host/build.sh
open host/build/XRDesk.app
```

Grant XRDesk both Screen Recording and Accessibility in System Settings → Privacy & Security, then quit and reopen it. The menu shows the address and PIN. Capture runs only while a client is connected. The log is `~/Library/Logs/xrdesk.log`.

## Client

```sh
./kotlin build
adb install -r -g build/tasks/_app_buildAndroidDebug/gradle-project-debug.apk
adb shell am start -n dev.xrdesk.client/.MainActivity -e host <mac-ip> -e pin <pin>
```

The `host` and `pin` extras are saved, so later launches connect on their own. Without them the app asks for both.

## Limits

- The stream is not encrypted and the PIN is the only check: use it on a network you trust. Ten wrong PINs lock connections until the host restarts.
- The Keyboard button raises the on-screen keyboard; it types text, so shortcuts need a hardware keyboard.
- Menu in the panel's corner holds the Mouse, Keys and Clipboard toggles. Clipboard sync is text only, both ways, and crosses the network unencrypted; entries a password manager marks concealed are not sent.
- Main display only, JPEG at up to 1920 px wide and 30 fps.

The wire format is at the top of `host/main.swift`.
