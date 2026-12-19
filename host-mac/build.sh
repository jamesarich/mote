#!/bin/sh
# Builds build/Mote.app. Signing with a stable identity keeps the Screen Recording
# and Accessibility grants across rebuilds; MOTE_SIGN_ID overrides the first one found.
set -eu
cd "$(dirname "$0")"
app=build/Mote.app
mkdir -p "$app/Contents/MacOS"
xcrun swiftc -O -swift-version 5 -o "$app/Contents/MacOS/mote" main.swift
cp Info.plist "$app/Contents/Info.plist"
id=${MOTE_SIGN_ID:-$(security find-identity -v -p codesigning | awk '/^ *[0-9]+\)/ { print $2; exit }')}
codesign --force --sign "${id:--}" "$app"
echo "built $PWD/$app"
