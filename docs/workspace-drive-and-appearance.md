# Workspace, Drive and Terminal Appearance

- Terminal Appearance includes 10 built-in palettes plus import for compatible Termux `colors.properties` files, font and wallpaper import, cursor and extra-key controls, Bash/Zsh prompt presets, Powerlevel10k frame/icon updates when an existing `.p10k.zsh` is present, 10 built-in ASCII designs, imported ASCII art and a device/storage MOTD dashboard.
- The appearance screen does not install Zsh, Zinit, Powerlevel10k or third-party shell plugins. It configures an existing Zsh/Powerlevel10k setup when present and provides safe prompt presets for Bash/Zsh otherwise. Color schemes are imported from files instead of bundling GPLv3 terminal-color scripts.

- Kitty Graphics Protocol support is limited to direct, single-chunk PNG queries and inline transmit-and-display (APC `a=q` and `a=T`, `f=100`). Encoded APC input is capped at 1 MiB, decoded PNG at 768 KiB and dimensions at 1024×1024. Chunked transfer, raw RGB/RGBA, shared-memory/file transports, image reuse/placement IDs, deletion and Kitty animation are not supported.
