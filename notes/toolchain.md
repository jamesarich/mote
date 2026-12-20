# Build rules

Build with `./kotlin` (Kotlin Toolchain), never Gradle.

## Versions

- The wrapper version is in `kotlin`; `./kotlin update` moves it, `--dev` to a development build.
- Kotlin and Compose are in `common.module-template.yaml`, which every module applies. Libraries are in `libs.versions.toml`.
- `compose` and `compose-material3` move together, and the template's Compose version must match the catalog's.

## Modules

- Common code is `src/`, platform code `src@jvm/`, `src@android/`, `src@ios/`, tests `test/`.
- `shared` has an alias `skia: [jvm, iosArm64, iosSimulatorArm64]` for code desktop and iOS share, in `src@skia/`, and `jsse: [jvm, android]` for the TLS transport, in `src@jsse/`.
- A new module goes in `project.yaml`.
- `iosApp/module.xcodeproj` is generated once; delete it to regenerate.
- Common code in `shared` uses `Dispatchers.Default`. `Dispatchers.IO` is not visible to it on iOS.
- TLS is the platform's: JSSE on JVM and Android, Network.framework on iOS and the Mac host, `ssl` in the GNOME host. Ktor's TLS has no TLS 1.3, no JVM server and no Native support.
- A blocking socket call in a coroutine ends only when its socket is closed, so each has a child coroutine that closes the socket on cancellation.

## Compose

- Text is in `shared/composeResources/values/strings.xml`, read with `stringResource(Res.string.x)`. Drawables beside it are Android vector XML, which every platform loads.
- Text fields use the state-based overloads (`rememberTextFieldState`).
- On desktop, read the AWT event behind a key event with `awtEventOrNull`.

## Checks

- A build has no warnings. Fix a new one in code.
- Coroutine tests use `runTest(timeout = ...)`.
- New tests take expected bytes and rules from `PROTOCOL.md`.
