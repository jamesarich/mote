#!/bin/sh
# Installs and starts the Mote host as a systemd user service tied to the graphical session.
set -eu
here=$(cd "$(dirname "$0")" && pwd)

if ! /usr/bin/python3 -c 'import gi; gi.require_version("Gst", "1.0"); from gi.repository import Gst; Gst.init(None); raise SystemExit(0 if Gst.ElementFactory.find("pipewiresrc") else 1)' 2>/dev/null; then
    echo "Mote needs the system Python's GObject bindings and GStreamer's PipeWire plugin." >&2
    echo "  Debian, Ubuntu: sudo apt install python3-gi gir1.2-gstreamer-1.0 gstreamer1.0-pipewire gstreamer1.0-plugins-good" >&2
    echo "  Fedora:         sudo dnf install python3-gobject gstreamer1-plugins-good pipewire-gstreamer" >&2
    exit 1
fi
if ! command -v openssl >/dev/null; then
    echo "Mote needs the openssl command to make its key: sudo apt install openssl (Fedora: sudo dnf install openssl)" >&2
    exit 1
fi
if ! busctl --user status org.gnome.Mutter.RemoteDesktop >/dev/null 2>&1; then
    echo "This host needs a running GNOME session. On X11 or Windows, run: ./kotlin run -m hostApp" >&2
    exit 1
fi

unit=${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/mote.service
mkdir -p "$(dirname "$unit")"
cat > "$unit" <<UNIT
[Unit]
Description=Mote host: your computers, on any screen
After=graphical-session.target
PartOf=graphical-session.target

[Service]
ExecStart=/usr/bin/python3 $here/mote.py
Restart=on-failure

[Install]
WantedBy=graphical-session.target
UNIT
systemctl --user daemon-reload
systemctl --user enable mote.service
systemctl --user restart mote.service
sleep 1
journalctl --user -u mote -n 20 -o cat | grep '^video:' | tail -1 || true
echo "Mote is running. Add it in a client with:"
/usr/bin/python3 "$here/mote.py" pin
echo "Remove it with: systemctl --user disable --now mote"
