import { Brain } from "../src/brain.ts";
import { MemoryStore } from "../src/store.ts";
import type { AppStore, Judge, JudgeCall, Mdm, StoreApp } from "../src/types.ts";

export const HOUR = 3_600_000;
export const DAY = 24 * HOUR;

export const PARKING: StoreApp = {
  bundleId: "com.example.parking",
  trackId: 1,
  name: "City Parking",
  developer: "Example Inc",
  category: "Travel",
  summary: "Pay for street parking.",
  price: "Free",
  icon: "",
};
export const FEED: StoreApp = {
  ...PARKING,
  bundleId: "com.example.feed",
  trackId: 2,
  name: "FeedMe",
  category: "Social Networking",
};

/** A stand-in for Claude: replies are queued per test, and every call is recorded. */
export class FakeJudge implements Judge {
  calls: JudgeCall[] = [];
  replies: (Record<string, unknown> | Error)[] = [];
  async json(call: JudgeCall) {
    this.calls.push(call);
    const reply = this.replies.shift();
    if (!reply) throw new Error("FakeJudge: unexpected call");
    if (reply instanceof Error) throw reply;
    return reply;
  }
  async answer() {
    return { text: "42", sources: [{ url: "https://example.com", title: "Example" }] };
  }
}

export class FakeMdm implements Mdm {
  mode: "simplemdm" | "manual" = "simplemdm";
  allowed: string[][] = [];
  installed: string[] = [];
  fail = false;
  async setAllowedApps(ids: string[]) {
    if (this.fail) throw new Error("MDM is down");
    this.allowed.push(ids);
  }
  async installApp(app: { bundleId: string }) {
    if (this.fail) throw new Error("MDM is down");
    this.installed.push(app.bundleId);
  }
}

export function setup() {
  // 2026-01-07T18:00Z: noon in Chicago, so "late night" is off unless a test moves the clock.
  const clock = { now: Date.UTC(2026, 0, 7, 18) };
  const judge = new FakeJudge();
  const mdm = new FakeMdm();
  const catalog = [PARKING, FEED];
  const appStore: AppStore = {
    search: async () => catalog,
    lookup: async (id) => catalog.find((a) => a.bundleId === id) ?? null,
  };
  const pageInfo = { title: "How to unclog a drain", description: "Five easy steps" };
  const store = new MemoryStore();
  const brain = new Brain({
    store,
    judge,
    mdm,
    appStore,
    now: () => clock.now,
    pageInfo: async () => pageInfo,
    baseApps: ["com.apple.mobilephone"],
  });
  return { brain, judge, mdm, clock, pageInfo, store, catalog };
}

export const pageVerdict = (over = {}) => ({
  allow: true,
  site_type: "open",
  scope: "domain",
  reason: "ok",
  ...over,
});
export const appVerdict = (over = {}) => ({
  decision: "approve",
  reason: "Practical.",
  risk_notes: "",
  category: "parking",
  temporary_hours: 0,
  question: "",
  web_alternative: "",
  circumvention: "none",
  ...over,
});
