# RSS Reader on Play internal testing

Every push to main, including a merged PR or direct push, automatically publishes to internal testing after the publishing tests, debug and release unit tests, debug APK and release AAB builds succeed. PRs run checks only. The signing job requires a successful build on main. No production track is configured.

For manual checks, bootstrap bundles or a fresh release, open [Actions → Android](https://github.com/SvenssonWeb/rss-reader/actions/workflows/android.yml), select **Run workflow**, branch **main**, and choose:

* **check** runs the same tests and builds.
* **bundle** signs and saves a bootstrap AAB without contacting Play.
* **internal** signs and commits a completed release to the internal track. This replaces the track's release list. Coordinate with anyone editing Play Console. There is no production option.

The repository is public. Standard Linux runners are free for public repositories. Gradle dependencies are cached. Distribution artifacts expire after one day and can be downloaded by signed-in readers of this public repo. Only use this for public builds. No signing material is cached or archived. Keep the default included storage limits and stop spending at zero if changing visibility. No billing changes are needed.

## Store listing artwork

Under **Store presence → Store listings → Default store listing** in Play Console, upload the following checked-in assets:

* **App icon:** [assets/icons/play-store-icon.png](assets/icons/play-store-icon.png) (512 × 512 RGBA PNG). See [icon artwork and regeneration](assets/icons/README.md).
* **Feature graphic:** [assets/store-listing/rss-reader-feature-graphic.png](assets/store-listing/rss-reader-feature-graphic.png) (1024 × 500 RGB PNG). The [editable SVG and regeneration instructions](assets/store-listing/README.md) are stored alongside it.
* **Phone screenshots:** capture at least two actual app screenshots if needed for listing review; the optional on-demand emulator workflow is tracked separately in [#39](https://github.com/SvenssonWeb/rss-reader/issues/39).

The internal release workflow does not modify store listing assets. Review and upload changes manually.

## One-time setup after review and merge

1. RSS Reader is registered as **se.kriko.rssreader** in Play Console. The Kotlin namespace stays `dev.rssreader.app`. If a bundle has already been uploaded, check the existing upload certificate and highest version code first. Reuse the registered upload key.
2. In [Settings → Environments](https://github.com/SvenssonWeb/rss-reader/settings/environments) create **play-internal**. Under Deployment branches and tags select **Selected branches and tags**, add a **branch** rule for **main** only. Save before adding secrets. Limit write access and review changes to workflows and scripts on main.
3. For a new app only, run the following in PowerShell with a JDK on PATH. Use a unique password from a password manager at the prompt. Save a secure offline backup of the file and password. Keep the Play app signing key separate.

```powershell
keytool -genkeypair -storetype PKCS12 -keystore "$HOME/rss-upload.p12" -alias upload -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=RSS Reader Upload"
```

4. Add **environment secrets** in play-internal. Set **UPLOAD_PASSWORD** to the password. For **UPLOAD_STORE**, copy the file as Base64 with the command below on a trusted machine with clipboard sync and history off. Paste directly into the secret field, save, then clear the clipboard with `Set-Clipboard -Value ''`. Never paste either value into a chat, issue or workflow input. Existing keys must use PKCS12, alias upload and matching store/key passwords.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME/rss-upload.p12")) | Set-Clipboard
```

5. For a new app, run **bundle**. Download **play-bootstrap-…** from the run summary and unzip it. In [Play Console](https://play.google.com/console) create the app and complete required declarations. Under **Testing → Internal testing**, select testers, create a release, choose Play App Signing with a Google-generated app signing key, upload **signed.aab**, review and roll out to internal testing. Share the opt-in link with testers. Finish any required Play approvals yourself. Skip this step for an already active app using the same upload key.
6. In [Cloud Shell](https://shell.cloud.google.com/) use a dedicated Google Cloud project without billing. Review [the setup script](scripts/play-identity.sh), then run these commands replacing YOUR_PROJECT_ID. They enable APIs, create a service account with no project roles and allow only this repository's Android workflow on main (push or manual) in play-internal to impersonate it. Run once with permission to administer that project. If interrupted, inspect existing resources before resuming the remaining commands. Do not enable billing.

```bash
git clone --depth 1 https://github.com/SvenssonWeb/rss-reader.git
bash rss-reader/scripts/play-identity.sh YOUR_PROJECT_ID
```

7. Copy **PLAY_PROVIDER** and **PLAY_ACCOUNT** from the output into play-internal **environment variables**. In Play Console → Users and permissions invite the PLAY_ACCOUNT email. Grant only RSS Reader app access with **View app information (read-only)** and **Release apps to testing tracks**. No production, financial, account-wide or tester management permissions. Play's testing permission covers other test tracks too. The script fixes the destination to internal. No Google JSON key is needed.
8. Allow permissions to propagate, then run **internal**. Check the version in Play Console before retrying a failed commit. A successful commit can still require Play processing or review.

## Automatic release notes

Write merged PR titles for testers. Internal releases use English (US) bullets, newest first, with PR numbers. A leading scope such as `reader:` is removed. Rebased PRs appear once. No PR descriptions, commit messages or external writing services are used. Long notes are shortened to fit Play's 500-character limit. Builds without merged PRs get a short build identifier instead.

The internal release name records the version and Git commit. The next run reads the completed internal release from Play, checks that commit is an ancestor and walks first-parent history from there. Failed builds and PR checks do not advance the baseline. Version 20 is the verified starting point. Keep the generated release name intact. For a manually published version with no commit marker, add the verified version-to-commit mapping to `LEGACY` in `scripts/release_notes.py`. Unknown baselines, GitHub lookup failures and missing notes in the Play edit stop publication. The metadata-only history migration retains an exact alias for the verified pre-rewrite internal build 60 and uses original GitHub revisions for historical PR lookups. Future releases use the new history.

## Maintenance

CI uses the Android workflow run number plus one as versionCode and 0.1.0-internal.CODE as versionName. Main and manual runs share a queue with up to 100 pending runs. Retries reuse the same code. Start a fresh dispatch for each new upload and check Play before retrying a failed commit. Keep the workflow path stable. If the run counter resets, add an offset above the highest released code. Local Gradle defaults stay at 1 / 0.1.0. Do not release the superseded timestamp draft (1797796023).

With JDK 17, Android SDK 37 and Python 3, run `python3 -B scripts/test_play.py` (mock API only) and `bash gradlew :app:test :app:assembleDebug :app:bundleRelease -PinternalVersionCode=123`. On Windows use python and gradlew.bat. Signing uses JDK jarsigner on a separate runner after Gradle. The Python scripts take the paths and environment variables shown in [android.yml](.github/workflows/android.yml). Running play.py with a valid token performs a real release.

[Google Play API access](https://developers.google.com/android-publisher/getting_started) · [GitHub Actions billing](https://docs.github.com/en/billing/concepts/product-billing/github-actions)
