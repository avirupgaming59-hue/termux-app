# In-app Styling

The Settings > Termux > Styling screen is integrated into the main app.

- Color themes are listed from the official Termux:Styling GitHub asset catalog and downloaded on demand.
- Fonts are listed from the same catalog and downloaded on demand.
- Users can import local .properties themes and TrueType/OpenType .ttf/.otf files through Android's document picker.
- Background images are imported through the system image picker. The source image is copied into app-private storage at files/home/.termux/background; no broad storage permission is needed.
- Android's image decoder handles supported image types such as JPEG, PNG and WebP. HTML pages are not accepted as image files.
- A custom wallpaper is decoded with downsampling (maximum 2048 pixels per edge) and is rendered with center-crop plus the terminal's existing readability overlay.
- The built-in termux_background.webp remains the fallback when no valid custom image exists.

The official theme catalog source is termux/termux-styling (GPL-3.0-only). See
THIRD_PARTY_NOTICES.md for attribution.
