# In-app Styling

The Settings > Termux > Styling screen is integrated into the main app.

- Color themes are listed from the user's own `avirupgaming59-hue/termux-styling` fork of the official Termux:Styling repository and downloaded on demand.
- Fonts are listed from the same catalog, including TrueType and OpenType files, and downloaded on demand.
- Users can import local `.properties` themes and TrueType/OpenType `.ttf`/`.otf` files through Android's document picker.
- Theme validation accepts color keys `background`, `foreground`, `cursor` and `color0` through `color255`; it rejects invalid, duplicate, oversized and malformed entries.
- Font import validates the SFNT header, table directory, table ranges, required tables and file size before saving.
- Background images are imported through the system image picker. The source image is copied into app-private storage at `files/home/.termux/background`; no broad storage permission is needed.
- Android's image decoder handles supported image types such as JPEG, PNG and WebP. HTML pages are not accepted as image files.
- A custom wallpaper is decoded with downsampling (maximum 2048 pixels per edge) and rendered with center-crop plus the terminal's existing readability overlay.
- The built-in `termux_background.webp` remains the fallback when no valid custom image exists.

The source theme repository and license details are documented in
`THIRD_PARTY_NOTICES.md`.
