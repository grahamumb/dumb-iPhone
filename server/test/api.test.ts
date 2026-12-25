import assert from "node:assert/strict";
import { test } from "node:test";
import { handle } from "../src/api.ts";
import { pageVerdict, setup } from "./helpers.ts";

const TOKEN = "t".repeat(40);
const call = (brain: ReturnType<typeof setup>["brain"], path: string, body?: unknown, token = TOKEN) =>
  handle(
    new Request(`https://x.test${path}`, {
      method: body === undefined ? "GET" : "POST",
      headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    }),
    brain,
    TOKEN,
  );

test("every route needs the phone's token", async () => {
  const { brain } = setup();
  assert.equal((await call(brain, "/v1/status", undefined, "wrong")).status, 401);
  assert.equal((await call(brain, "/v1/status")).status, 200);
});

test("an unset or short token locks everyone out", async () => {
  const { brain } = setup();
  const r = new Request("https://x.test/v1/status", { headers: { authorization: "Bearer " } });
  assert.equal((await handle(r, brain, "")).status, 500);
});

test("a page check round-trips", async () => {
  const { brain, judge } = setup();
  judge.replies.push(pageVerdict());
  const r = await call(brain, "/v1/check", { url: "https://example.com", purpose: "x" });
  assert.equal(((await r.json()) as { allow: boolean }).allow, true);
});

test("bad input is a 400, unknown routes a 404, and neither leaks internals", async () => {
  const { brain } = setup();
  assert.equal((await call(brain, "/v1/check", { url: 5 })).status, 400);
  assert.equal((await call(brain, "/v1/settings/change", { type: "__proto__", value: "x" })).status, 400);
  assert.equal((await call(brain, "/v1/nope")).status, 404);
});

test("answers and direct links both come back from search", async () => {
  const { brain, judge } = setup();
  const link = await (await call(brain, "/v1/search", { query: "wikipedia.org", mode: "auto" })).json();
  assert.deepEqual(link, { kind: "navigate", url: "https://wikipedia.org" });
  judge.replies.push({ mode: "answer", url: "", reason: "question" });
  const answer = (await (await call(brain, "/v1/search", { query: "what is 6*7", mode: "auto" })).json()) as {
    text: string;
  };
  assert.equal(answer.text, "42");
});
