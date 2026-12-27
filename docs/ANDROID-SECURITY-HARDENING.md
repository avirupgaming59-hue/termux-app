# Termux Android security hardening

## Runtime compatibility

- Minimum Android version remains API 21.
- The current target SDK remains API 28. Termux relies on legacy execution, terminal-session and file-access behavior. Raising the target SDK to a current API level is a separate compatibility migration that requires service, storage, background-execution and plugin testing; it is not safe to change as a one-line security tweak.
- Android 17 is API 37. Android 18 preview builds are not used as production dependencies.

## Protections implemented

- Cleartext HTTP is explicitly disabled for the Android app process through the manifest and Network Security Configuration.
- Android 17+ receives an ECH-enabled network security configuration. ECH works only when the networking library and remote server support it. The current font downloader uses HttpURLConnection, so this configuration is opportunistic and must not be interpreted as proof that the downloader negotiates ECH.
- Android Advanced Protection Mode is queried on API 36+ using the official permission and system service. When enabled, only official Nerd Font release archives with a SHA-256 digest are selectable and installable. Google Fonts and developer font downloads are hidden in that mode.
- Google Fonts and Developer Fonts entries are checked against the repository and exact commit pinned in the bundled manifest, served over HTTPS, size-limited, and verified against their Git blob digest before installation.
- Font validation checks the SFNT table directory, table bounds, required metrics and naming tables, cmap/name records, glyph metrics, and TrueType/OpenType outline-table structure before replacing the current font.
- ZIP archive entry count, total expanded bytes, and individual font size are bounded. The existing font remains in place until the new font passes validation and is ready to replace it.
- Existing Android 11 compatibility and the Termux production signing identity are retained.

## Android-owned protections

USB data protection, Wi-Fi auto-reconnect restrictions, Play Protect, and other device-wide Advanced Protection features are controlled by Android. Termux does not try to bypass or replace those OS protections. It detects Advanced Protection and applies the stricter font-source policy described above.

## Signing and post-quantum migration

This release preserves the existing Termux production signing certificate and APK Signature Schemes V1/V2/V3 so it can update compatible installations on older devices.

Android 17 supports APK Signature Scheme v3.2 hybrid post-quantum signing. Enabling it safely requires new classical and ML-DSA signing keys, a verified shared signing lineage, and a retained classical fallback signer for older Android versions. The existing production keystore alone is not sufficient to enable v3.2 safely. The production signing key is not rotated and no ephemeral CI signing key is generated.

## Scope and limitations

Network Security Configuration applies to network connections made by the Android app process. It does not reconfigure or block Linux userland network connections started by shell programs; those are controlled by the user and device network stack.

Certificate pinning is not applied to GitHub because GitHub release downloads and raw font assets can be delivered through several infrastructure hosts. Instead, selected font content is validated against its pinned digest. This protects file integrity without hard-coding a fragile CDN certificate.
