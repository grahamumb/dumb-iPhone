# Wisephone

An attention-protecting "front door" app for a locked-down phone. The working Android app is at the repo
root. The iPhone app is in `ios/` and the server that holds its rules and keys is in `server/`.

**Start with `docs/HANDOFF.md`.** It has the owner's decisions, the lessons learned, the iOS differences
and the acceptance checks. The original spec is `wisephone-spec.md`.

- This repo is public. Never commit keys, tokens, signing files, the MDM server URL or contact details.
- The filter fails closed, and there is never a "proceed anyway" button.
- Check in-page address changes, not only page loads (the YouTube bug, HANDOFF §5).
- Don't guess ManageEngine endpoints; see `docs/manageengine-api.md`.
- Android: bump `versionCode` and `versionName` for every release.
- iPhone: rules live in `server/src/brain.ts`, never in the app. `docs/SETUP.md` is the owner's checklist.
- After server changes run `npm run check` in `server/`; after prompt changes also `npm run eval` (paid).
- After iPhone changes, in `ios/`: `xcrun swift-format format -i -r Wisephone WisephoneTests`, then
  `xcodebuild test -project Wisephone.xcodeproj -scheme Wisephone -destination 'platform=iOS Simulator,name=iPhone 17'`.
  If `xcode-select` points elsewhere, prefix with `DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer`.
