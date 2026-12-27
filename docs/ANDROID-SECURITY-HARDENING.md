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


## Additional filesystem-provider hardening (0.118.11)

- Exported file-provider paths are canonicalized before access checks. Directory boundaries use path-separator boundaries rather than raw string prefixes, preventing sibling-prefix and parent-traversal escapes.
- The external-app opt-in policy is checked for metadata queries as well as file opens.
- The Termux files and shared-storage roots are the only permitted roots for the TermuxOpen content provider. Symbolic links are resolved before root checks.
- The Storage Access Framework provider rejects document IDs outside canonical Termux home, rejects separators in new document names, and uses canonical descendant checks for child-document and search operations.
- Provider path failures are denied rather than treated as inside the permitted directory.

## Android target-SDK migration status

The app remains at target SDK 28 in this release. This is an explicit compatibility boundary, not a claim that target SDK 28 receives every newer target-gated Android security behavior. Termux launches executable Linux userland processes, maintains long-running terminal services, and exposes user-controlled storage; increasing target SDK requires a separate compatibility migration with API-level testing of process execution, background services, storage grants, plugin interoperability, file providers, notifications and boot handling.

This release adds applicable app-process network protections and provider boundary checks without claiming an API 37 target migration is complete. Android 17 target-gated mitigations, including APK Signature Scheme v3.2 hybrid post-quantum signing, require a separately validated signing-lineage and compatibility release. The existing production signing certificate is intentionally preserved for update compatibility. Termux cannot override device-wide Android protections or patch the device OS security level.


## Update identity guarantee (0.118.23)

- The Android application ID is explicitly pinned to `com.termux`; the shared-user manifest placeholder remains `com.termux`.
- Version name is `0.118.23` and version code is `136`, both greater than the previous repository release `0.118.11` / code `126`.
- The release workflow checks the built APK package name, version name, version code, min SDK and target SDK before signing, then checks the signed APK again.
- The existing production signing certificate SHA-256 is retained and verified by the signing workflow. Android only accepts an in-place APK update when package identity and signing identity are compatible with the installed app. An installation signed by a different distributor key (for example, a separate official/F-Droid/Play build) cannot be updated with this repository's key; Android will reject that signature mismatch. Back up Termux data before changing distributors.
