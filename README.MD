# CrossSync

**Your devices, in step.** CrossSync brings clipboard history and Android notifications to your Mac over a local network, without a cloud clipboard service.

CrossSync is open source and actively developed. Features and platform support may change as the project evolves.

![Native CrossSync clipboard history with sample content](landing/src/jsMain/resources/public/assets/screenshots/clipboard-dark.png)

## What it does

- **Clipboard history:** keep copied text, formatted text, images and files in local history, and organize entries with categories.
- **Clipboard sync:** share text and formatted text between Android and macOS over your local network.
- **Android notifications on Mac:** view notifications, configure content visibility, and use supported actions, dismissals and inline replies.
- **File transfer:** send files between Android and Mac and review transfer history.
- **Screen sharing:** view the Android screen on your Mac, with optional session control when the required permissions are enabled.
- **QR pairing:** connect Android to the desktop app on the same local network.
- **Quick access:** open clipboard history with `⌘ Shift V` in the Compose desktop app.
- **Personal controls:** configure history cleanup, excluded applications, notification synchronization and previews.

Availability can differ between the Compose desktop and native macOS apps. Windows and Linux support and public release artifacts remain works in progress.

## Get started

CrossSync currently targets Android and macOS. To build it locally, you need JDK 21, the Android SDK, and macOS for the desktop targets. Configure the Android SDK in `local.properties`.

```bash
# Run the Compose desktop app
./gradlew :desktopApp:run

# Build the Android debug APK
./gradlew :androidApp:assembleDebug
```

The Android APK is written under `androidApp/build/outputs/`. Use `./gradlew :androidApp:installDebug` to install it on a connected device. To package the Compose desktop app as a DMG, run `./gradlew :desktopApp:packageDmg`.

The native SwiftUI app supports macOS 26+ on Apple Silicon. See [macosApp/README.md](macosApp/README.md) for its setup, architecture and packaging instructions.

## Project structure

| Path | Purpose |
| --- | --- |
| `androidApp` | Android application |
| `desktopApp` | Compose Desktop application |
| `macosApp` | Native SwiftUI application |
| `shared/macos` | Kotlin/Native bridge for the native app |
| `shared` | Shared feature, domain and data modules |
| `landing` | Kobweb website |
| `docs` | Project documentation and visual references |

CrossSync uses Kotlin Multiplatform, Compose Multiplatform, Ktor, Koin and Room/SQLite.

## Website

The landing page is built with Kobweb. Export the GitHub Pages site with:

```bash
./scripts/landing-pages.sh build
```

The static output is written to `landing/.kobweb/site`.

## Contributing

Issues and contributions are welcome. Explore the code and current work in the [repository](https://github.com/MaximDvinov/CrossSync).

Created by [Maxim Dvinov](https://github.com/MaximDvinov).
