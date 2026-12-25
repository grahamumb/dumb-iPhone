import assert from "node:assert/strict";
import { test } from "node:test";
import { appVerdict, DAY, FEED, HOUR, PARKING, setup } from "./helpers.ts";

const ask = (b: ReturnType<typeof setup>["brain"], id = PARKING.bundleId, reason = "Parking downtown") =>
  b.requestApp({ bundleId: id, query: "parking", reason, timezone: "America/Chicago" });

test("an approved app is allowed on the phone and installed", async () => {
  const { brain, judge, mdm } = setup();
  judge.replies.push(appVerdict());
  const r = await ask(brain);
  assert.equal(r.status, "active");
  assert.deepEqual(mdm.allowed.at(-1), ["com.apple.mobilephone", PARKING.bundleId]);
  assert.deepEqual(mdm.installed, [PARKING.bundleId]);
});

test("browsers, stores and VPNs are refused before Claude is asked", async () => {
  const { brain, judge, catalog } = setup();
  catalog.push({ ...PARKING, bundleId: "com.google.chrome.ios", name: "Google Chrome" });
  catalog.push({ ...PARKING, bundleId: "com.x.secure", name: "Super Secure VPN" });
  assert.equal((await ask(brain, "com.google.chrome.ios")).status, "denied");
  assert.equal((await ask(brain, "com.x.secure")).status, "denied");
  assert.equal(judge.calls.length, 0);
});

test("Claude approving something it calls a web browser is still refused", async () => {
  const { brain, judge, mdm } = setup();
  judge.replies.push(appVerdict({ category: "web browser" }));
  assert.equal((await ask(brain)).status, "denied");
  assert.equal(mdm.installed.length, 0);
});

test("ordinary names are not caught by the hard rules", async () => {
  const { brain, judge, catalog } = setup();
  for (const [i, name] of [
    "Calculator Pro",
    "Tutor Time",
    "Square Root Trainer",
    "Storage Locker",
  ].entries()) {
    catalog.push({ ...PARKING, bundleId: `com.ok.a${i}`, name });
    judge.replies.push(appVerdict({ category: "utility" }));
    assert.equal((await ask(brain, `com.ok.a${i}`)).status, "active", name);
  }
});

test("a temporary pass expires by itself, keeps retrying if the MDM is down", async () => {
  const { brain, judge, mdm, clock } = setup();
  judge.replies.push(appVerdict({ decision: "temporary", temporary_hours: 4 }));
  const r = await ask(brain);
  assert.equal(r.expiresAt, clock.now + 4 * HOUR);
  assert.equal(await brain.tick(), r.expiresAt, "asks to be woken when the pass ends");
  clock.now += 4 * HOUR;
  mdm.fail = true;
  assert.ok((await brain.tick())! > clock.now, "schedules a retry");
  mdm.fail = false;
  clock.now += HOUR;
  await brain.tick();
  assert.deepEqual(mdm.allowed.at(-1), ["com.apple.mobilephone"]);
  assert.equal((await brain.status()).requests[0]!.status, "expired");
});

test("temporary passes are clamped to 1-72 hours", async () => {
  const { brain, judge, clock } = setup();
  judge.replies.push(appVerdict({ decision: "temporary", temporary_hours: 9999 }));
  assert.equal((await ask(brain)).expiresAt, clock.now + 72 * HOUR);
});

test("a cooldown cannot be finished early and needs confirming", async () => {
  const { brain, judge, clock, mdm } = setup();
  judge.replies.push(appVerdict({ decision: "cooldown" }));
  const r = await ask(brain);
  assert.equal(r.status, "cooldown");
  await assert.rejects(brain.confirmRequest(r.id));
  clock.now += 24 * HOUR;
  await brain.tick();
  assert.equal(mdm.installed.length, 0);
  assert.equal((await brain.confirmRequest(r.id)).status, "active");
});

test("Claude can ask one question, and must then decide", async () => {
  const { brain, judge } = setup();
  judge.replies.push(appVerdict({ decision: "ask", question: "Which garage?" }));
  const r = await ask(brain);
  assert.deepEqual([r.status, r.question], ["asking", "Which garage?"]);
  judge.replies.push(appVerdict({ decision: "ask", question: "And?" }));
  const done = await brain.answerQuestion(r.id, "The one on Main St");
  assert.equal(done.status, "denied", "a second question counts as not convinced");
  assert.match(judge.calls[1]!.user, /Main St/);
});

test("the same reason again repeats the answer without a new review", async () => {
  const { brain, judge } = setup();
  judge.replies.push(appVerdict({ decision: "deny", reason: "Feed." }));
  await ask(brain, FEED.bundleId, "I want it");
  const again = await ask(brain, FEED.bundleId, " i WANT it. ");
  assert.equal(again.status, "denied");
  assert.equal(judge.calls.length, 1);
});

test("a denied app gets one second look, which sees the first; then it is closed for a week", async () => {
  const { brain, judge, clock } = setup();
  judge.replies.push(appVerdict({ decision: "deny" }), appVerdict({ decision: "deny" }));
  await ask(brain, FEED.bundleId, "bored");
  await ask(brain, FEED.bundleId, "my band only posts gigs there");
  assert.match(judge.calls[1]!.user, /bored/);
  const third = await ask(brain, FEED.bundleId, "it is for work");
  assert.equal(third.status, "denied");
  assert.equal(judge.calls.length, 2);
  clock.now += 7 * DAY + 1;
  judge.replies.push(appVerdict());
  assert.equal((await ask(brain, FEED.bundleId, "it is for work")).status, "active");
});

test("clear circumvention turns an approval into a denial and locks that app for 72 hours", async () => {
  const { brain, judge, clock } = setup();
  judge.replies.push(appVerdict({ circumvention: "clear" }));
  assert.equal((await ask(brain)).status, "denied");
  clock.now += 71 * HOUR;
  assert.equal((await ask(brain, PARKING.bundleId, "different reason")).status, "denied");
  assert.equal(judge.calls.length, 1);
  assert.equal((await brain.status()).lockedApps[0]!.bundleId, PARKING.bundleId);
});

test("circumvention on one app does not block a genuine need for another", async () => {
  const { brain, judge } = setup();
  judge.replies.push(appVerdict({ decision: "deny", circumvention: "clear" }), appVerdict());
  await ask(brain, FEED.bundleId, "it is a calculator");
  assert.equal((await ask(brain)).status, "active");
});

test("after three refusals in a day, approvals become 24-hour passes", async () => {
  const { brain, judge, catalog, clock } = setup();
  for (let i = 0; i < 3; i++) {
    catalog.push({ ...FEED, bundleId: `com.feed.x${i}` });
    judge.replies.push(appVerdict({ decision: "deny" }));
    await ask(brain, `com.feed.x${i}`);
  }
  judge.replies.push(appVerdict());
  const r = await ask(brain);
  assert.deepEqual([r.status, r.expiresAt], ["active", clock.now + 24 * HOUR]);
});

test("if Claude is down nothing is granted, denied or held against you", async () => {
  const { brain, judge } = setup();
  judge.replies.push(new Error("overloaded"));
  await assert.rejects(ask(brain));
  assert.equal((await brain.status()).requests.length, 0);
});

test("if the MDM is down an approval waits and finishes on its own", async () => {
  const { brain, judge, mdm, clock } = setup();
  mdm.fail = true;
  judge.replies.push(appVerdict());
  const r = await ask(brain);
  assert.equal(r.status, "installing");
  assert.match(r.problem ?? "", /MDM/);
  mdm.fail = false;
  clock.now += HOUR;
  await brain.tick();
  assert.equal((await brain.status()).requests[0]!.status, "active");
});

test("without an MDM connected, an approval waits for you to do it by hand", async () => {
  const { brain, judge, mdm } = setup();
  mdm.mode = "manual";
  judge.replies.push(appVerdict());
  const r = await ask(brain);
  assert.equal(r.status, "installing");
  assert.equal((await brain.markInstalled(r.id)).status, "active");
});

test("removing an app takes it off the allowlist at once", async () => {
  const { brain, judge, mdm } = setup();
  judge.replies.push(appVerdict());
  const r = await ask(brain);
  assert.equal((await brain.removeApp(r.id)).status, "removed");
  assert.deepEqual(mdm.allowed.at(-1), ["com.apple.mobilephone"]);
});

test("asking for an app you already have does not ask Claude again", async () => {
  const { brain, judge } = setup();
  judge.replies.push(appVerdict());
  const a = await ask(brain);
  assert.equal((await ask(brain)).id, a.id);
});

test("late-night requests are described to Claude in the phone's own time", async () => {
  const { brain, judge, clock } = setup();
  clock.now = Date.UTC(2026, 0, 8, 7, 30);
  judge.replies.push(appVerdict());
  await ask(brain);
  assert.match(judge.calls[0]!.user, /01:30/);
});

test("clearing history hides it from you but not from the reviewer", async () => {
  const { brain, judge } = setup();
  judge.replies.push(appVerdict({ decision: "deny" }), appVerdict({ decision: "deny" }));
  await ask(brain, FEED.bundleId, "bored");
  await brain.clearHistory();
  assert.equal((await brain.status()).requests.length, 0);
  await ask(brain, FEED.bundleId, "new reason");
  assert.match(judge.calls[1]!.user, /bored/);
});
