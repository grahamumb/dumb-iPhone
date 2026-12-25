# Wisephone

> **iPhone version:** the app is in `ios/` and its server in `server/`. Set it up with
> [`docs/SETUP.md`](docs/SETUP.md); the background is in [`docs/HANDOFF.md`](docs/HANDOFF.md). The rest of
> this file is about the Android app.

The front door of a locked-down Samsung Galaxy A15 managed by ManageEngine MDM. It has three tabs:

- **Search**: ask anything. Claude either answers (with web search and cited sources) or opens the
  page in a filtered in-app browser. Every page load passes a filter: your blocklist, then your
  allowlist, then a 7-day decision cache, then Claude checking the URL against your browsing policy.
- **Apps**: request an app and give a reason. Claude checks it against your app policy (approve, deny
  or cooldown). A hard-coded denylist of browsers, app stores, VPNs and MDM-tampering tools always
  wins over Claude.
- **Settings**: keys (encrypted with the Android Keystore), policies, domain lists and history.
  Any change that **loosens** a restriction waits 24 hours and then has to be confirmed.

The spec is in `wisephone-spec.md`. ManageEngine API research is in `docs/manageengine-api.md`.

## Status

| Phase | State |
|---|---|
| 0 Skeleton, secure keys, Claude client, signing | Built. `assembleRelease` produces a signed APK. |
| 1 Overseen search + filter | Built, including a QR scanner and PDF viewer. |
| 2 App requests | Request, Claude review, guardrails, cooldown and history are built. **ManageEngine steps are manual for now** (the app shows console instructions and detects the install itself). Wiring the API waits on the open questions in `docs/manageengine-api.md`. |
| 3 Settings & self-protection | Built. |
| 4 Release docs | This file. |

Version 1.0.0 has run on the real phone. Later versions compile but haven't been confirmed there; see
the table in `docs/HANDOFF.md`. There are no automated tests.

## Building

You need JDK 17 or newer and the Android SDK (platform 36, build-tools). Android Studio installs both.
Point `local.properties` at the SDK: `sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk`.

```bash
./gradlew assembleRelease
```

The signed APK is written to `app/build/outputs/apk/release/app-release.apk`.

### Release signing

Signing details are read from `keystore.properties` in the project root. That file is git-ignored.
`keystore.properties.example` shows the format. To create a keystore:

```bash
keytool -genkeypair -v -keystore keystore/wisephone-release.jks -storetype PKCS12 -alias wisephone -keyalg RSA -keysize 4096 -validity 10000
```

> ⚠️ **Back up `keystore/wisephone-release.jks` and `keystore.properties` somewhere safe (a password
> manager works).** Android only installs an update if it's signed with the same key. If you lose the
> keystore, you can never update the installed app. You'd have to uninstall it through ManageEngine
> and install a fresh one, which wipes its settings and history.

## First run on the phone

1. Open **Settings**, paste your Anthropic API key, then tap **Test connection**.
2. The default model is `claude-opus-5`. You can change it in Settings, for example to
   `claude-sonnet-5` for lower cost.
3. Read the browsing and app policies. Every edit takes 24 hours to apply, including the first one, so
   request any changes early (or change `Defaults` in `SettingsRepository.kt` before building).

## Installing through ManageEngine (in-house app)

Menu names differ a little between ManageEngine versions. This is the general route:

1. **Build** with `./gradlew assembleRelease` (bump `versionCode` and `versionName` in
   `app/build.gradle.kts` before every update).
2. **Upload:** Device Mgmt → **App Repository** → **Add App** → **Android** → **Enterprise App**
   (in-house). Upload `app-release.apk`. ManageEngine reads the package name (`com.wisephone`) and
   version from the APK.
3. **Distribute:** in the App Repository, open Wisephone → **Distribute** → pick the phone (or its
   group) → choose **silent install**.
4. **Allow it to run:** add `com.wisephone` to whichever profile holds the phone's app allowlist
   (multi-app **Kiosk** or **Restrictions → allowed apps**). Save, then **Publish/Redeploy** the profile.
5. **Confirm:** on the phone, Wisephone appears and opens. In the console, the device's app list
   shows it as installed.
6. **Updates:** bump the version, rebuild, then in the App Repository open Wisephone →
   **Add/Upload new version**, approve it and distribute. It must be signed with the same keystore.

### Recommended ManageEngine settings

- Grant Wisephone the **Camera** permission (for QR scanning). Do it in the app permission policy,
  or allow the prompt; some device-owner policies deny runtime permissions silently. The camera
  itself also has to be allowed in the Restrictions profile.
- Block uninstalling and disabling Wisephone (Restrictions → Applications, or the kiosk settings).
- Block **Clear data / Clear storage** for Wisephone if your version offers it. Clearing data resets
  the policies to their defaults and skips the 24h delay.
- Keep Chrome, Samsung Internet and the Play Store blocked or hidden. Wisephone registers itself as
  a browser, so links in other apps open here, through the filter.
- Disable developer options and USB debugging once you're done developing.
- Prevent adding accounts or work profiles, and block factory reset from Settings, if available.

## Development builds

Fast iteration needs USB debugging, which the MDM policy has to allow:

```bash
./gradlew installDebug
```

Or install a built APK with `adb install -r app/build/outputs/apk/release/app-release.apk`. The debug
and release builds use different signing keys, so uninstall one before installing the other.

## Code map

```
app/src/main/java/com/wisephone/
  MainActivity.kt        three tabs + browser route; receives links from other apps
  AppContainer.kt        manual dependency injection
  claude/ClaudeClient.kt Messages API over OkHttp (structured JSON, web search, pause_turn)
  data/                  Room DB, DataStore settings, Keystore-encrypted secrets
  search/                router, answer, UrlFilter, hardened WebView browser, QR scanner, PDF viewer
  apps/                  guardrails denylist, request review, install steps (manual for now)
  settings/              PolicyChanges (the 24h loosening delay), settings UI, export/import
```

## Known limitations

- ManageEngine install and removal are manual until the API is confirmed (see `docs/manageengine-api.md`).
- On restricted (feed-style) sites like YouTube and Reddit, each page is checked against the search
  that opened the browser, using its title and description, and an off-task page closes the session.
  Recommendations *shown on* an allowed page (YouTube's sidebar, say) are still visible; tapping one
  triggers a check. On other sites the filter judges from the URL only.
- Only main-frame navigations are filtered. Embedded content (iframes, videos inside allowed pages)
  isn't.
- Uploads (`<input type=file>`) and downloads are disabled in the browser. PDFs open in the app's viewer.
- As the spec warns, the phone holds the API keys. The guardrails and delays raise the effort
  needed to get around the rules, but can't make that impossible.
