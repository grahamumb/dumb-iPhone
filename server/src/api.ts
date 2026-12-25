import type { Brain } from "./brain.ts";
import { type ChangeType, type Turn, UserError } from "./types.ts";

const CHANGE_TYPES: ChangeType[] = [
  "browsingPolicy",
  "appPolicy",
  "allowlistAdd",
  "allowlistRemove",
  "blocklistAdd",
  "blocklistRemove",
  "cooldownHours",
  "cacheDays",
  "dailyRestrictedPages",
];

/** The phone's API. The bearer token only reaches these routes; none of them can loosen a rule early. */
export async function handle(request: Request, brain: Brain, token: string | undefined): Promise<Response> {
  if (!token || token.length < 32)
    return json({ error: "The server's PHONE_TOKEN is missing or too short." }, 500);
  if (!(await sameSecret(request.headers.get("authorization") ?? "", `Bearer ${token}`)))
    return json({ error: "This phone's token was not accepted. Check it in Settings." }, 401);

  const path = new URL(request.url).pathname;
  try {
    const body = request.method === "POST" ? await readBody(request) : {};
    const result = await route(`${request.method} ${path}`, body, brain);
    return result === undefined ? json({ error: "Not found" }, 404) : json(result);
  } catch (e) {
    if (e instanceof UserError) return json({ error: e.message }, 400);
    console.error(path, e instanceof Error ? e.message : e);
    return json({ error: "The server couldn't finish that. Try again in a moment." }, 502);
  }
}

async function route(name: string, b: Record<string, unknown>, brain: Brain): Promise<unknown> {
  switch (name) {
    case "GET /v1/status":
      return brain.status();
    case "POST /v1/search":
      return brain.search(
        text(b, "query", 2000),
        oneOf(b.mode, ["auto", "answer", "navigate"]),
        turns(b.history),
        zone(b),
      );
    case "POST /v1/check":
      return brain.check(text(b, "url", 8000), text(b, "purpose", 2000, true));
    case "POST /v1/appeal":
      return brain.appeal(text(b, "url", 8000), text(b, "purpose", 2000, true), text(b, "why", 1000));
    case "POST /v1/apps/find":
      return { apps: await brain.findApps(text(b, "query", 200)) };
    case "POST /v1/apps/request":
      return brain.requestApp({
        bundleId: text(b, "bundleId", 200),
        query: text(b, "query", 200),
        reason: text(b, "reason", 1000),
        timezone: zone(b),
      });
    case "POST /v1/apps/answer":
      return brain.answerQuestion(text(b, "id", 80), text(b, "answer", 1000));
    case "POST /v1/apps/confirm":
      return brain.confirmRequest(text(b, "id", 80));
    case "POST /v1/apps/cancel":
      return brain.cancelRequest(text(b, "id", 80));
    case "POST /v1/apps/installed":
      return brain.markInstalled(text(b, "id", 80));
    case "POST /v1/apps/remove":
      return brain.removeApp(text(b, "id", 80));
    case "POST /v1/settings/change":
      return { outcome: await brain.change(oneOf(b.type, CHANGE_TYPES), text(b, "value", 5000)) };
    case "POST /v1/settings/confirm":
      return { ok: await brain.confirmChange(text(b, "id", 80)) };
    case "POST /v1/settings/cancel":
      await brain.cancelChange(text(b, "id", 80));
      return { ok: true };
    case "POST /v1/history/clear":
      await brain.clearHistory();
      return { ok: true };
  }
}

const json = (value: unknown, status = 200) => Response.json(value, { status });

async function readBody(request: Request): Promise<Record<string, unknown>> {
  const value = await request.json().catch(() => null);
  if (!value || typeof value !== "object" || Array.isArray(value))
    throw new UserError("Expected a JSON object.");
  return value as Record<string, unknown>;
}

function text(b: Record<string, unknown>, key: string, max: number, optional = false): string {
  const v = b[key] ?? "";
  if (typeof v !== "string" || v.length > max || (!optional && !v.trim()))
    throw new UserError(`"${key}" is missing or too long.`);
  return v;
}

function oneOf<T extends string>(v: unknown, allowed: T[]): T {
  if (!allowed.includes(v as T)) throw new UserError(`Expected one of: ${allowed.join(", ")}.`);
  return v as T;
}

/** The phone's timezone name, or UTC if it sent something that isn't one. */
function zone(b: Record<string, unknown>): string {
  try {
    return new Intl.DateTimeFormat("en-US", { timeZone: String(b.timezone ?? "UTC") }).resolvedOptions()
      .timeZone;
  } catch {
    return "UTC";
  }
}

function turns(v: unknown): Turn[] {
  if (!Array.isArray(v)) return [];
  return v
    .slice(-4)
    .map((t) => ({
      question: String(t?.question ?? "").slice(0, 2000),
      answer: String(t?.answer ?? "").slice(0, 8000),
    }))
    .filter((t) => t.question && t.answer);
}

/** Compare hashes, so the time taken says nothing about how much of a guess was right. */
async function sameSecret(a: string, b: string): Promise<boolean> {
  const hash = async (s: string) =>
    new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
  const [x, y] = [await hash(a), await hash(b)];
  return x.reduce((diff, byte, i) => diff | (byte ^ y[i]!), 0) === 0;
}
