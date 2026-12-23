# Play Store phone screenshots

Use **Actions → Play Store screenshots → Run workflow** once the workflow is on main. The PR that introduces or changes it also runs capture for validation. This is separate from build and internal distribution, needs no publishing credentials, and runs on a standard Linux GitHub-hosted runner.

Download the `play-phone-screenshots` artifact, inspect the four PNGs, and upload the ones that accurately represent the current app to Play Console. The images are genuine 1080×1920 emulator captures saved as opaque RGB PNGs. The app uses locally served original sample RSS articles instead of third-party/live content or personal information. A temporary debug-only manifest restricts the cleartext fixture exception to the emulator's loopback address; the release manifest and release code are unchanged.

Screens: populated article list, article reader, feed drawer, reading preferences. Do not upload if layout, loading/error indicators, or sample content looks wrong. If capture fails, download `screenshot-diagnostics` to investigate. On a local Android device/emulator, the fallback is to load sample feeds and save the actual app using `adb exec-out screencap -p > screen.png`; export opaque RGB PNGs before upload.

No screenshot run automatically publishes or modifies a listing.
