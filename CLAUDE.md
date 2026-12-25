# Wisephone

An attention-protecting "front door" app for a locked-down phone. The working Android app is at the repo
root. The iPhone port goes in `ios/`.

**Start with `docs/HANDOFF.md`.** It has the owner's decisions, the lessons learned, the iOS differences
and the acceptance checks. The original spec is `wisephone-spec.md`.

- This repo is public. Never commit keys, tokens, signing files, the MDM server URL or contact details.
- The filter fails closed, and there is never a "proceed anyway" button.
- Check in-page address changes, not only page loads (the YouTube bug, HANDOFF §5).
- Don't guess ManageEngine endpoints; see `docs/manageengine-api.md`.
- Android: bump `versionCode` and `versionName` for every release.
