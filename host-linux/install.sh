#!/bin/sh
# Installs and starts the Mote host as a systemd user service tied to the graphical session.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
unit=${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/mote.service
mkdir -p "$(dirname "$unit")"
cat > "$unit" <<EOF
[Unit]
Description=Mote remote desktop host
After=graphical-session.target
PartOf=graphical-session.target

[Service]
ExecStart=/usr/bin/python3 $here/mote.py
Restart=on-failure

[Install]
WantedBy=graphical-session.target
EOF
systemctl --user daemon-reload
systemctl --user enable --now mote.service
/usr/bin/python3 "$here/mote.py" pin
