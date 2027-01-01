# Command-Aware Storage Swap

## Lifecycle

1. At the end of each completed interactive Bash/Zsh command, the prompt hook runs a synchronous storage sweep before showing the next prompt.
2. A command index maps command names to the relevant executable bundle.
3. The manager creates an archive on the SD card, verifies its SHA-256 digest, records the digest internally, and only then removes eligible internal executable files.
4. When a cold command is entered again, Bash/Zsh command-not-found handling restores its bundle, clears the shell's command hash, and retries the original command.
5. Before removing a file or package directory, the manager checks same-UID processes' executable paths, working directories, open descriptors and, for Node bundles, command lines. Active files are kept internal.

There is no seven-day inactivity requirement and no fixed archive-size or file-count ceiling. A scan of the command index is cached briefly to avoid running dpkg queries on every prompt; package-manager wrappers force a fresh scan after install/update/remove operations.

## Supported bundles

- Executable files owned by installed Termux apt/dpkg packages and located in `$PREFIX/bin`. The full set of executable entry points from the owning package is stored as one archive.
- Standalone executable files in `$PREFIX/bin`, `$HOME/bin`, `$HOME/.local/bin`, `$HOME/.cargo/bin`, `$HOME/go/bin` and `$HOME/.bun/bin`.
- Global npm/Bun command symlinks whose targets resolve inside `$PREFIX/lib/node_modules` or `$HOME/.bun/install/global/node_modules`. The containing module directory is archived as one bundle, provided its symlinks remain inside that module directory.

This includes global npm-installed tools such as OpenCode when installed in the supported global module layout. The SD card stores archives only; Termux restores files into internal executable paths before they run.

## Retained internally

- Shared libraries and runtime data beneath `$PREFIX/lib`, shell binaries, essential tools and package managers.
- dpkg status and package metadata under `$PREFIX/var/lib/dpkg`.
- Configuration, Termux sessions, credentials and user data under `$HOME`.
- Any executable or module directory that is referenced by a live process, contains an unsafe external symlink, or falls outside the allowlisted command locations.

Package-management commands (apt, apt-get, dpkg, pkg, npm, Bun, pip, pipx, Cargo, Go and RubyGems) restore all cold bundles before changing package state, then refresh the index after the operation. Disabling the SD workspace also restores all cold bundles first. If the card, index, checksum or archive is unavailable, deactivation is refused rather than leaving known cold commands behind.

## Boundaries

This targets unrooted Android 11 Termux. Shared-storage SD paths are used as an archive, not as an executable filesystem; no root, symlinks on SD or mount operation is required.

It does not relocate arbitrary project directories, Python site-packages, manual Git clones (including a DarkFly checkout not installed through a supported command bundle), shared libraries, or the entire `$PREFIX`. For these paths there is no reliable command-to-data ownership relation. Moving them automatically could remove user data or break unrelated commands.

There is no software-imposed size cap, but the SD card still has finite capacity. Archive creation, restore and package-manager operations fail closed on a missing card, checksum mismatch, unsafe path, active process or storage error. Cold commands require the SD card to remain available; if it is removed, reinsert it before using those commands.
