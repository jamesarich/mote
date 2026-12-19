// Draws the mark in brand/mote.svg as a 1024 px PNG: `swift icon.swift out.png`. `--bleed` fills the square, as iOS wants.
import AppKit

func color(_ hex: Int) -> NSColor {
    NSColor(srgbRed: CGFloat(hex >> 16 & 0xff) / 255, green: CGFloat(hex >> 8 & 0xff) / 255, blue: CGFloat(hex & 0xff) / 255, alpha: 1)
}

let rep = NSBitmapImageRep(
    bitmapDataPlanes: nil, pixelsWide: 1024, pixelsHigh: 1024, bitsPerSample: 8, samplesPerPixel: 4,
    hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)

color(0x101826).setFill()
if CommandLine.arguments.contains("--bleed") {
    NSRect(x: 0, y: 0, width: 1024, height: 1024).fill()
} else {
    NSBezierPath(roundedRect: NSRect(x: 100, y: 100, width: 824, height: 824), xRadius: 185, yRadius: 185).fill()
}

let screen = NSBezierPath(roundedRect: NSRect(x: 262, y: 342, width: 500, height: 340), xRadius: 56, yRadius: 56)
screen.lineWidth = 34
color(0xE8ECF4).setStroke()
screen.stroke()

color(0xFFB347).setFill()
NSBezierPath(ovalIn: NSRect(x: 450, y: 450, width: 124, height: 124)).fill()

NSGraphicsContext.current?.flushGraphics()
try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
