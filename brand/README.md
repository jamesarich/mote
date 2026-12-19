# Brand

**Mote.** Your computers, on any screen.

`mote.svg` is the mark: a screen with a mote of light in it. Every other copy is drawn from the same shapes.

| Token | Value | Use |
| --- | --- | --- |
| Navy | `#101826` | icon ground, dark surfaces |
| Amber | `#FFB347` | the mote, primary color in dark theme |
| Mist | `#E8ECF4` | the screen outline |

| Copy | File |
| --- | --- |
| Android launcher | `androidApp/res/drawable/ic_launcher_foreground.xml` |
| Desktop window icon | `shared/composeResources/drawable/mote_mark.xml` |
| Mac app icon, iOS app icon | drawn by `host-mac/icon.swift` (`--bleed` for iOS) |
| Mac menu bar | `menuIcon()` in `host-mac/main.swift` |

The full color scheme is in `shared/src/Theme.kt`. In-app icons are the 24 dp outlines in `shared/src/Icons.kt`: 2 dp round strokes, no fills.
