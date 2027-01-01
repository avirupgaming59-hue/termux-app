# Command-Aware Storage Swap

## Intended lifecycle

1. At the end of a completed interactive command, the Bash/Zsh prompt hook runs an SD-store sweep. There is no seven-day age test and no arbitrary 512 MiB / 30,000-file cap.
2. The command index maps command names to their cold-storage bundle.
3. The sweep archives eligible executable entry points to `$WORKSPACE/Termux-Command-Store`, verifies each archive, records its SHA-256 digest in the internal Termux prefix, and only then removes the internal copy.
4. When a later command lookup fails because its entry point is cold, Bash's `command_not_found_handle` or Zsh's `command_not_found_handler` asks the manager to verify and restore the bundle before retrying the requested command.
5. Before removing a file, the manager checks same-UID processes' executable, cwd, open descriptors and (for Node package bundles) command lines. A live reference keeps the bundle hot.

## Supported bundle types in this first implementation

- Termux apt/dpkg-owned ELF executables in `$PREFIX/bin`.
- Standalone ELF executables in the usual Termux user command directories: `$PREFIX/bin`, ``$HOME/bin`, `$HOME/.local/bin`, `$HOME/.cargo/bin`, `$HOME/go/bin`, and `$HOME/.bun/bin`.
- Global npm/Bun command symlinks whose targets resolve inside `$PREFIX/lib/node_modules` or `$HOME/.bun/install/global/node_modules`; the containing package directory is archived as one bundle.

The command index remains on the SD card so cold commands can still be identified. Archive digests remain in the internal private prefix, so an altered archive is rejected instead of extracted.

## Intentionally retained internally

- Shared libraries under `$PREFIX/lib`, shell runtimes and package-manager / archive / checksum tools.
- dpkg status and package metadata under `$PREFIX/var/lib/dpkg`.
- Configuration under `$PREFIX/etc`, user data under `$HOME`, Termux sessions and credentials.
- Scripts with shebangs, files outside supported command roots, and any binary or package directory referenced by a live process.

This is designed for an unrooted Android 11 Termux installation. The SD card is a data archive, not an executable filesystem; commands are copied back to the app-private executable prefix before they run. The engine does not mount SD storage, create symlinks on it, or require root.

## Operational notes

- The manager is invoked synchronously before the next prompt is drawn, so the user does not race a background mover while entering the next command. A large archive can make the next prompt take longer.
- If the SD card is unavailable, archive verification fails, internal free space is insufficient, or a process is still using a file, the source stays in place.
- Package managers, core shell utilities, script interpreters, and common runtime packages are pinned. apt/dpkg updates are reconciled by rescanning command paths at the next prompt.
- This initial implementation intentionally does not relocate arbitrary project directories, pip site-packages, arbitrary Git clones (including a manually run DarkFly checkout), Termux's shared libraries, or the entire `$PREFIX`. Those do not have a reliable package-to-command ownership mapping and require dedicated adapters; moving them blindly can break unrelated installed tools or destroy live state.
- The absence of a size cap does not create extra physical space: if the SD card fills or the internal prefix cannot hold a restored bundle, migration/restoration fails closed and leaves the verified archive/source untouched.
