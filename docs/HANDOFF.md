# Handoff: porting Wisephone to iPhone

Written 2026-12-25 for a fresh session on a Mac that has none of the original conversation. It covers
what was built, why it works the way it does, what went wrong along the way, and what changes on iOS.

**Read in this order:** this file → [`wisephone-spec.md`](../wisephone-spec.md) (the owner's original
spec) → [`README.md`](../README.md) (Android build and install) →
[`manageengine-api.md`](manageengine-api.md) (MDM API research).

> **This repo is public.** Never commit API keys, tokens, signing material, device IDs, the MDM server
> URL, or the owner's contact details.

---

> **Update, December 2026:** the iPhone version is built (`ios/` and `server/`). Where this document and
> [`SETUP.md`](SETUP.md) disagree about iOS, follow `SETUP.md`. The biggest change from Android: the keys,
> policies, clock and reviewer live on a server, so clearing or deleting the app gets around nothing.

## 1. Before anything else: don't finish setting up the iPhone yet

The strongest restrictions on iOS (an app allowlist, hiding Safari) only work on a **supervised**
iPhone, and [supervising it erases it](https://support.apple.com/guide/deployment/about-device-supervision-dep1d89f0bff/web).
So settle the supervision question in §6 with the owner *before* they move their life onto the phone.

---

## 2. What the owner wants

- A deliberately limited "wisephone". The app is the front door for everything that isn't a
  pre-approved app. The aim is protecting attention, and the person it guards against is the owner
  in a weak moment, so **being hard to bypass matters more than convenience**.
- It should still be useful in real life: look things up, watch the one how-to video, scan a
  restaurant menu.
- The owner is technically strong but new to mobile development. Prefer clear, conventional,
  commented code over cleverness, and explain platform-specific steps.
- The spec asks for phase-by-phase work, with a stop and summary after each phase.

### Decisions the owner made in chat (these add to or override the spec)

| Decision | Detail |
|---|---|
| ManageEngine installs stay manual for now | Chosen over writing against unverified public docs. The app shows console instructions. |
| Every navigation gets checked, not only page loads | "I thought that urls were still being checked as I navigated online? This would be the ideal scenario." |
| Going off task closes the browser | "...the browser would close if something went off task." |
| Search results pages on YouTube and similar are allowed | Safe because each video is checked when opened. |
| QR scanning is required | Mainly for restaurant menus. |

---

## 3. Current state (Android 1.2.0, versionCode 4)

| Version | What changed | Tested on the phone? |
|---|---|---|
| 1.0.0 | Search, browser and filter, app requests, settings, 24h friction | The owner ran it: "working decently". That's when the YouTube leak turned up. |
| 1.1.0 | In-page navigation checks, restricted sites, session purpose, off-task close | Not confirmed |
| 1.1.1 | Search results pages allowed on restricted sites | Not confirmed; the owner asked for it after 1.1.0 was built |
| 1.2.0 | QR scanner, in-app PDF viewer | Not confirmed |

There are **no automated tests**. "Not confirmed" means it compiles and nobody reported back. Ask the
owner how 1.1.0 and later behaved before treating that design as proven.

---

## 4. How it works (the parts to port faithfully)

The Kotlin source is the reference. All prompts and JSON schemas live beside the code that uses them;
copy them from there.

| Behaviour | Source (under `app/src/main/java/com/wisephone/`) |
|---|---|
| Claude API calls | `claude/ClaudeClient.kt` |
| Answer-or-navigate routing, answers | `search/SearchRepository.kt` |
| The filter, restricted-site list, URL rules | `search/UrlFilter.kt` |
| Title/description lookup | `search/PageInfoFetcher.kt` |
| Browser, "Checking…" cover, block screen | `search/BrowserScreen.kt` |
| QR scanner / PDF viewer | `search/ScanScreen.kt`, `search/PdfScreen.kt` |
| Session purpose for QR codes, routes | `MainActivity.kt` |
| Hard-coded app denylist | `apps/AppGuardrails.kt` |
| Request → judge → cooldown flow | `apps/AppsRepository.kt` |
| 24h delay on loosening, export/import | `settings/PolicyChanges.kt` |
| Default policies and settings | `data/SettingsRepository.kt` (`Defaults`) |
| Stored data | `data/Database.kt`; secrets in `data/SecretStore.kt` |

### 4.1 The filter

`check(url, purpose)` decides in this order. The first match wins:

1. Not http/https → block.
2. Owner blocklist → block. (It beats the allowlist.)
3. Owner allowlist → allow, even on restricted sites.
4. Is the site **restricted** (feed-style)? Either it's in `RESTRICTED_DOMAINS` or Claude has marked it
   so before.
   - **Restricted:** a search results page with a real query → allow. Otherwise use the cached decision
     for *this page and this purpose*. Otherwise fetch the title and description, then ask Claude.
   - **Open:** cached page decision, then cached whole-site decision, then ask Claude.
5. If Claude can't be reached → **block** (fail closed). Errors aren't cached.

Rules that matter:

- A restricted site can **never** get a whole-site allow.
- If Claude newly labels a site restricted, that's remembered and the page is judged again, this time
  with its title.
- The **purpose** is the search that opened the browser. For QR codes it's a fixed sentence. For links
  from other apps it's empty, so on restricted sites only clearly practical pages pass.
- Cache keys drop the fragment and the timestamp/tracking parameters (`t`, `si`, `utm_*`…).
- Cached decisions expire after 7 days by default.

### 4.2 Block screens

- Restricted site → "Off task", the reason, what the session was for, and only **Close browser**.
  Loading stops and media is paused.
- Any other site → "Page blocked" with **Back** and **Close**.
- There is never a "proceed anyway" button.

### 4.3 Friction on loosening

- Tightening applies at once: add to blocklist, remove from allowlist, longer cooldown, shorter cache.
- Loosening waits 24h and must then be confirmed by hand: **any** policy text edit, allowlist add,
  blocklist removal, shorter cooldown, longer cache.
- The 24h is a constant, deliberately not a setting. Re-queuing a change restarts its clock.
- Imports follow the same rules. Exports never contain secrets.
- This applies from first launch, so even the first policy edit takes 24h. Set the wording of the
  defaults in code before installing if the owner wants something different on day one.

### 4.4 App requests

Resolve to real apps → guardrails → Claude approves, denies or sets a cooldown → guardrails again
using Claude's own category → install steps. The hard-coded denylist (browsers, app stores, VPNs, MDM
tampering) always beats Claude.

### 4.5 Claude API

Raw HTTP to `POST https://api.anthropic.com/v1/messages`, with `anthropic-version: 2023-06-01`.

- Default model `claude-opus-5`, editable in Settings. Chosen in September 2026, so check current
  models. A faster, cheaper one may suit the filter, which runs on every new page.
- JSON answers use structured outputs: `output_config.format` with `type: "json_schema"`. Every object
  needs `additionalProperties: false`.
- **Don't combine structured outputs with web search**; citations conflict with them. App lookup
  therefore asks for JSON in the prompt and parses it leniently.
- `output_config.effort` is `low` for routing and filtering, `medium` for answers and app reviews. It's
  left out for Haiku models, which reject it.
- Web search tool: `web_search_20260209`, or `web_search_20250305` on older models. Sources come from
  the citations on text blocks.
- Handle `stop_reason`: `pause_turn` (append the reply and send again), `refusal`, `max_tokens`.
- Refusal fallback: `fallbacks: "default"` plus the beta header `server-side-fallback-2026-07-01`, only
  on supported models. The client drops it if the API rejects it.

---

## 5. Lessons learned (don't repeat these)

1. **Single-page apps get past a filter that only watches page loads.** YouTube changes its address
   with JavaScript and never loads a new page, so one approved video opened all of YouTube. Watch
   address changes as well as navigations. This was the most important bug in the project.
2. **A whole-site allow is dangerous on feed sites.** One good video could get youtube.com allowed for
   a week. That's why restricted sites exist.
3. **A URL often says nothing.** `watch?v=abc123` can't be judged without the title. Fetch it first.
4. **Hide the page while checking**, and pause media, or the user sees and hears it before the verdict.
5. **Clear the "Checking…" cover when the user returns to an approved page**, or it sticks.
6. **Redirects needed their own check** on Android; the page-load hook doesn't see them.
7. **Menus are often PDFs**, which Android's WebView can't show. Hence the PDF viewer.
8. **Links from other apps need somewhere to go.** With no other browser on the phone, Wisephone has to
   be the browser.
9. **Too strict is a bug too.** Blocking YouTube's search results made the feature useless.

### Known gaps in the Android code

- **Plain `http://` pages probably don't load.** Android blocks unencrypted traffic by default and the
  manifest doesn't opt out. Some QR codes use `http://`. Found while writing this; not fixed or tested.
- **The 24h delay and cooldowns use the phone's clock**, so moving the date forward skips them. Force
  automatic date and time through MDM, or compare against a server's time.
- **Clearing the app's data** resets policies to defaults and skips the delay.
- Recommendations shown on an allowed page (YouTube's sidebar) are visible, though tapping one is checked.
- Embedded frames aren't filtered. Pages on open sites are judged by URL only.
- Page titles come from the website and go into the filter prompt, so a hostile page could try to
  talk its way through. The prompt doesn't defend against that.
- `threads.com` is missing from `RESTRICTED_DOMAINS` (only `threads.net` is listed).
- The phone holds the API key. The spec accepts this risk.

---

## 6. What's different on iPhone

**Checked** items were looked up on 2026-12-25 and link to their source. **Unverified** items are from
general knowledge: confirm them before relying on them.

### 6.1 Questions to settle with the owner first

1. **Will the iPhone be supervised?** It erases the phone. Without it there's no app allowlist and
   Safari can't be removed, so Wisephone becomes optional rather than the only way online.
2. **Which Apple developer account?** With a free account,
   [device registrations expire after 7 days](https://developer.apple.com/support/compare-memberships/).
   A paid membership is realistically required. *Unverified:* ad hoc builds last up to a year,
   TestFlight builds 90 days, and the Enterprise Program is meant for large organisations.
3. **Will ManageEngine manage it?** *Unverified:* Apple devices need an Apple push (APNs) certificate
   set up in ManageEngine, separate from the Android setup.
4. **Is the Android phone being replaced, or do both carry on?** That decides whether to share anything.
5. Still open from Android: ManageEngine cloud or on-premises? See `manageengine-api.md`.

### 6.2 Locking down the phone

- **Supervise with Apple Configurator on the Mac.** [Apple's manual-prepare guide](https://support.apple.com/guide/apple-configurator-mac/prepare-an-iphone-ipad-or-apple-tv-manually-cad99bc2a859/mac).
  Checked: a device added to Apple Business this way has a
  [30-day window](https://support.apple.com/guide/business/add-devices-using-apple-configurator-axm200a54d59/web)
  in which the user can release it from management.
  *Unverified:* whether an individual qualifies for Apple Business, and whether the management profile
  can be made non-removable without it. If it can be removed, the lockdown is only advisory.
- **App allowlist:** checked, [Apple's "restrict app usage"](https://support.apple.com/en-gb/guide/deployment/dep6b5ae23e9/web)
  for supervised devices. Phone and Settings always stay available.
- **Remove Safari** (`allowSafari`) and **block app installs** (`allowAppInstallation`): checked, both
  need supervision ([reference](https://developer.apple.com/documentation/devicemanagement/restrictions)).
  Apple warns that with Safari off, some features and links in other apps stop working.
- **Force automatic date and time:** checked, available for supervised devices. This closes the clock gap.
- Also consider blocking "Erase All Content and Settings".
- ManageEngine's version of these: [iOS restrictions](https://www.manageengine.com/mobile-device-management/help/profile_management/ios/mdm_restrictions.html).
- *Unverified fallback without supervision:* Screen Time with a passcode someone else holds, or the
  Family Controls framework. Both are weaker.

### 6.3 Being the browser

Checked, from [Apple's guide](https://developer.apple.com/documentation/xcode/preparing-your-app-to-be-the-default-browser):
to be the default browser an app needs the `com.apple.developer.web-browser` entitlement, **which Apple
grants on request**. Apple expects such an app to go directly to the requested page, so an app that
blocks pages by policy might be refused.

Don't make the port depend on it. Plan for links in other apps to arrive another way, such as a Share
extension or a custom URL scheme (*unverified* designs), and request the entitlement in parallel.

### 6.4 Component map

*Unverified against current SDKs; confirm as you build.*

| Android | iOS | Notes |
|---|---|---|
| Compose, ViewModel | SwiftUI, Observation | Three tabs: Search, Apps, Settings |
| Room | SwiftData or SQLite | |
| DataStore | UserDefaults or a file | Policies might belong in the Keychain; see below |
| Android Keystore | Keychain, "this device only" | Keychain items can survive deleting the app. Useful: storing policies and pending changes there could close the "clear data" gap |
| OkHttp | URLSession | |
| Page-load and redirect hooks | `WKNavigationDelegate.decidePolicyFor` (async) | One hook should cover links, forms and redirects. Verify redirects explicitly |
| `doUpdateVisitedHistory` | Observe `WKWebView.url` | **This is the YouTube fix (§5.1). Don't skip it** |
| `setSupportMultipleWindows(false)` | `createWebViewWith`: load in the same view, return nil | |
| Pause-media JavaScript, `onPause()` | `pauseAllMediaPlayback`, `setAllMediaPlaybackSuspended` | Also turn off picture-in-picture, or a video could outlive the block screen |
| Block `intent://` and similar | Cancel anything that isn't http/https | **Universal links can open another app** straight from a tapped link. Cancelling and loading the URL yourself should prevent it |
| No long-press menu | Turn off link previews and the context menu | The default menu can offer ways out |
| PDF viewer | Probably unnecessary | WKWebView displays PDFs itself |
| CameraX and ML Kit | VisionKit data scanner or AVFoundation | Needs a camera usage description |
| `QUERY_ALL_PACKAGES` | **No equivalent** | An iOS app can't list installed apps. Use ManageEngine's API or let the owner mark steps done |
| Package names | Bundle IDs | Rebuild the denylist for iOS. Apple's iTunes Search API can turn a name into a real bundle ID, likely better than asking Claude |
| Play Store installs | App Store via MDM | Silent installs need supervision |

### 6.5 Suggested order

Put the app in `ios/`, leaving the Android project at the repo root.

1. Settle §6.1. Supervise the phone while it's still empty.
2. Skeleton: three tabs, Keychain, Claude client, "Test connection". Run it on the real iPhone.
3. Search and answers.
4. Filter and browser. Port `UrlFilter` as plain logic with **unit tests**; Android has none.
5. Run the acceptance list below on the phone, then stop and report.
6. Settings with the 24h rules, then the QR scanner.
7. App requests last. It depends most on the MDM answers and changes the most.

---

## 7. Acceptance checks for the browser

1. "what time does Target close" → an answer with sources.
2. "wikipedia", and a pasted URL → the page opens.
3. "how to unclog a drain" → a drain video opens and plays.
4. From that video, tap the YouTube logo → "Off task", sound stops, only Close is offered.
5. From that video, tap an unrelated recommendation → the same.
6. From that video, search YouTube for another drain video → results show, and the video opens.
7. Tap a Short in those results → blocked.
8. A link from an allowed page to a blocked site → blocked, with Back.
9. A link that redirects to a blocked site → blocked.
10. Visit an allowed site twice → the second visit makes no Claude call.
11. Airplane mode, new page → blocked, not opened.
12. Scan a menu QR code, including one that's a PDF and one using `http://`.
13. Nothing in the browser opens another app: long-press, universal links, `tel:` and App Store links.

---

## 8. Not in this repo, on purpose

| Item | Where it is |
|---|---|
| Android signing keystore and its password | Only on the owner's Windows PC (`keystore/`, `keystore.properties`), git-ignored. Needed for Android updates, **not needed for iOS** |
| Anthropic API key | Typed into the app's Settings on each phone |
| ManageEngine server URL, token, device ID | Never shared in the chat; ask the owner if needed |
| Built APKs | Git-ignored. Rebuild with `./gradlew assembleRelease` |
| History before the first commit | The project wasn't in git until this handoff |
