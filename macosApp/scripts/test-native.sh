#!/bin/bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
configuration=${CROSSSYNC_TEST_CONFIGURATION:-Debug}
variant=$(printf '%s' "$configuration" | tr '[:upper:]' '[:lower:]')
framework="$root/shared/macos/build/bin/macosArm64/${variant}Framework"
test -d "$framework/CrossSyncShared.framework"
mkdir -p "$root/macosApp/build/tests"
swiftModuleCache=${CROSSSYNC_SWIFT_MODULE_CACHE_PATH:-"$root/macosApp/build/module-cache"}
mkdir -p "$swiftModuleCache"
xcrun swiftc -module-cache-path "$swiftModuleCache" -D CROSSSYNC_NATIVE_TESTING -swift-version 6 -target arm64-apple-macos26.0 -F "$framework" -framework CrossSyncShared -framework CoreFoundation -framework Security -lc++ -lsqlite3 \
    "$root/macosApp/Sources/PlatformServices/MacDesktopServices.swift" \
    "$root/macosApp/Tests/ClipboardRevisionTests.swift" -o "$root/macosApp/build/tests/ClipboardRevisionTests"
"$root/macosApp/build/tests/ClipboardRevisionTests"
xcrun swiftc -module-cache-path "$swiftModuleCache" -D CROSSSYNC_NATIVE_TESTING -swift-version 6 -target arm64-apple-macos26.0 -F "$framework" -framework CrossSyncShared -framework AppKit -framework CoreFoundation -framework Security -lc++ -lsqlite3 \
    "$root/macosApp/Sources/PlatformServices/CryptoKitOperations.swift" \
    "$root/macosApp/Sources/PlatformServices/MacDesktopServices.swift" \
    "$root/macosApp/Sources/Notifications/BannerPlacement.swift" \
    "$root/macosApp/Sources/App/NativeListRow.swift" \
    "$root/macosApp/Sources/Notifications/NotificationsView.swift" \
    "$root/macosApp/Tests/NativeIntegrationTests.swift" -o "$root/macosApp/build/tests/NativeIntegrationTests"
"$root/macosApp/build/tests/NativeIntegrationTests"

xcrun swiftc -module-cache-path "$swiftModuleCache" -D CROSSSYNC_NATIVE_TESTING -swift-version 6 -target arm64-apple-macos26.0 -F "$framework" -framework CrossSyncShared -framework CoreFoundation -framework Security -lc++ -lsqlite3 \
    "$root/macosApp/Sources/Clipboard/ClipboardPresentation.swift" \
    "$root/macosApp/Tests/ClipboardPresentationTests.swift" -o "$root/macosApp/build/tests/ClipboardPresentationTests"
"$root/macosApp/build/tests/ClipboardPresentationTests"

xcrun swiftc -module-cache-path "$swiftModuleCache" -swift-version 6 -target arm64-apple-macos26.0 \
    "$root/macosApp/Sources/Services/IncomingFileStore.swift" \
    "$root/macosApp/Tests/IncomingFileStoreTests.swift" -o "$root/macosApp/build/tests/IncomingFileStoreTests"
"$root/macosApp/build/tests/IncomingFileStoreTests"

xcrun swiftc -module-cache-path "$swiftModuleCache" -swift-version 6 -target arm64-apple-macos26.0 \
    "$root/macosApp/Sources/Services/IncomingFileStore.swift" \
    "$root/macosApp/Tests/IncomingFileStoreTests.swift" -o "$root/macosApp/build/tests/IncomingFileStoreTests"
"$root/macosApp/build/tests/IncomingFileStoreTests"
