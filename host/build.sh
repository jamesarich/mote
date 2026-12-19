#!/bin/sh
# Builds build/XRDesk.app. Signing with a stable identity keeps the Screen Recording
# and Accessibility grants across rebuilds; XRDESK_SIGN_ID overrides the first one found.
set -eu
cd "$(dirname "$0")"
app=build/XRDesk.app
mkdir -p "$app/Contents/MacOS"
xcrun swiftc -O -swift-version 5 -o "$app/Contents/MacOS/xrdesk" main.swift
cp Info.plist "$app/Contents/Info.plist"
id=${XRDESK_SIGN_ID:-$(security find-identity -v -p codesigning | awk '/^ *[0-9]+\)/ { print $2; exit }')}
codesign --force --sign "${id:--}" "$app"
echo "built $PWD/$app"
