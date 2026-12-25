import { violation } from "./guardrails.ts";
import { APPEAL, DEFAULT_APP_POLICY, DEFAULT_BROWSING_POLICY, FILTER, REVIEW, ROUTE } from "./prompts.ts";
import {
  type Answer,
  type AppRequest,
  type AppStore,
  type ChangeType,
  type Judge,
  type LogEvent,
  type Mdm,
  type PageResult,
  type PendingChange,
  type Settings,
  type Store,
  type StoreApp,
  type Turn,
  UserError,
} from "./types.ts";
import {
  asDirectUrl,
  hostMatches,
  isPrivateHost,
  isSearchResults,
  normalizeDomain,
  normalizeHost,
  PROXY_DOMAINS,
  pageKey,
  parseWebUrl,
  RESTRICTED_DOMAINS,
  unwrap,
} from "./urls.ts";

const HOUR = 3_600_000;
const DAY = 24 * HOUR;

/** Deliberately constants, not settings: the phone must not be able to change them. */
const LOOSEN_DELAY = DAY;
const RETRY_DELAY = 5 * 60_000;
const APPEALS_PER_DAY = 5;
const DENIED_APP_CLOSED_FOR = 7 * DAY;
const CIRCUMVENTION_LOCK = 72 * HOUR;
const REFUSALS_BEFORE_PASSES_ONLY = 3;
const EVENTS_KEPT_FOR = 60 * DAY;

const DEFAULTS: Settings = {
  browsingPolicy: DEFAULT_BROWSING_POLICY,
  appPolicy: DEFAULT_APP_POLICY,
  allowlist: [],
  blocklist: [],
  cooldownHours: 24,
  cacheDays: 7,
  dailyRestrictedPages: 20,
};

interface Decision {
  allow: boolean;
  reason: string;
  /** "restricted" marks a site as feed-style; it is not a verdict. */
  kind: "verdict" | "restricted" | "appeal";
  expiresAt: number;
}

export interface BrainDeps {
  store: Store;
  judge: Judge;
  mdm: Mdm;
  appStore: AppStore;
  pageInfo: (url: URL) => Promise<{ title: string; description: string }>;
  now: () => number;
  /** Bundle IDs that are always allowed. */
  baseApps: string[];
}

/**
 * Every rule about what the phone may do. It runs on the server, so it uses the server's clock and
 * storage: changing the phone's date or deleting the app gets around nothing.
 */
export class Brain {
  #d: BrainDeps;
  constructor(deps: BrainDeps) {
    this.#d = deps;
  }

  // ---------- Search ----------

  async search(
    query: string,
    mode: "auto" | "answer" | "navigate",
    history: Turn[] = [],
    timezone = "UTC",
  ): Promise<{ kind: "navigate"; url: string } | ({ kind: "answer" } & Answer)> {
    const direct = asDirectUrl(query);
    if (direct && mode !== "answer") return { kind: "navigate", url: direct };
    if (mode !== "answer") {
      const system = mode === "navigate" ? `${ROUTE.system}\n${ROUTE.forceNavigate}` : ROUTE.system;
      const route = await this.#d.judge.json({ task: "route", system, user: query, schema: ROUTE.schema });
      const url = parseWebUrl(String(route.url));
      if (route.mode === "navigate" && url) return { kind: "navigate", url: url.href };
      if (mode === "navigate") throw new UserError("Couldn't find a page for that.");
    }
    return { kind: "answer", ...(await this.#d.judge.answer(query, history, timezone)) };
  }

  // ---------- The filter ----------

  async check(address: string, purpose: string): Promise<PageResult> {
    const result = await this.#decide(address, purpose.trim());
    if (!result.allow) await this.#log("blocked", address, result.reason);
    return result;
  }

  async #decide(address: string, purpose: string): Promise<PageResult> {
    const outcome = (allow: boolean, reason: string, source: string, restricted = false): PageResult => ({
      allow,
      reason,
      source,
      restricted,
      canAppeal: false,
    });
    const url = parseWebUrl(address);
    if (!url) return outcome(false, "Only web pages can be opened here.", "scheme");
    if (isPrivateHost(url.hostname))
      return outcome(false, "Local network addresses can't be opened here.", "scheme");

    const inner = unwrap(url);
    if (inner) return this.#decide(inner.href, purpose);

    const host = normalizeHost(url.hostname);
    const settings = await this.#settings();
    if (settings.blocklist.some((d) => hostMatches(host, d)))
      return outcome(false, `${host} is on your blocklist.`, "blocklist");
    if (PROXY_DOMAINS.some((d) => hostMatches(host, d)))
      return outcome(false, "Sites that show other sites through them are blocked.", "blocklist");
    if (settings.allowlist.some((d) => hostMatches(host, d)))
      return outcome(true, `${host} is on your allowlist.`, "allowlist");

    const site = await this.#cached(host);
    const restricted = RESTRICTED_DOMAINS.some((d) => hostMatches(host, d)) || site?.kind === "restricted";
    if (restricted && isSearchResults(url)) return outcome(true, "Search results.", "search", true);

    const page = pageKey(url);
    const key = restricted ? `${page} for ${purpose.toLowerCase()}` : page;
    const known = (await this.#cached(key)) ?? (restricted ? undefined : site);
    if (known) {
      const result = outcome(
        known.allow,
        known.reason,
        known.kind === "appeal" ? "appeal" : "cache",
        restricted,
      );
      result.canAppeal = !known.allow && !restricted && (await this.#appealsLeft(page));
      return result;
    }

    if (restricted) {
      const used = (await this.#events("restrictedPage", DAY)).length;
      if (used >= settings.dailyRestrictedPages)
        return outcome(
          false,
          `You've opened ${used} pages on feed sites in the last day, which is your limit.`,
          "allowance",
          true,
        );
    }

    let allow: boolean;
    let reason: string;
    let nowRestricted: boolean;
    let wholeSite: boolean;
    try {
      const info = restricted ? await this.#d.pageInfo(url) : null;
      const verdict = await this.#d.judge.json({
        task: "filter",
        system: FILTER.system,
        user: facts({
          "Browsing policy": settings.browsingPolicy,
          "Opened the browser to": purpose || "(not stated)",
          "Known to be restricted": restricted ? "yes" : "not known",
          Address: url.href.slice(0, 2000),
          "Page title": info?.title,
          "Page description": info?.description,
        }),
        schema: FILTER.schema,
      });
      if (typeof verdict.allow !== "boolean") throw new Error("Claude's reply was unreadable");
      allow = verdict.allow;
      reason = String(verdict.reason || (allow ? "Allowed by your policy." : "Blocked by your policy."));
      nowRestricted = verdict.site_type === "restricted";
      wholeSite = verdict.scope === "domain";
    } catch (e) {
      // Fail closed, and don't remember it: the next try gets a fresh check.
      return outcome(false, `Couldn't check this page: ${message(e)}`, "error", restricted);
    }

    const expiresAt = this.#d.now() + settings.cacheDays * DAY;
    if (nowRestricted && !restricted) {
      await this.#remember(host, { allow: false, reason: "Feed-style site.", kind: "restricted", expiresAt });
      return this.#decide(address, purpose); // again, with the page's title and against the purpose
    }
    await this.#remember(restricted || !wholeSite ? key : host, {
      allow,
      reason,
      kind: "verdict",
      expiresAt,
    });
    if (restricted && allow) await this.#log("restrictedPage", url.href, purpose);
    const result = outcome(allow, reason, "claude", restricted);
    result.canAppeal = !allow && !restricted && (await this.#appealsLeft(page));
    return result;
  }

  /** A second look at one blocked page on an ordinary site. A success lasts a day, for that page only. */
  async appeal(address: string, purpose: string, why: string): Promise<PageResult> {
    const current = await this.#decide(address, purpose.trim());
    const url = parseWebUrl(address);
    if (current.allow || !current.canAppeal || !url) return current;
    const verdict = await this.#d.judge.json({
      task: "review",
      system: APPEAL.system,
      user: facts({
        "Browsing policy": (await this.#settings()).browsingPolicy,
        Address: url.href.slice(0, 2000),
        "Why it was blocked": current.reason,
        "Owner's explanation": why,
        ...(await this.#d.pageInfo(url)),
      }),
      schema: APPEAL.schema,
    });
    const allow = verdict.allow === true && verdict.circumvention !== "clear";
    const reason = String(verdict.reason);
    const page = pageKey(url);
    await this.#log("appeal", page, why);
    if (allow) await this.#remember(page, { allow, reason, kind: "appeal", expiresAt: this.#d.now() + DAY });
    return { allow, reason, source: "appeal", restricted: false, canAppeal: false };
  }

  async #appealsLeft(page: string) {
    const today = await this.#events("appeal", DAY);
    return today.length < APPEALS_PER_DAY && !today.some((e) => e.subject === page);
  }

  async #cached(key: string) {
    const d = await this.#d.store.get<Decision>(await decisionKey(key));
    return d && d.expiresAt > this.#d.now() ? d : undefined;
  }
  async #remember(key: string, decision: Decision) {
    await this.#d.store.put(await decisionKey(key), decision);
  }

  // ---------- Settings: tightening is instant, loosening waits a day ----------

  async change(type: ChangeType, rawValue: string): Promise<"applied" | "queued" | "unchanged"> {
    const s = await this.#settings();
    const value = cleanValue(type, rawValue);
    const number = Number(value);
    let unchanged: boolean;
    let loosens: boolean;
    switch (type) {
      case "browsingPolicy":
      case "appPolicy":
        [unchanged, loosens] = [value === s[type], true];
        break;
      case "allowlistAdd":
        [unchanged, loosens] = [s.allowlist.includes(value), true];
        break;
      case "blocklistAdd":
        [unchanged, loosens] = [s.blocklist.includes(value), false];
        break;
      case "allowlistRemove":
        [unchanged, loosens] = [!s.allowlist.includes(value), false];
        break;
      case "blocklistRemove":
        [unchanged, loosens] = [!s.blocklist.includes(value), true];
        break;
      case "cooldownHours":
        [unchanged, loosens] = [number === s.cooldownHours, number < s.cooldownHours];
        break;
      case "cacheDays":
      case "dailyRestrictedPages":
        [unchanged, loosens] = [number === s[type], number > s[type]];
        break;
    }
    if (unchanged) return "unchanged";
    if (!loosens) {
      await this.#apply(type, value);
      return "applied";
    }
    // Replacing an earlier change restarts its clock, so nothing can be queued now and edited later.
    const perValue = type === "allowlistAdd" || type === "blocklistRemove";
    const others = (await this.#pending()).filter((p) => p.type !== type || (perValue && p.value !== value));
    const pending = { id: crypto.randomUUID(), type, value, effectiveAt: this.#d.now() + LOOSEN_DELAY };
    await this.#d.store.put("pending", [...others, pending]);
    return "queued";
  }

  async confirmChange(id: string): Promise<boolean> {
    const pending = await this.#pending();
    const change = pending.find((p) => p.id === id);
    if (!change || this.#d.now() < change.effectiveAt) return false;
    await this.#apply(change.type, change.value);
    await this.#d.store.put(
      "pending",
      pending.filter((p) => p.id !== id),
    );
    return true;
  }

  async cancelChange(id: string) {
    await this.#d.store.put(
      "pending",
      (await this.#pending()).filter((p) => p.id !== id),
    );
  }

  async #apply(type: ChangeType, value: string) {
    const s = await this.#settings();
    if (type === "allowlistAdd") s.allowlist = [...s.allowlist, value].sort();
    else if (type === "allowlistRemove") s.allowlist = s.allowlist.filter((d) => d !== value);
    else if (type === "blocklistAdd") s.blocklist = [...s.blocklist, value].sort();
    else if (type === "blocklistRemove") s.blocklist = s.blocklist.filter((d) => d !== value);
    else if (type === "browsingPolicy" || type === "appPolicy") s[type] = value;
    else s[type] = Number(value);
    await this.#d.store.put("settings", s);
    if (type === "browsingPolicy")
      for (const key of (await this.#d.store.list("decision:")).keys()) await this.#d.store.delete(key);
  }

  async #settings(): Promise<Settings> {
    return { ...DEFAULTS, ...(await this.#d.store.get<Settings>("settings")) };
  }
  async #pending() {
    return (await this.#d.store.get<PendingChange[]>("pending")) ?? [];
  }

  // ---------- App requests ----------

  async findApps(query: string): Promise<StoreApp[]> {
    return (await this.#d.appStore.search(query)).slice(0, 5);
  }

  async requestApp(r: {
    bundleId: string;
    query: string;
    reason: string;
    timezone: string;
  }): Promise<AppRequest> {
    // Look the app up again rather than trusting details sent by the phone.
    const app = await this.#d.appStore.lookup(r.bundleId);
    if (!app) throw new UserError("That app isn't on the App Store.");
    const all = await this.#requests();
    const open = all.find(
      (q) =>
        q.app.bundleId === app.bundleId && ["asking", "cooldown", "installing", "active"].includes(q.status),
    );
    if (open) return open;

    const request: AppRequest = {
      id: `${this.#d.now()}-${crypto.randomUUID().slice(0, 8)}`,
      app,
      query: r.query,
      reason: r.reason,
      status: "denied",
      decisionReason: "",
      riskNotes: "",
      timezone: r.timezone,
      createdAt: this.#d.now(),
    };
    const forbidden = violation(app);
    if (forbidden) return this.#deny(request, forbidden);

    const lock = (await this.#locks()).find((l) => l.bundleId === app.bundleId);
    if (lock)
      return this.#save({
        ...request,
        decisionReason: `This app is locked until ${when(lock.until, r.timezone)}.`,
      });

    const refusals = (await this.#events("denied", DENIED_APP_CLOSED_FOR)).filter(
      (e) => e.subject === app.bundleId,
    );
    if (refusals.some((e) => sameText(e.detail, r.reason))) {
      const before = all.findLast((q) => q.app.bundleId === app.bundleId && q.status === "denied");
      return this.#save({
        ...request,
        decisionReason: before?.decisionReason ?? "Already refused for that reason.",
      });
    }
    if (refusals.length >= 2) {
      const until = refusals.at(-1)!.at + DENIED_APP_CLOSED_FOR;
      return this.#save({
        ...request,
        decisionReason: `This app was reviewed twice. You can ask again after ${when(until, r.timezone)}.`,
      });
    }
    return this.#review(request);
  }

  async answerQuestion(id: string, answer: string): Promise<AppRequest> {
    const request = await this.#request(id, "asking");
    return this.#review({ ...request, answer });
  }

  async #review(request: AppRequest): Promise<AppRequest> {
    const { app } = request;
    const s = await this.#settings();
    const now = this.#d.now();
    const history = (await this.#requests()).filter(
      (q) => q.app.bundleId === app.bundleId && q.id !== request.id,
    );
    const refusedToday = (await this.#events("denied", DAY)).length;
    const v = await this.#d.judge.json({
      task: "review",
      system: REVIEW.system,
      user: facts({
        "App policy": s.appPolicy,
        "App name": app.name,
        Developer: app.developer,
        "App Store category": app.category,
        "App Store description": app.summary.slice(0, 1500),
        Price: app.price,
        "What they searched for": request.query,
        "Owner's reason": request.reason,
        "Your question": request.question,
        "Owner's answer": request.answer,
        "Must decide now": request.answer ? "yes, no further questions" : undefined,
        "Local time": when(now, request.timezone),
        "Refusals for any app in the last 24 hours": String(refusedToday),
        "Earlier requests for this app": history.length
          ? history
              .slice(-8)
              .map(
                (q) => `${when(q.createdAt, q.timezone)}: "${q.reason}" -> ${q.status} (${q.decisionReason})`,
              )
              .join("\n")
          : "none",
      }),
      schema: REVIEW.schema,
    });

    const reviewed: AppRequest = {
      ...request,
      question: undefined,
      decisionReason: String(v.reason),
      riskNotes: String(v.risk_notes ?? ""),
      webAlternative: parseWebUrl(webAddress(v.web_alternative))?.href,
    };
    const forbidden = violation(app, String(v.category));
    if (forbidden) return this.#deny(reviewed, forbidden);
    if (v.circumvention === "clear") {
      await this.#log("circumvention", app.bundleId, request.reason);
      return this.#deny(reviewed, reviewed.decisionReason);
    }
    switch (v.decision) {
      case "approve":
        // Still useful straight away, but nothing becomes permanent in the middle of a run of refusals.
        if (refusedToday >= REFUSALS_BEFORE_PASSES_ONLY)
          return this.#grant({
            ...reviewed,
            expiresAt: now + DAY,
            decisionReason: `${reviewed.decisionReason} It's a 24-hour pass, because several requests were refused today.`,
          });
        return this.#grant(reviewed);
      case "temporary": {
        const hours = Math.min(72, Math.max(1, Math.round(Number(v.temporary_hours)) || 24));
        return this.#grant({ ...reviewed, expiresAt: now + hours * HOUR });
      }
      case "cooldown":
        return this.#save({ ...reviewed, status: "cooldown", eligibleAt: now + s.cooldownHours * HOUR });
      case "ask":
        if (!request.answer && v.question)
          return this.#save({ ...reviewed, status: "asking", question: String(v.question) });
    }
    return this.#deny(reviewed, reviewed.decisionReason);
  }

  async confirmRequest(id: string): Promise<AppRequest> {
    const request = await this.#request(id, "cooldown");
    if (this.#d.now() < (request.eligibleAt ?? 0)) throw new UserError("This is still cooling down.");
    return this.#grant(request);
  }

  async cancelRequest(id: string): Promise<AppRequest> {
    return this.#save({ ...(await this.#request(id, "cooldown", "asking")), status: "cancelled" });
  }

  /** Only for when no MDM is connected and the owner adds the app by hand. */
  async markInstalled(id: string): Promise<AppRequest> {
    if (this.#d.mdm.mode !== "manual") throw new UserError("This finishes by itself.");
    return this.#save({ ...(await this.#request(id, "installing")), status: "active" });
  }

  async removeApp(id: string): Promise<AppRequest> {
    const removed = await this.#save({
      ...(await this.#request(id, "installing", "active")),
      status: "removed",
    });
    await this.#syncAllowlist().catch(() => {}); // tick() retries
    return removed;
  }

  async #deny(request: AppRequest, why: string) {
    await this.#log("denied", request.app.bundleId, request.reason);
    return this.#save({ ...request, status: "denied", decisionReason: why });
  }

  async #grant(request: AppRequest) {
    const granted = await this.#save({ ...request, status: "installing" });
    return this.#d.mdm.mode === "manual" ? granted : this.#install(granted);
  }

  async #install(request: AppRequest): Promise<AppRequest> {
    try {
      await this.#syncAllowlist();
      await this.#d.mdm.installApp(request.app);
      return this.#save({ ...request, status: "active", problem: undefined });
    } catch (e) {
      return this.#save({
        ...request,
        problem: `The MDM didn't accept it yet (${message(e)}). It will be retried.`,
      });
    }
  }

  /** Push the allowlist if it differs from what the MDM last accepted. */
  async #syncAllowlist() {
    if (this.#d.mdm.mode === "manual") return;
    const extra = (await this.#requests())
      .filter((r) => (r.status === "installing" || r.status === "active") && !violation(r.app))
      .map((r) => r.app.bundleId);
    const wanted = [...new Set([...this.#d.baseApps, ...extra])];
    const pushed = await this.#d.store.get<string[]>("pushedAllowlist");
    if (JSON.stringify(wanted) === JSON.stringify(pushed)) return;
    await this.#d.mdm.setAllowedApps(wanted);
    await this.#d.store.put("pushedAllowlist", wanted);
  }

  /** Expire passes, retry unfinished MDM work and drop old records. Returns when to run next, or null if there's nothing to wait for. */
  async tick(): Promise<number | null> {
    const now = this.#d.now();
    for (const r of await this.#requests())
      if ((r.status === "active" || r.status === "installing") && r.expiresAt && r.expiresAt <= now)
        await this.#save({ ...r, status: "expired", problem: undefined });

    let failed = false;
    await this.#syncAllowlist().catch(() => {
      failed = true;
    });
    if (this.#d.mdm.mode !== "manual")
      for (const r of await this.#requests())
        if (r.status === "installing") failed = (await this.#install(r)).status === "installing" || failed;

    for (const [key, e] of await this.#d.store.list<LogEvent>("event:"))
      if (e.at < now - EVENTS_KEPT_FOR) await this.#d.store.delete(key);
    for (const [key, d] of await this.#d.store.list<Decision>("decision:"))
      if (d.expiresAt <= now) await this.#d.store.delete(key);

    const wake = (await this.#requests())
      .filter((r) => r.status === "active" && r.expiresAt)
      .map((r) => r.expiresAt!);
    if (failed) wake.push(now + RETRY_DELAY);
    return wake.length ? Math.min(...wake) : null;
  }

  async #request(id: string, ...statuses: AppRequest["status"][]): Promise<AppRequest> {
    const r = await this.#d.store.get<AppRequest>(`request:${id}`);
    if (!r || !statuses.includes(r.status))
      throw new UserError("That request has moved on. Pull down to refresh.");
    return r;
  }
  async #save(r: AppRequest) {
    await this.#d.store.put(`request:${r.id}`, r);
    return r;
  }
  async #requests() {
    return [...(await this.#d.store.list<AppRequest>("request:")).values()];
  }
  async #locks() {
    const latest = new Map<string, number>();
    for (const e of await this.#events("circumvention", CIRCUMVENTION_LOCK))
      latest.set(e.subject, e.at + CIRCUMVENTION_LOCK);
    return [...latest].map(([bundleId, until]) => ({ bundleId, until }));
  }

  // ---------- What the phone shows ----------

  async status() {
    const clearedAt = (await this.#d.store.get<number>("clearedAt")) ?? 0;
    const live = ["asking", "cooldown", "installing", "active"];
    const events = [...(await this.#d.store.list<LogEvent>("event:")).values()];
    return {
      now: this.#d.now(),
      mdm: this.#d.mdm.mode,
      settings: await this.#settings(),
      pending: await this.#pending(),
      requests: (await this.#requests())
        .filter((r) => live.includes(r.status) || r.createdAt > clearedAt)
        .reverse()
        .slice(0, 100),
      blocked: events
        .filter((e) => e.kind === "blocked" && e.at > clearedAt)
        .reverse()
        .slice(0, 50),
      restrictedPagesToday: (await this.#events("restrictedPage", DAY)).length,
      lockedApps: await this.#locks(),
      restrictedDomains: RESTRICTED_DOMAINS,
    };
  }

  /** Clears what the phone shows. The reviewer keeps its record, or clearing would be a way around it. */
  async clearHistory() {
    await this.#d.store.put("clearedAt", this.#d.now());
  }

  async #log(kind: LogEvent["kind"], subject: string, detail: string) {
    const at = this.#d.now();
    await this.#d.store.put(`event:${at}-${crypto.randomUUID().slice(0, 8)}`, { at, kind, subject, detail });
  }
  async #events(kind: LogEvent["kind"], within: number) {
    const since = this.#d.now() - within;
    return [...(await this.#d.store.list<LogEvent>("event:")).values()].filter(
      (e) => e.kind === kind && e.at > since,
    );
  }
}

// ---------- Helpers ----------

/** Labelled lines whose values are JSON strings, so nothing inside a value can pose as another line. */
function facts(values: Record<string, string | undefined>): string {
  return Object.entries(values)
    .filter(([, v]) => v)
    .map(([k, v]) => `${k}: ${JSON.stringify(v)}`)
    .join("\n");
}

/** Hashed, because storage limits key length and cutting a long address short would mix up pages. */
async function decisionKey(key: string): Promise<string> {
  const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(key)));
  return `decision:${[...hash].map((b) => b.toString(16).padStart(2, "0")).join("")}`;
}

function cleanValue(type: ChangeType, raw: string): string {
  if (type.startsWith("allowlist") || type.startsWith("blocklist")) {
    const domain = normalizeDomain(raw);
    if (!domain) throw new UserError("Enter a domain like example.com.");
    return domain;
  }
  if (type === "browsingPolicy" || type === "appPolicy") {
    if (!raw.trim()) throw new UserError("The policy can't be empty.");
    return raw.trim();
  }
  const n = Number(raw);
  if (raw.trim() === "" || !Number.isInteger(n) || n < (type === "cacheDays" ? 1 : 0) || n > 1000)
    throw new UserError("Enter a whole number.");
  return String(n);
}

const sameText = (a: string, b: string) => {
  const plain = (s: string) =>
    s
      .toLowerCase()
      .replace(/[^\p{L}\p{N}]+/gu, " ")
      .trim();
  return plain(a) === plain(b);
};

const webAddress = (v: unknown) =>
  typeof v === "string" && v ? (v.includes("://") ? v : `https://${v}`) : "";

const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

function when(at: number, timeZone: string): string {
  return new Date(at).toLocaleString("en-US", {
    timeZone,
    weekday: "short",
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  });
}
