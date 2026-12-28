# Normal Termux UI restoration

- The terminal Activity layout and terminal theme resources remain identical to upstream Termux.
- The toolbar adapter and ExtraKeysView use upstream Termux implementations; fixed-width and palette-driven toolbar overrides are removed.
- The bottom extra-keys/text-input toolbar is restored once for upgrades from the customized release, then remains user-toggleable.
- The generated Neon palette and image-driven background are removed.
- Terminal colors load only from normal Termux defaults and the user's own `.termux/colors.properties`.
- Optional manually imported wallpapers, font import, themes, prompt presets, custom display name, appearance backup, SD workspace, File Manager and seven-day Drive backups remain available through Settings.
