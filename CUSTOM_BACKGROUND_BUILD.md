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
