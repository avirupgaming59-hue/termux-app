# Adaptive Storage Engine

The Adaptive Storage Engine is an invisible, event-driven local storage tiering service. It is not an AI model, network client, or resident daemon.

## Activation and idle behavior

- It stays dormant unless the user has activated the Termux SD-card workspace.
- A Bash/Zsh prompt hook emits a private local Android broadcast after a command completes. A change to Termux app preferences, Terminal Appearance, wallpaper, font, or Storage Cleaner settings also schedules a run.
- The broadcast only schedules a one-shot Android JobScheduler task. The task runs after a small minimum delay and has no periodic schedule. A cooldown prevents command-by-command job storms.
- Opening Termux does not itself schedule cache movement. No remote service, AI endpoint, or external telemetry is used.

## Data boundary

Only these regenerable package-manager cache roots may be tiered:

| Internal source | SD destination |
| --- | --- |
| `$HOME/.npm/_cacache` | `$WORKSPACE/Termux-Cache/npm/_cacache` |
| `$HOME/.bun/install/cache` | `$WORKSPACE/Termux-Cache/bun/install-cache` |

The first command continues using the existing internal cache while the engine checks it. Only after the complete inactive cache has been verified and moved does the shell activate the SD path, at the next prompt. The same shell can switch without restarting once the marker is published. It does not redirect generic XDG cache, so application data remains internal by default.

OpenCode databases, sessions, credentials, configs, project files, plugins, managed binaries, Termux `$PREFIX`, DarkFly data, shell startup files and other arbitrary paths are not candidates.

## Inactivity and integrity rules

- Every regular file in the allowlisted cache tree must have both access time and modification time older than seven days.
- Symbolic links, special files, recently accessed files, open file descriptors, unreadable trees and paths outside the exact allowlist are rejected.
- A tree must be no larger than 512 MiB and contain no more than 30,000 files.
- The complete tree shape, including empty directories, is copied to a temporary SD folder.
- Every file is checked by SHA-256. The source tree is rechecked after copying and immediately before deletion.
- If a concurrent change, open descriptor, insufficient SD space or verification failure is detected, the source is retained. A duplicate SD copy may remain if a new activity is detected after the verified copy is published; that is safer than deleting active source data.

## Runtime behavior and limitations

After a verified migration, npm/Bun point directly at the SD cache path, so files do not need to be copied back to internal storage before they can be read. The engine does not promise 1 ms access or restoration: SD latency depends on the card and Android storage implementation. When the SD workspace is unavailable, the shell does not set these cache variables and npm/Bun can regenerate caches internally.

The engine deliberately does not move OpenCode or DarkFly installation data because their cache directories can also contain runtime binaries, plugins or application-managed state. Those paths require a tool-specific supported relocation mechanism before they can be safely tiered.
