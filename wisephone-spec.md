# Wisephone App — Build Spec

## Context for the implementer

This app runs on a personal "wisephone": a Samsung Galaxy A15 (Android 14) enrolled as **device owner** in **ManageEngine MDM** with **Samsung Knox**. The phone already enforces an app allowlist through ManageEngine. The owner is technically strong but new to Android development, so favor clear, conventional, well-commented code over cleverness.

The app is the phone's front door for everything that isn't a pre-approved app:

1. **Search** — an overseen search: ask anything, and get either an LLM answer or a filtered web page.
2. **Apps** — request a new app; the request is judged by an LLM against the owner's policy and, if approved, added in ManageEngine and installed automatically.
3. **Settings** — keys, policies, history.

The app is distributed to the phone as an in-house (enterprise) APK through ManageEngine. It is the only browser on the device, so it must be hard to bypass from inside itself.

**Work phase by phase. Do not start a phase until the previous one builds, runs, and meets its acceptance criteria. At the end of each phase, stop and summarize what was built, what was verified, and any open questions.**

---

## Tech stack

- Kotlin, Jetpack Compose, Material 3
- Single-activity app, Compose Navigation, bottom navigation bar with three tabs: **Search**, **Apps**, **Settings**
- minSdk 34, targetSdk latest stable
- Networking: OkHttp + kotlinx.serialization (Retrofit optional)
- Persistence: Room for history/caches, DataStore for settings
- Secrets: API keys stored encrypted using the Android Keystore (never in source, never in logs, never in BuildConfig)
- Architecture: simple MVVM (ViewModel + repository per feature). Manual DI or Hilt, whichever is simpler to keep readable.
- Gradle Kotlin DSL (`build.gradle.kts`), version catalog

## External services

- **Anthropic Claude API** (Messages API) for all LLM calls. Model name must be configurable in Settings; default to a current Claude model. Use the API's server-side **web search tool** for answers that need current information. Consult docs.claude.com for the current request format rather than relying on memory.
- **ManageEngine MDM REST API** (Phase 2). Auth token supplied by the owner in Settings. Do not guess endpoints — see the Phase 2 discovery step.

---

## Phase 0 — Project skeleton

- Create the project, three-tab shell with placeholder screens, app icon/name "Wisephone".
- Settings screen with fields to enter and securely store: Anthropic API key, model name.
- A thin `ClaudeClient` that can send a message and return text; a "Test connection" button in Settings.
- Release signing config reading keystore details from a local, git-ignored `keystore.properties`. Document how to generate the keystore in the README, and warn that losing it means updates can no longer be installed over the existing app.

**Acceptance:** app installs via `adb`, tabs navigate, the test-connection button returns a Claude response, `./gradlew assembleRelease` produces a signed APK.

---

## Phase 1 — Overseen Search

### User experience

A single search box (like a browser address bar). The user types anything: a question, a topic, a site name, or a URL. The app decides whether to **answer** or **open a page**:

- **Answer mode:** Claude responds in-app with a concise answer, rendered as Markdown, with cited source links. Tapping a source link opens it in the filtered browser (subject to the same filter).
- **Page mode:** the app opens the page in an in-app WebView.
- The user can override the choice with a toggle or two buttons ("Just tell me" / "Take me there").
- Recent searches are listed below the box (stored locally, clearable).

### Routing

Send the query to Claude with a system prompt that returns structured JSON:

```json
{ "mode": "answer" | "navigate", "url": "https://... (if navigate)", "reason": "short" }
```

Plain URLs and bare domains can skip the LLM and go straight to the filter.

### The filter (core of this phase)

Every **main-frame navigation** in the WebView must pass the filter, including link clicks, redirects, and form submissions. Intercept with `WebViewClient.shouldOverrideUrlLoading`, and also check the initial load.

Decision order:

1. **Owner blocklist** (domains) → block.
2. **Owner allowlist** (domains) → allow.
3. **Decision cache** (Room; keyed by domain, or domain+path when the decision was path-specific; entries expire after a configurable TTL, default 7 days) → reuse.
4. **Claude check:** send the URL, page title if known, and the owner's **browsing policy** (plain-English text from Settings). Claude returns `{ "allow": bool, "scope": "domain" | "path", "reason": "..." }`. Cache the result.

When blocked, show an in-app block screen with Claude's reason and a "Back" button. No "proceed anyway" button.

### WebView hardening

- `setSupportMultipleWindows(false)`; handle `target=_blank` by routing through the filter in the same WebView.
- Links must never escape to an external browser or app. Block `intent://`, `market://`, and other non-http(s) schemes unless explicitly allowlisted.
- Downloads disabled by default.
- JavaScript enabled (needed for most sites); no JavaScript interfaces exposed to web content.
- Basic browser chrome: back, forward, reload, current URL display, share-to-clipboard.

### Default browsing policy (editable in Settings)

> Allow reference, documentation, how-to, shopping, maps, banking, travel, and work tools. Block social media feeds, short-form video, infinite-scroll news, and entertainment streaming. Allow specific pages on otherwise-blocked sites when the purpose is clearly practical (for example a specific YouTube tutorial).

### Acceptance

- Questions like "what time does Target close" produce an answer with sources.
- "wikipedia" and a pasted URL open the page.
- A social feed URL is blocked with a reason; a link inside an allowed page to a blocked site is also blocked.
- Repeat visits to an allowed domain don't call Claude (cache hit).
- There is no path from the WebView to another browser.

---

## Phase 2 — App Requests (ManageEngine integration)

### Step 1: API discovery (do this first, then stop and report)

Using the ManageEngine MDM REST API documentation (the owner will supply the server URL and an API token, and can paste docs if needed), confirm the exact endpoints and payloads for:

1. Authenticating with the API token.
2. Listing apps in the app repository.
3. Adding a Google Play Store app to the repository by package name (via Managed Google Play, if that's how this server is set up).
4. Distributing/installing an app to a specific device.
5. Updating the app allowlist so the new app is permitted to run (identify whether the allowlist lives in a profile/restriction policy, and how to modify and redeploy it).
6. Checking install status for an app on a device.
7. Looking up this phone's device ID.

Write findings to `docs/manageengine-api.md`. For any step the API cannot do, say so and propose a fallback (for example, queueing the request for the owner to finish manually in the console, with a deep link or clear instructions). **Stop and report before implementing the rest of Phase 2.**

### User experience

- **Request screen:** the user types an app name or describes what they need, plus a reason ("I need to pay for parking downtown").
- The app resolves this to a concrete Play Store app (name, package name, developer). If ambiguous, show up to 3 candidates to choose from.
- **Evaluation:** Claude judges the request against the owner's **app policy** (plain-English text in Settings) and returns `{ "decision": "approve" | "deny" | "cooldown", "reason": "...", "risk_notes": "..." }`.
  - `approve` → proceeds to install.
  - `deny` → shows the reason; the request is logged.
  - `cooldown` → the request becomes eligible to approve only after a waiting period (configurable, default 24h), and the user must reconfirm after it elapses. Intended for borderline apps.
- **Install pipeline** (on approve): add to repository → update allowlist → distribute to this device → poll status. Show a progress list for each step, with errors surfaced plainly and a retry button.
- **My apps list:** apps installed through this tab with status, and a "Remove" action that uninstalls via ManageEngine and removes it from the allowlist.
- **Request history:** every request, decision, and reason, stored locally.

### Default app policy (editable in Settings)

> Approve utilities, transit, parking, banking, travel, health, work, and single-purpose tools. Deny social media, short-form video, games, dating, gambling, alternative web browsers, VPNs, and app stores. Put anything with an infinite feed or heavy engagement design into cooldown.

### Guardrails

- Never approve alternative browsers, other app stores, VPNs, or apps that could uninstall/modify MDM, regardless of the LLM's answer. Enforce this with a hard-coded denylist of package names and categories checked before and after the LLM call.
- The app must never modify its own ManageEngine policies beyond adding/removing individual apps from the allowlist.
- Settings changes to policies should themselves require friction (see Phase 3).

### Acceptance

- Requesting a clearly practical app (e.g. a parking app) ends with it installed on the phone and launchable without touching the console.
- Requesting a social media app is denied with a reason.
- A borderline request enters cooldown and can't be completed early.
- Removing an app uninstalls it and it can no longer run.

---

## Phase 3 — Settings & self-protection

- **Keys:** Anthropic API key, model name, ManageEngine server URL + token, device ID. Masked display, encrypted storage.
- **Policies:** browsing policy, app policy, domain allowlist/blocklist, cooldown duration, cache TTL.
- **Friction on loosening:** any change that relaxes a policy (editing policy text, removing a blocklist entry, adding an allowlist entry, shortening cooldown) takes effect only after a delay (default 24h) and must be reconfirmed. Changes that tighten things apply immediately. Show pending changes with a countdown and a cancel button.
- **History:** search history, block log, app request log; each clearable (clearing is immediate).
- **Export/import** of settings (excluding secrets) as JSON.
- **About:** version, build, link to the README.

**Acceptance:** loosening changes are delayed as described; tightening changes apply instantly; secrets never appear in logs or exports.

---

## Phase 4 — Release & distribution

- README section covering the release process: bump `versionCode`/`versionName` → `./gradlew assembleRelease` → upload the signed APK to the ManageEngine App Repository as an in-house/enterprise Android app → distribute to the device → confirm the app's own package name is on the allowlist.
- Recommend configuring ManageEngine so this app can't be uninstalled or disabled by the user, and so the stock browser and Play Store stay blocked.
- During development, `adb install -r` for fast iteration (requires USB debugging to be allowed by the MDM policy).

---

## Non-goals (for now)

- No backend server; the app talks to Claude and ManageEngine directly.
- No multi-device or multi-user support.
- No iOS.

## Known risk to keep in mind

The app holds an Anthropic key and a ManageEngine token on the device. The token can change which apps are allowed, so the app is effectively the key to the lock. The hard-coded denylist, cooldowns, and loosening delay exist to keep the phone's restrictions meaningful. If this proves too easy to game, a later phase can move the ManageEngine calls behind a small server that the phone cannot reconfigure.
