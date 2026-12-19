#!/bin/sh
# Builds build/Mote.app. Signing with a stable identity keeps the Screen Recording
# and Accessibility grants across rebuilds; MOTE_SIGN_ID overrides the first one found.
set -eu
cd "$(dirname "$0")"
app=build/Mote.app
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
xcrun swiftc -O -swift-version 5 -o "$app/Contents/MacOS/mote" main.swift
cp Info.plist "$app/Contents/Info.plist"

if [ ! -f build/AppIcon.icns ] || [ icon.swift -nt build/AppIcon.icns ]; then
    set=build/AppIcon.iconset
    rm -rf "$set"
    mkdir -p "$set"
    xcrun swift icon.swift build/icon.png
    for size in 16 32 128 256 512; do
        sips -z "$size" "$size" build/icon.png --out "$set/icon_${size}x${size}.png" >/dev/null
        sips -z "$((size * 2))" "$((size * 2))" build/icon.png --out "$set/icon_${size}x${size}@2x.png" >/dev/null
    done
    iconutil -c icns "$set" -o build/AppIcon.icns
fi
cp build/AppIcon.icns "$app/Contents/Resources/AppIcon.icns"

id=${MOTE_SIGN_ID:-$(security find-identity -v -p codesigning | awk '/^ *[0-9]+\)/ { print $2; exit }')}
codesign --force --sign "${id:--}" "$app"
echo "built $PWD/$app"
