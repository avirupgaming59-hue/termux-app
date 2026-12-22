# Production security status

Review scope: repository configuration and Android manifest on the `production-hardening` branch. This is a static review and build-hardening pass, not a penetration test or a guarantee that the app has no vulnerabilities.

## Current platform configuration

- `compileSdkVersion=36`
- `targetSdkVersion=36`
- `minSdkVersion=21`
- AGP 8.13.2, Gradle wrapper 9.2.1, JDK 21 in CI.
- Android API 36 is retained as the target. The minimum SDK is not raised, to preserve compatibility with older supported Android versions.

## Hardening applied in this branch

- Release builds already have R8 minification enabled. Removed the project rule `-dontobfuscate`, which explicitly disabled identifier obfuscation; the release pipeline now tests the R8 release variant.
- Added a least-privilege production workflow: read-only repository permissions, checkout with persisted credentials disabled, signed Temurin JDK verification, unit tests, Android lint, release build, APK archive/ZIP alignment checks, min/target SDK checks, and SHA-256 output.
- Added a private vulnerability reporting policy.
- The repository already has weekly Dependabot monitoring for Gradle and GitHub Actions dependencies.

## Android manifest review

- Application backup is disabled with `android:allowBackup="false"`.
- Internal receivers and the main terminal service are explicitly non-exported.
- The external command service is protected by the app's `RUN_COMMAND` permission.
- The document provider is protected by Android's `MANAGE_DOCUMENTS` permission; the file provider is protected by the app's `RUN_COMMAND` permission.
- Several powerful permissions are declared because Termux is a general-purpose terminal and supports storage, overlays, package installation, boot, usage access, and related workflows. They were not removed blindly because doing so can break advertised terminal features. Their Play Console eligibility and user-grant flows require a separate policy review.
- The legacy shared UID remains for Termux companion-plugin compatibility. It is deprecated by Android and cannot safely be removed without a coordinated migration of all companion apps and their signing identity.
- The app is a user-controlled terminal. A blanket cleartext-network restriction or removal of broad filesystem access can break legitimate command-line networking/storage workflows; these have not been changed without a feature-specific design.

## Release and signing status

- The production build-validation workflow intentionally emits an **unsigned release APK**. It checks the source artifact, but does not hold a production signing key.
- A separate explicit GitHub Actions workflow now exists to sign that validated APK with **APK Signature Schemes v1, v2 and v3**, verify all three schemes and ZIP alignment, and publish a signed release.
- The signing workflow reads a persistent maintainer-owned keystore only from GitHub Actions Secrets. It deletes the temporary runner copy after signing and does not upload the keystore.
- **The signing workflow is not yet configured or completed.** The initial preflight identified missing signing secrets and release authorization. No signed production release has been created by that workflow yet.
- See [GitHub Actions signing setup](GITHUB_ACTIONS_SIGNING_SETUP.md) for the one-time secret configuration steps. Do not use a temporary CI-generated key or a public debug/test certificate.

## Not yet certified

- No physical-device runtime test has been performed on Android 11 or newer.
- No independent penetration test or Play Console policy review has been performed.
- Declared special permissions and exported public entry points still need a product-level review before any Play Store submission.
- A clean build and static checks do not establish that there are zero security vulnerabilities.
