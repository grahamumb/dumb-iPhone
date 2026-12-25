# iPhone setup: step by step

**You** = only the owner can do it (accounts, payments, passwords, the phone in your hand).
**Claude** = ask Claude Code in this repo to do it.

The phone is erased once, in Part 4. Parts 1 to 3 don't touch your data, so you can use the app for a few
days first.

## Part 1: Accounts

| # | Who | Do this | Cost |
|---|---|---|---|
| 1 | You | Apply for [Apple Business](https://business.apple.com) with the LLC. **Do this first**: approval can take days. Have ready: the legal name, a work email that isn't already an Apple Account, a work phone number and a website. Sources disagree on whether you need a D-U-N-S number; the form will say. | Free, according to secondary sources |
| 2 | You | Join the [Apple Developer Program](https://developer.apple.com/programs/enroll/). Joining as an individual is simplest. | $99 a year |
| 3 | You | Create an API key at [platform.claude.com](https://platform.claude.com), add credit and set a monthly spending limit. | Pay as you go |
| 4 | You | Create a free [Cloudflare](https://dash.cloudflare.com/sign-up) account. | Free plan |

Don't start the SimpleMDM trial yet: it lasts 30 days.

## Part 2: The server

1. **You:** open `server/.dev.vars` and paste the Claude key after `ANTHROPIC_API_KEY=`. Never paste it in chat.
2. **Claude:** run `npm run doctor`, then `npm run eval`. The eval makes up to 30 paid calls and shows how the
   reviewer handles realistic pages and requests. Compare a cheaper, faster page filter with
   `npm run eval -- --model claude-haiku-5-5`. If it scores as well, set `FILTER_MODEL` to it.
3. **You:** in `server/`, run `npx wrangler login` and approve in the browser.
4. **Claude:** `npm run deploy`. This prints the server's address. Don't commit it.
5. **You:** set the two secrets. Each command asks for the value; both are in `server/.dev.vars`.
   ```bash
   npx wrangler secret put ANTHROPIC_API_KEY
   ```
   ```bash
   npx wrangler secret put PHONE_TOKEN
   ```

## Part 3: The app on your phone, with no lock yet

1. **You:** in Xcode, open Settings > Accounts and add your Apple Account.
2. **You:** plug in the phone, tap Trust, and turn on Settings > Privacy & Security > Developer Mode.
3. **You:** open `ios/Wisephone.xcodeproj`. Under Signing & Capabilities pick your team, choose your phone at
   the top and press Run. If Xcode says the bundle ID is taken, tell Claude: it's also in the server.
4. **You:** enter the server address and phone token in the app. To copy the token, run this in `server/`,
   then paste on the phone (Universal Clipboard):
   ```bash
   grep PHONE_TOKEN .dev.vars | cut -d= -f2 | tr -d '\n' | pbcopy
   ```
5. **Both:** go through the 13 checks in [HANDOFF §7](HANDOFF.md#7-acceptance-checks-for-the-browser).
   Tell Claude what fails.
6. **You:** use it for a few days and read both policies in Settings. Edits take 24 hours, so make them now.

## Part 4: Erase and supervise the phone

### Before the erase

- [ ] On the **old** phone: iCloud on for Photos, Contacts, Calendars, Notes, Messages and Passwords. Wait until
      Photos says it's synced. Check that iCloud has room.
- [ ] On the **new** phone: the same, for anything that exists only there.
- [ ] Back up both phones to the Mac in Finder, with encryption on. This is the safety net.
- [ ] Check `icloud.com/photos` and `icloud.com/contacts` in a browser. If it's there, it's safe.
- [ ] Move authenticator apps, bank apps and WhatsApp by hand. iCloud doesn't sync these.
- [ ] Know how your SIM or eSIM comes back. **When erasing, keep the eSIM** if it asks.
- [ ] Turn off Find My on the new phone (otherwise Activation Lock gets in the way).
- [ ] Keep the old phone, untouched, until everything is confirmed.

### Which route

| | A: with Apple Business | B: without it |
|---|---|---|
| Can you remove the management from the phone? | No, once the 30-day window after adding it ends | Probably yes, in Settings. The locked floor profile still stays |
| Approved apps install by themselves | Yes | Yes |
| Extra wait | Days for approval | None |

**Choose A if the LLC is approved.** Going from B to A later means a second erase. If Apple turns you down
or takes too long, B is a good fallback: Safari, the App Store and other browsers stay blocked by the floor
profile even if you remove the management.

### Do it

1. **You:** start the [SimpleMDM](https://simplemdm.com) trial (then about $3 a month) and follow its steps to
   create the Apple push certificate. For route A, also link it to Apple Business.
2. **You:** install Apple Configurator from the Mac App Store. Plug in the phone and choose Prepare > Manual
   Configuration. Tick **Supervise devices** and **Allow devices to pair with other computers**. Use
   SimpleMDM's enrollment address. For route A also tick **Add to Apple Business**.
   When it offers a supervision identity, create one, then **export and back it up**.
3. **You:** set up the phone. Choose **Set Up Without Another Device**, sign in to iCloud, and choose **Don't
   Transfer Apps & Data**. Don't restore a backup: it can undo the supervision. Contacts, photos and messages
   then arrive from iCloud over the next hours.
4. **You:** check that Settings says the iPhone is supervised, then install Wisephone from Xcode again.
5. **Claude:** `npm run profiles` writes the lock files to `server/out/`.
6. **You:** check Settings > General > About for the iOS version **now**, because the erase may have updated it.
   In SimpleMDM, go to Configs > Profiles > Create Profile and add the matching list, never both:

   | iOS version | Kind | File | ID goes in |
   |---|---|---|---|
   | 26 or earlier | Custom configuration profile | `allowlist-ios26.mobileconfig` | `SIMPLEMDM_PROFILE_ID` |
   | 27 or later | Custom Declaration, Type `com.apple.configuration.app.settings` | `allowlist-ios27.json` (as the Payload) | `SIMPLEMDM_DECLARATION_ID` |

   Create an assignment group with only this phone in it and assign the list. Create an API key. Put the key and
   IDs in `server/.dev.vars`.
7. **Claude:** `npm run doctor` finds the IDs, and checks that the list suits the phone's iOS version.
8. **You:** set the same three values on the server with `npx wrangler secret put`: `SIMPLEMDM_API_KEY`,
   `SIMPLEMDM_GROUP_ID`, and the list ID from step 6.

### Test before you lock

Install `1-floor-trial.mobileconfig` with Configurator. It has the same rules but can be deleted. Then check:

- [ ] Only allowed apps are visible. If all apps still show, check that the phone is supervised, that it's in the
      assignment group, and that the list matches its iOS version.
- [ ] Safari and the App Store are gone, and Wisephone still opens.
- [ ] Request ParkMobile in Wisephone: it's approved, appears and opens. Remove it: it disappears.
- [ ] Sign in to one app that uses a web login. Blocking Safari may break these.
- [ ] Calls, texts, Maps, Wallet, two-factor codes and your bank all work.
- [ ] You can still install Wisephone from Xcode.

Live with it for a week. Then swap in `2-floor-locked.mobileconfig`, which also blocks Erase All Content and
installing profiles by hand. **Install it last, after the MDM is enrolled.** Your way back is the Mac with the
supervision identity, or a recovery-mode restore, so give the backup of that identity to someone you trust if
you want real friction.

## Later

- **Updating from iOS 26 to 27:** the old list is deprecated on 27 but not removed, so it may keep working.
  Right after updating, check that blocked apps are still hidden. Then swap to the iOS 27 list: assign the new
  one, change the ID on the server (delete the old secret), and unassign the old one.
- **Links from other apps:** ask Apple for the
  [default browser entitlement](https://developer.apple.com/documentation/xcode/preparing-your-app-to-be-the-default-browser).
  Until then, tapping a link in Messages does nothing useful with Safari blocked: copy it into Wisephone.
- **Once a year:** renew the developer membership and reinstall the app from Xcode, and renew the push
  certificate **with the same Apple Account**. If the certificate lapses, you must enroll the phone again.

## How the reviewer treats you

| Situation | What happens |
|---|---|
| Clear, ordinary need, however short the reason | Approved |
| One-off or urgent | A pass for 1 to 72 hours that ends by itself |
| Useful but tempting | Wait out the cooldown, then confirm |
| Unclear | One question, never a quiz |
| A website would do | It says so and links to it |
| Same request, same reason | Same answer, no new review |
| Same app, new reason | One second look that sees the first request. Then closed for 7 days |
| Clear attempt to trick it | Refused, and that app is locked for 72 hours. Other apps aren't affected |
| Three refusals in a day | Approvals still work, but as 24-hour passes |
| Browsers, app stores, VPNs, app hiders | Never, whatever the reviewer thinks |
| Claude or the MDM is down | Nothing is granted, and nothing counts against you |
