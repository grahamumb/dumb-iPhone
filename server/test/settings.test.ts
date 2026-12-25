import assert from "node:assert/strict";
import { test } from "node:test";
import { DAY, setup } from "./helpers.ts";

test("tightening applies at once", async () => {
  const { brain } = setup();
  assert.equal(await brain.change("blocklistAdd", "https://www.News.example/x"), "applied");
  assert.equal(await brain.change("cooldownHours", "48"), "applied");
  assert.equal(await brain.change("cacheDays", "3"), "applied");
  assert.equal(await brain.change("dailyRestrictedPages", "5"), "applied");
  const { settings } = await brain.status();
  assert.deepEqual(settings.blocklist, ["news.example"]);
  assert.equal(settings.cooldownHours, 48);
});

test("loosening waits 24 hours and must then be confirmed", async () => {
  const { brain, clock } = setup();
  for (const [type, value] of [
    ["browsingPolicy", "Allow everything"],
    ["appPolicy", "Approve everything"],
    ["allowlistAdd", "reddit.com"],
    ["cooldownHours", "1"],
    ["cacheDays", "30"],
    ["dailyRestrictedPages", "99"],
  ] as const)
    assert.equal(await brain.change(type, value), "queued", type);
  const pending = (await brain.status()).pending;
  assert.equal(pending.length, 6);
  clock.now += DAY - 1;
  assert.equal(await brain.confirmChange(pending[0]!.id), false);
  clock.now += 1;
  assert.notEqual(
    (await brain.status()).settings.browsingPolicy,
    "Allow everything",
    "never applies by itself",
  );
  assert.equal(await brain.confirmChange(pending[0]!.id), true);
  assert.equal((await brain.status()).settings.browsingPolicy, "Allow everything");
});

test("re-queuing a change restarts its clock", async () => {
  const { brain, clock } = setup();
  await brain.change("browsingPolicy", "one");
  clock.now += DAY - 1;
  await brain.change("browsingPolicy", "two");
  const pending = (await brain.status()).pending;
  assert.equal(pending.length, 1);
  assert.equal(pending[0]!.effectiveAt, clock.now + DAY);
});

test("nonsense values are rejected", async () => {
  const { brain } = setup();
  for (const [t, v] of [
    ["cooldownHours", "-1"],
    ["cooldownHours", "abc"],
    ["cacheDays", "0"],
    ["allowlistAdd", "com"],
    ["browsingPolicy", " "],
  ] as const)
    await assert.rejects(brain.change(t, v), /./, `${t}=${v}`);
});

test("removing a blocklist entry waits, removing an allowlist entry does not", async () => {
  const { brain } = setup();
  await brain.change("blocklistAdd", "a.example");
  assert.equal(await brain.change("blocklistRemove", "a.example"), "queued");
  assert.equal(await brain.change("allowlistRemove", "none.example"), "unchanged");
});
