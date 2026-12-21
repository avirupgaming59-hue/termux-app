Check https://termux.dev/security for info on Termux security policies and how to report vulnerabilities.

## Fork release integrity

For this fork, install artifacts only after verifying the repository, branch, commit and SHA-256 checksum. Debug APKs use a test certificate and are not production releases. Keep the production signing keystore private, never commit it or include it in Actions artifacts, and reuse the same key for compatible updates and companion plugins.
