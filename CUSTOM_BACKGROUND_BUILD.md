# Custom terminal background build

This fork adds the image recovered from the original user-provided archive as a terminal-view wallpaper. The binary WEBP is stored as ten text-only Base64 fragments under `build-support/termux-background/`; the Gradle task reconstructs it into `terminal-view/src/main/assets/termux_background.webp` before Android pre-build. Both CI and Gradle verify the expected SHA-256 before packaging.

## Rendering behavior

- The image is center-cropped to fill the terminal view without stretching.
- A translucent black overlay is drawn above the image to preserve text contrast.
- Default terminal cells remain transparent to the view background.
- Explicit ANSI/background colors, reverse video, cursor, selection, and terminal bitmap rendering continue through the existing renderer.
- If the image asset cannot be loaded, the terminal falls back to black.

## Build

The `.github/workflows/custom-background-arm64.yml` workflow runs unit tests, builds the Android 7+ package variant, verifies the ARM64 APK signature with `apksigner`, and uploads the ARM64 debug APK plus a SHA-256 checksum. It is triggered by commits to the `custom-background-arm64` branch or manually with `workflow_dispatch`.

## Signing note

The CI output is a debug APK signed with the repository's existing test/debug key. It is **not** a private production signature. Do not treat the public test key as a secure personal signing identity. For a private signature, download the APK and sign it with a private keystore controlled by the device owner (for example, with MT Manager). Never commit a private keystore or its password to this repository.

## Security scope

The workflow limits GitHub token permissions to repository contents read-only, disables persisted checkout credentials, does not expose secrets, runs unit tests, verifies APK signing, and records a SHA-256 checksum. This is a build-hardening baseline, not proof that the entire upstream application is vulnerability-free or that every runtime path has been device-tested.


## Transparent bottom terminal toolbar

The terminal toolbar ViewPager and Extra Keys container use transparent backgrounds. Individual key press feedback and active-key colors remain unchanged.

## Removable SD-card data folder

After installing this build, run `termux-setup-storage` once and grant the requested storage permission. When Android reports a mounted removable SD card through `getExternalFilesDirs()`, Termux creates:

```
~/storage/sdcard/
  Projects/
  Downloads/
  Backups/
  Shared/
```

This is the app-specific Termux data area on the SD card. It is available to the Termux shell without root. The existing `~/storage/external-0`, `external-1`, etc. links are retained.

**Important Android limits:** this is not the full SD-card root. Android restricts direct access to arbitrary SD-card folders for shell processes. The SD-card shared filesystem also does not support normal Linux executable and symlink behavior, so keep `$PREFIX`, packages, executables, and the main private `$HOME` on internal app storage. Use `~/storage/sdcard` for portable data such as projects, downloads, backups, and shared files. Android deletes app-specific external files when the app is uninstalled, and the link is unavailable while the card is unmounted. Back up important data before uninstalling or formatting the card.


## Non-destructive storage setup

Storage setup creates the `~/storage` folder when needed and adds links only where the destination path is unused. It does not clear the folder, delete existing files, replace an existing link, or overwrite a user-created directory. If a destination name is already occupied, it is preserved and the setup logs that the link was skipped.


## Current Android target and compatibility

- The application keeps `minSdkVersion=21`; Android 11/API 30 remains above the minimum supported API.
- The application targets Android 16/API 36 and compiles against SDK 36. This addresses the current Google Play target-API baseline for new submissions and updates, but does not guarantee Play Console approval or remove every Play Protect warning by itself.
- Android 13+ may ask once for notification permission. If declined, terminal sessions can still run, but notifications may be hidden from the notification drawer until enabled from Android App Settings.
- Android 14+ foreground services declare the `specialUse` type because they keep user-started terminal sessions and commands alive. Internal activity broadcasts are registered as not exported; package-change system broadcasts explicitly declare their exposure.
- Notification PendingIntents use immutable flags on Android 6+.
- CI runs unit tests, Android Lint, checks the packaged minimum/target SDK, verifies the ARM64 APK signature, and records its SHA-256.

## Security and release-signing limits

The workflow artifact is a debug APK signed with the repository's public test key. It is suitable for build verification/testing but is not a private release identity. A production signature must be made with a private keystore kept off the repository. Android Lint and build checks are not a complete penetration test or device-level security certification; the final build still needs real-device testing, particularly notification/service behavior and removable-SD-card read/write behavior.
