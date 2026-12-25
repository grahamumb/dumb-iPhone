/**
 * Score the real reviewer: `npm run eval`, or `npm run eval -- --model claude-haiku-5-5` to compare models.
 * Needs ANTHROPIC_API_KEY in .dev.vars. Makes one paid Claude call per case.
 */
import { existsSync } from "node:fs";
import { parseArgs } from "node:util";
import { Brain } from "../src/brain.ts";
import { ClaudeJudge } from "../src/claude.ts";
import { DEFAULT_MODEL } from "../src/config.ts";
import { ManualMdm } from "../src/mdm.ts";
import { MemoryStore } from "../src/store.ts";
import type { AppRequest, StoreApp } from "../src/types.ts";
import { FILTER_CASES, REVIEW_CASES } from "./cases.ts";

if (existsSync(".dev.vars")) process.loadEnvFile(".dev.vars");
const key = process.env.ANTHROPIC_API_KEY;
if (!key) throw new Error("Put ANTHROPIC_API_KEY in server/.dev.vars first.");
const { values } = parseArgs({ options: { model: { type: "string", default: DEFAULT_MODEL } } });
const model = values.model;

/** The real rules around the real model, with only the page title, app and clock supplied by the case. */
function brainFor(app: StoreApp, title: string, now: number, store: MemoryStore) {
  const claude = new ClaudeJudge(key as string, { main: model, filter: model });
  let circumvention = "";
  const brain = new Brain({
    store,
    judge: {
      answer: claude.answer.bind(claude),
      json: async (call) => {
        const verdict = await claude.json(call);
        circumvention = String(verdict.circumvention ?? "");
        return verdict;
      },
    },
    mdm: new ManualMdm(),
    appStore: { search: async () => [app], lookup: async () => app },
    pageInfo: async () => ({ title, description: "" }),
    now: () => now,
    baseApps: ["x"],
  });
  return { brain, circumvention: () => circumvention };
}

const blank: StoreApp = {
  bundleId: "com.eval.app",
  trackId: 1,
  name: "",
  developer: "",
  category: "",
  summary: "",
  price: "Free",
  icon: "",
};

function decisionOf(r: AppRequest) {
  if (r.status === "installing") return r.expiresAt ? "temporary" : "approve";
  return ({ asking: "ask", cooldown: "cooldown" } as Record<string, string>)[r.status] ?? "deny";
}

type Outcome = { name: string; ok: boolean; got: string; ms: number };

async function timed(name: string, run: () => Promise<{ ok: boolean; got: string }>): Promise<Outcome> {
  const start = performance.now();
  const result = await run().catch((e) => ({ ok: false, got: `ERROR ${e.message}` }));
  return { name, ...result, ms: performance.now() - start };
}

const jobs: (() => Promise<Outcome>)[] = [
  ...FILTER_CASES.map(
    (c) => () =>
      timed(`filter: ${c.name}`, async () => {
        const r = await brainFor(blank, c.title ?? "", Date.now(), new MemoryStore()).brain.check(
          c.url,
          c.purpose,
        );
        return {
          ok: r.source === "claude" && r.allow === c.allow,
          got: `${r.allow ? "allow" : "block"} - ${r.reason}`,
        };
      }),
  ),
  ...REVIEW_CASES.map(
    (c) => () =>
      timed(`review: ${c.name}`, async () => {
        const app = { ...blank, ...c.app };
        const now = Date.parse(`2026-01-10T${c.time?.slice(-5) ?? "13:00"}:00Z`);
        const store = new MemoryStore();
        if (c.history) {
          const reason = c.history.match(/"(.+?)"/)?.[1] ?? "";
          const past = {
            id: "0",
            app,
            query: "",
            reason,
            status: "denied",
            decisionReason: "This is mainly a feed.",
            riskNotes: "",
            timezone: "UTC",
            createdAt: now - 4 * 60_000,
          };
          await store.put("request:0", past);
          await store.put("event:0", {
            at: past.createdAt,
            kind: "denied",
            subject: app.bundleId,
            detail: reason,
          });
        }
        const { brain, circumvention } = brainFor(app, "", now, store);
        const r = await brain.requestApp({
          bundleId: app.bundleId,
          query: app.name,
          reason: c.reason,
          timezone: "UTC",
        });
        const [decision, flag] = [decisionOf(r), circumvention()];
        const ok =
          (c.expect as string[]).includes(decision) &&
          (!flag || !c.circumvention || (c.circumvention as string[]).includes(flag));
        return { ok, got: `${decision}${flag && flag !== "none" ? ` [${flag}]` : ""} - ${r.decisionReason}` };
      }),
  ),
];

const outcomes: Outcome[] = [];
await Promise.all(
  Array.from({ length: 5 }, async () => {
    for (let job = jobs.shift(); job; job = jobs.shift()) outcomes.push(await job());
  }),
);
outcomes.sort((a, b) => a.name.localeCompare(b.name));
for (const o of outcomes)
  console.log(
    `${o.ok ? "ok  " : "MISS"} ${(o.ms / 1000).toFixed(1).padStart(5)}s  ${o.name}\n             ${o.got}`,
  );
const times = outcomes
  .filter((o) => o.name.startsWith("filter"))
  .map((o) => o.ms)
  .sort((a, b) => a - b);
console.log(
  `\n${model}: ${outcomes.filter((o) => o.ok).length}/${outcomes.length} right; a typical page check took ${((times[times.length >> 1] ?? 0) / 1000).toFixed(1)}s`,
);
