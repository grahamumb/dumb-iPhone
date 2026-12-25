import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { allowlistDeclaration, allowlistProfile, floorProfile } from "../src/profile.ts";

const isMac = process.platform === "darwin";
function parse(xml: string) {
  const f = join(mkdtempSync(join(tmpdir(), "wise-")), "p.mobileconfig");
  writeFileSync(f, xml);
  return JSON.parse(execFileSync("plutil", ["-convert", "json", "-o", "-", f], { encoding: "utf8" }));
}

test("the allowlist profile lists exactly the apps given", { skip: !isMac }, () => {
  const p = parse(allowlistProfile(["com.a", "com.b"]));
  assert.deepEqual(p.PayloadContent[0].allowListedAppBundleIDs, ["com.a", "com.b"]);
  assert.equal(p.PayloadIdentifier, "app.wisephone.allowlist");
});

test("profile identity is stable, so an update replaces instead of duplicating", { skip: !isMac }, () => {
  assert.equal(parse(allowlistProfile(["a"])).PayloadUUID, parse(allowlistProfile(["b"])).PayloadUUID);
});

test("the floor closes the ways around the app, and only the locked one is unremovable", {
  skip: !isMac,
}, () => {
  const trial = parse(floorProfile({ locked: false }));
  const locked = parse(floorProfile({ locked: true }));
  const r = locked.PayloadContent[0];
  for (const k of [
    "allowSafari",
    "allowUIAppInstallation",
    "allowAppClips",
    "allowVPNCreation",
    "allowMarketplaceAppInstallation",
  ])
    assert.equal(r[k], false, k);
  assert.equal(r.forceAutomaticDateAndTime, true);
  assert.equal(r.allowAppInstallation, undefined, "this would also block installs from Xcode");
  assert.equal(trial.PayloadRemovalDisallowed, false);
  assert.equal(trial.PayloadContent[0].allowEraseContentAndSettings, undefined);
  assert.equal(locked.PayloadRemovalDisallowed, true);
  assert.equal(r.allowEraseContentAndSettings, false);
});

test("an allowlist can never be empty or contain markup", () => {
  assert.throws(() => allowlistDeclaration([]));
  assert.throws(() => allowlistDeclaration(["<bad>"]));
  assert.throws(() => allowlistProfile([]));
  assert.throws(() => allowlistProfile(["<bad>"]));
});
