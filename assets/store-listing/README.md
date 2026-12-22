# Google Play feature graphic

The [editable SVG](rss-reader-feature-graphic.svg) is the source of truth for the feature graphic. Its palette and layered reading-card motif are derived from the [RSS Reader icon](../icons/rss-reader-icon.svg), rather than duplicating the launcher icon.

The [checked-in PNG](rss-reader-feature-graphic.png) is 1024 × 500 pixels, 24-bit RGB (no transparency), and ready to upload into Play Console. The illustration is an abstract reading motif, not a purported screenshot of the app.

## Regenerate after artwork changes only

Run from the repository root with Inkscape, ImageMagick (v7) and the Inter font installed:

```sh
inkscape assets/store-listing/rss-reader-feature-graphic.svg --export-filename=/tmp/rss-feature-rgba.png --export-width=1024 --export-height=500
magick /tmp/rss-feature-rgba.png -background '#062450' -alpha remove -alpha off -define png:color-type=2 assets/store-listing/rss-reader-feature-graphic.png
```

Review the visual result, verify dimensions and RGB encoding, and commit both files together. Do not add a renderer or Play listing upload to the regular Android build/publish workflow.

Phone screenshot automation is tracked in [#39](https://github.com/SvenssonWeb/rss-reader/issues/39).
