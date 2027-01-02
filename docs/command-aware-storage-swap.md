# Command-Aware Storage Swap

## Lifecycle

1. No manual swap command is required after SD workspace activation. At the end of each completed interactive Bash/Zsh command, the automatically installed Bash `PROMPT_COMMAND` or Zsh `precmd` hook runs a storage sweep before showing the next prompt. The hook also clears the relevant shell command hash after a successful sweep, so a removed executable is detected on its next invocation.
2. A command index maps command names and interpreter script paths to the relevant apt package, standalone executable, global module or eligible Git repository bundle.
3. The manager creates a tar archive on the SD card, verifies its SHA-256 digest, records the digest internally, and only then removes the eligible internal payload.
4. When a cold command is entered again, Bash/Zsh command-not-found handling restores only that command's indexed bundle, clears the shell command hash and retries the original command. Any pre-existing user command-not-found handler is preserved and called when no cold bundle can be restored. Interpreter wrappers also check the first script path passed to Python, Node, Bash, Ruby and other supported interpreters; an eligible cold Git checkout is restored before the interpreter is launched. Command lookup restores only the indexed bundle for the requested tool; package-manager wrappers separately restore all indexed bundles before package-state changes, and interpreter wrappers prepare an eligible repository before running its script.
5. Before removing a file or bundle, the manager checks same-UID processes' executable paths, working directories, open descriptors and, for module/repository bundles, command lines. A live reference keeps the bundle internal.

There is no seven-day inactivity requirement and no fixed archive-size or file-count ceiling. The command index is cached briefly to avoid running dpkg queries on every prompt; package-manager wrappers force a fresh scan after install/update/remove operations. The command-bundle sweep runs automatically and synchronously before the next interactive prompt, so a large archive can delay that prompt. Restoring one command does not restore unrelated cold bundles. Package-manager operations still restore all indexed bundles before changing package state.

## Supported bundles

- For non-essential installed Termux apt/dpkg packages with a command under `$PREFIX/bin`, the package-owned regular runtime files under `$PREFIX/bin`, `$PREFIX/lib`, `$PREFIX/libexec` and `$PREFIX/share` are stored together. Shared-library files (`.so`), configuration under `$PREFIX/etc`, package database files, headers, man pages, docs and locale files are retained internally.
- Standalone executable files in `$PREFIX/bin`, `$HOME/bin`, `$HOME/.local/bin`, `$HOME/.cargo/bin`, `$HOME/go/bin` and `$HOME/.bun/bin`.
- Global npm/Bun command symlinks whose targets resolve inside `$PREFIX/lib/node_modules` or `$HOME/.bun/install/global/node_modules`. The containing module directory is archived as one bundle, provided all its symlinks remain inside that module directory.
- A Git checkout under HOME when either an executable command/launcher exposed from a supported PATH folder resolves inside it, or a script is invoked through the supported interpreter wrappers (`python`, `python2`, `python3`, `bash`, `sh`, `node`, `ruby`, `perl`, `php`, `lua`, `Rscript`, `julia`, `deno`). The repository root is archived as one bundle only if it is not under protected directories, contains no detected credential/private-key files, and no process is using it. Direct execution such as `./tool` from the current directory is not caught unless it has a supported PATH launcher.

This includes globally npm-installed tools such as OpenCode when installed in the supported global module layout. A DarkFly checkout under HOME can be detected when it is launched by a supported interpreter (for example, `python ~/DarkFly/main.py`) or through a supported PATH launcher. The shell must not remain inside the repository after the command if it is to be offloaded, because a live working directory is intentionally treated as in-use.

## Retained internally

- Shared libraries (`.so`), interpreters, shell binaries, essential tools and package managers.
- dpkg status and package metadata under `$PREFIX/var/lib/dpkg`.
- Configuration, Termux sessions, credentials and protected folders such as `$HOME/.ssh`, `$HOME/.gnupg`, `$HOME/.config`, `$HOME/.termux`, `$HOME/storage`, `$HOME/.npm`, `$HOME/.bun` and cache/state directories.
- Any executable or bundle referenced by a live process, containing unsafe external symlinks, or outside the allowlisted locations.

Package-management commands (apt, dpkg, pkg, npm, pnpm, Yarn, Bun, pip, pipx, uv, Poetry, Cargo, Go and RubyGems) restore cold bundles before changing package state and refresh the command index after the operation. Disabling the SD workspace also restores all cold bundles first. If the card, index, checksum or archive is unavailable, deactivation is refused rather than knowingly leaving cold commands behind.

## Platform boundaries

This targets unrooted Android 11 Termux. Shared-storage SD paths are used as an archive, not as an executable filesystem; no root, mount or SD symlink is required. A restored tool executes from its original internal Termux path.

This is not a blanket relocation of every file installed by every ecosystem. Python site-packages, arbitrary project directories, manually invoked scripts outside the indexed command roots, shared libraries, package database and the entire `$PREFIX` are not automatically moved. Those require additional package-manager-specific dependency adapters. The current release is a command-bundle tier, not a universal filesystem mover.

There is no software-imposed size cap, but SD capacity is finite. Archive creation, restore and package-manager operations fail closed on a missing card, checksum mismatch, unsafe path, active process or storage error. Cold commands require the SD card to remain available; reinsert it before using them if it was removed. Automatic command-bundle swapping is installed for interactive Bash/Zsh sessions when the SD workspace is activated. Non-interactive shell jobs that do not return to a prompt are not swept until a later interactive prompt runs; Termux does not keep a permanent background process solely for this feature.
