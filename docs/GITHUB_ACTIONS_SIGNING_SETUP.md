# GitHub Actions production APK signing setup

This repository's `production-hardening` release workflow signs the already-validated ARM64 APK with Android APK Signature Schemes **v1, v2 and v3**, verifies all three, and publishes the signed APK plus checksums.

The private keystore is read only from GitHub Actions Secrets. It is never committed, printed, uploaded as an artifact, or included in the release.

## One-time setup

### 1. Create a permanent keystore

Create a new private keystore in MT Manager (or another trusted Android keystore manager). Use a unique password and record the exact key alias, keystore password and key password.

- Do not use a debug/test certificate or the public Android test key.
- Keep the original keystore file and a secure backup.
- Do not send the keystore or any password to anyone.
- Reuse this exact keystore and alias for every future update of this fork. Losing or replacing it changes the signing identity.

### 2. Base64-encode the keystore on the device

Copy the keystore to a private location that is not inside the Git repository. In the Flux shell, use the actual path to your keystore:

```sh
base64 -w 0 "/sdcard/OpenCodeProjects/termux-release-key.jks" > "/sdcard/OpenCodeProjects/termux-release-key.jks.b64"
```

Open the resulting `.b64` text file and copy its complete contents. The Base64 text is still a private representation of the signing key; do not post it publicly. Keep the original binary keystore as the backup.

### 3. Add repository Actions secrets

Open the repository on GitHub:

**Settings → Secrets and variables → Actions → New repository secret**

Create these four secrets exactly:

| Secret name | Value |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | Complete Base64 text from step 2 |
| `SIGNING_STORE_PASSWORD` | Keystore password |
| `SIGNING_KEY_ALIAS` | Exact alias created in MT Manager |
| `SIGNING_KEY_PASSWORD` | Password for that alias |

Do not put these values in repository files, commits, issues, workflow logs, or chat messages.

### 4. Add release permission

The previous release attempt was rejected by GitHub with HTTP 403. The workflow therefore requires a separate release authorization credential.

Recommended simple setup: create a fine-grained personal access token limited to **only this repository**, with **Contents: Read and write** permission. Save it as the repository Actions secret:

`RELEASE_TOKEN`

The token is used only to create the GitHub Release and upload its assets. The workflow's built-in token is used for read-only download of the already-validated Actions artifact.

Alternatively, configure a GitHub App installation for this repository with Contents: Read and write, then set the `ALL_PERMISSION_APP_ID` repository variable and `ALL_PERMISSION_APP_PRIVATE_KEY` Actions secret. The workflow prefers this App token when configured.

### 5. Run the signing and release workflow

After all required secrets are saved:

1. Open **Actions → Sign and publish validated Termux production release**.
2. Select **Run workflow**.
3. Choose branch `production-hardening`.
4. Start the workflow and check that every step succeeds.

It downloads the previously validated run #17 artifact, verifies its original SHA-256, signs it with v1/v2/v3, verifies all schemes and ZIP alignment, creates a new SHA-256 file, and publishes release tag `v0.118.3-production.2`.

This signing workflow does not rebuild the Android app; it reuses the already validated APK.

## Installation compatibility

Android only accepts an update when the signing certificate matches the installed app. A newly created keystore will not update an existing Termux APK that was signed with a different certificate. Back up Termux data before uninstalling any incompatible existing build.

## What CI does not prove

A successful workflow verifies the build artifact, signature schemes, checksum and alignment. It does not replace physical-device runtime testing or an independent security assessment.
