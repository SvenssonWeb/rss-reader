# RSS Reader icon assets

The canonical artwork is [rss-reader-icon.svg](rss-reader-icon.svg). It is an editable, full-bleed SVG with separate background, overlapping cards and RSS paths. The original lighting has been simplified into vector gradients.

## Outputs

| Asset | Location | Size / usage |
| --- | --- | --- |
| Store listing | [play-store-icon.png](play-store-icon.png) | 512 × 512 RGBA PNG; upload to Play Console, no baked-in mask or shadow |
| Legacy launcher fallback | `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` | 48, 72, 96, 144, 192 px; rounded square |
| Adaptive background and foreground | Same density directories, `ic_launcher_background.png`, `ic_launcher_foreground.png` | 108, 162, 216, 324, 432 px; separate 108-dp layers |
| Adaptive icon definitions | `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` and `mipmap-anydpi-v33/ic_launcher.xml` | API 26+ launcher chooses its own mask; API 33+ also references the themed icon |
| Themed launcher icon | `app/src/main/res/drawable/ic_launcher_monochrome.xml` | 108-dp monochrome RSS symbol |
| Notification small icon | `app/src/main/res/drawable/ic_notification.xml` | 24-dp white RSS silhouette; available for the notification feature, not yet used |

Android's minimum SDK is 26; the legacy bitmap set is a default-resource fallback. The main and round launcher manifest references use the same adaptive artwork, so the system can select the appropriate mask. The adaptive foreground is inset relative to the store artwork to fit the central 66-dp safe area. The monochrome variants intentionally use a centered RSS symbol without the colored cards.

## Regenerate (only when the artwork changes)

From the repository root, with Python 3 and Inkscape installed:

```sh
python3 scripts/generate_icons.py
```

The script generates PNGs and Android XML from the master SVG. It validates PNG dimensions and RGBA encoding, and checks the Play icon's file size. Inspect the result, including a circular launcher mask and a small-scale preview, before committing. The generator relies on the SVG's named layers and the source geometry; if the artwork's composition changes, review its inset and monochrome centering constants.

Commit the master and generated assets together. We deliberately do **not** run the renderer in Gradle or in the publishing workflow: icon changes are rare, checked-in outputs make review simple, avoid a rendering dependency in CI, and ensure the released artwork matches the reviewed PNGs. Play listing artwork is uploaded separately; merging this PR only embeds the launcher assets in subsequent app builds.

For reference: [Android adaptive icons](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive) · [Google Play icon design specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications) · [Play Console preview assets](https://support.google.com/googleplay/android-developer/answer/9866151).
