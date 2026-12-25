import assert from "node:assert/strict";
import { test } from "node:test";
import { ClaudeJudge } from "../src/claude.ts";

/** Runs one filter call against a canned API reply, returning the outcome and the request that was sent. */
async function run(status: number, body: object) {
  const real = globalThis.fetch;
  let sent: { headers: Headers; body: Record<string, unknown> } | undefined;
  globalThis.fetch = (async (_: unknown, init: RequestInit) => {
    sent = { headers: new Headers(init.headers), body: JSON.parse(String(init.body)) };
    return Response.json(body, { status, headers: { "x-should-retry": "false" } });
  }) as typeof fetch;
  try {
    const judge = new ClaudeJudge("", { main: "main-model", filter: "filter-model" });
    const result = await judge
      .json({ task: "filter", system: "s", user: "u", schema: { type: "object" } })
      .catch((e: Error) => e);
    return { result, sent: sent! };
  } finally {
    globalThis.fetch = real;
  }
}
const reply = (stop_reason: string, text: string) => ({ stop_reason, content: [{ type: "text", text }] });

test("a finished reply is parsed, using the filter model and a schema", async () => {
  const { result, sent } = await run(200, reply("end_turn", '{"allow":true}'));
  assert.deepEqual(result, { allow: true });
  assert.equal(sent.body.model, "filter-model");
  assert.equal((sent.body.output_config as { effort: string }).effort, "low");
});

test("refusals, cut-off replies and schema failures are errors, never verdicts", async () => {
  for (const stop of ["refusal", "max_tokens", "schema_enforcement_failed"])
    assert.ok((await run(200, reply(stop, '{"allow":true}'))).result instanceof Error, stop);
});

test("a missing key never falls back to other credentials, and the error is readable", async () => {
  const { result, sent } = await run(401, {
    type: "error",
    error: { type: "authentication_error", message: "x" },
  });
  const sentKey = sent.headers.get("x-api-key") ?? sent.headers.get("authorization");
  assert.match(sentKey ?? "", /^(Bearer )?missing$/);
  assert.equal((result as Error).message, "the server's Anthropic API key was rejected");
});
